package store

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"sync"
	"syscall"
	"time"
)

var (
	ErrTokenInvalidOrExpired = errors.New("pairing token invalid or expired")
	ErrTokenAlreadyUsed      = errors.New("pairing token already used")
	ErrDeviceNotFound        = errors.New("device not found")
	ErrNoAvailableTunnelIPs  = errors.New("no available tunnel IPs in subnet")
)

type PeerRecord struct {
	DeviceID   string     `json:"device_id"`
	DeviceName string     `json:"device_name"`
	PublicKey  string     `json:"public_key"`
	TunnelIP   string     `json:"tunnel_ip"`
	CreatedAt  time.Time  `json:"created_at"`
	ExpiresAt  time.Time  `json:"expires_at"`
	LastSeen   *time.Time `json:"last_seen,omitempty"`
	Revoked    bool       `json:"revoked"`
	RevokedAt  *time.Time `json:"revoked_at,omitempty"`
}

type PairingTokenRecord struct {
	TokenHashHex string     `json:"token_hash_hex"`
	CreatedAt    time.Time  `json:"created_at"`
	ExpiresAt    time.Time  `json:"expires_at"`
	Used         bool       `json:"used"`
	UsedAt       *time.Time `json:"used_at,omitempty"`
}

type Store struct {
	mu         sync.Mutex
	lockPath   string
	peersPath  string
	tokensPath string
	subnet     *net.IPNet
}

func New(dataDir string, subnetCIDR string) (*Store, error) {
	_, ipNet, err := net.ParseCIDR(subnetCIDR)
	if err != nil {
		return nil, fmt.Errorf("parse subnet %s: %w", subnetCIDR, err)
	}
	return &Store{
		lockPath:   filepath.Join(dataDir, ".store.lock"),
		peersPath:  filepath.Join(dataDir, "peers.json"),
		tokensPath: filepath.Join(dataDir, "tokens.json"),
		subnet:     ipNet,
	}, nil
}

func (s *Store) withLock(fn func() error) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	if err := os.MkdirAll(filepath.Dir(s.lockPath), 0o700); err != nil {
		return err
	}
	f, err := os.OpenFile(s.lockPath, os.O_CREATE|os.O_RDWR, 0o600)
	if err != nil {
		return err
	}
	defer f.Close()

	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX); err != nil {
		return err
	}
	defer func() {
		_ = syscall.Flock(int(f.Fd()), syscall.LOCK_UN)
	}()

	return fn()
}

func hashToken(raw string) string {
	sum := sha256.Sum256([]byte(raw))
	return hex.EncodeToString(sum[:])
}

func (s *Store) CreatePairingToken(rawToken string, ttl time.Duration, now time.Time) (time.Time, error) {
	var expiresAt time.Time
	err := s.withLock(func() error {
		records, err := s.loadTokensLocked()
		if err != nil {
			return err
		}

		cutoff := now.Add(-24 * time.Hour)
		kept := make([]PairingTokenRecord, 0, len(records)+1)
		for _, r := range records {
			if r.ExpiresAt.After(cutoff) {
				kept = append(kept, r)
			}
		}

		expiresAt = now.Add(ttl).UTC()
		kept = append(kept, PairingTokenRecord{
			TokenHashHex: hashToken(rawToken),
			CreatedAt:    now.UTC(),
			ExpiresAt:    expiresAt,
			Used:         false,
		})

		return s.saveTokensLocked(kept)
	})
	return expiresAt, err
}

// ConsumePairingToken validates a single-use token in constant time and marks it used atomically.
func (s *Store) ConsumePairingToken(rawToken string, now time.Time) error {
	return s.withLock(func() error {
		records, err := s.loadTokensLocked()
		if err != nil {
			return err
		}

		targetHash := []byte(hashToken(rawToken))
		matchedIdx := -1
		for i := range records {
			cand := []byte(records[i].TokenHashHex)
			if len(cand) == len(targetHash) && subtle.ConstantTimeCompare(cand, targetHash) == 1 {
				matchedIdx = i
			}
		}

		if matchedIdx == -1 {
			return ErrTokenInvalidOrExpired
		}

		rec := records[matchedIdx]
		if rec.Used {
			return ErrTokenAlreadyUsed
		}
		if !now.Before(rec.ExpiresAt) {
			return ErrTokenInvalidOrExpired
		}

		usedAt := now.UTC()
		records[matchedIdx].Used = true
		records[matchedIdx].UsedAt = &usedAt

		return s.saveTokensLocked(records)
	})
}

func (s *Store) RegisterOrRenewPeer(
	deviceID string,
	deviceName string,
	publicKey string,
	sessionDays int,
	now time.Time,
) (PeerRecord, []PeerRecord, error) {
	var rec PeerRecord
	var superseded []PeerRecord

	err := s.withLock(func() error {
		peers, err := s.loadPeersLocked()
		if err != nil {
			return err
		}

		var reusedIP string
		filtered := make([]PeerRecord, 0, len(peers)+1)

		for _, p := range peers {
			if p.DeviceID == deviceID {
				if !p.Revoked && p.PublicKey != publicKey {
					superseded = append(superseded, p)
				}
				if p.TunnelIP != "" && reusedIP == "" {
					reusedIP = p.TunnelIP
				}
				continue
			}
			if p.PublicKey == publicKey && !p.Revoked {
				superseded = append(superseded, p)
				if p.TunnelIP != "" && reusedIP == "" {
					reusedIP = p.TunnelIP
				}
				continue
			}
			filtered = append(filtered, p)
		}

		tunnelIP := reusedIP
		if tunnelIP == "" {
			ip, err := s.allocateNextIPLocked(filtered)
			if err != nil {
				return err
			}
			tunnelIP = ip
		}

		rec = PeerRecord{
			DeviceID:   deviceID,
			DeviceName: deviceName,
			PublicKey:  publicKey,
			TunnelIP:   tunnelIP,
			CreatedAt:  now.UTC(),
			ExpiresAt:  now.Add(time.Duration(sessionDays) * 24 * time.Hour).UTC(),
			Revoked:    false,
		}
		filtered = append(filtered, rec)

		return s.savePeersLocked(filtered)
	})
	return rec, superseded, err
}

func (s *Store) ListPeers() ([]PeerRecord, error) {
	var peers []PeerRecord
	err := s.withLock(func() error {
		var loadErr error
		peers, loadErr = s.loadPeersLocked()
		return loadErr
	})
	return peers, err
}

func (s *Store) ActivePeers(now time.Time) ([]PeerRecord, []PeerRecord, error) {
	var active []PeerRecord
	var expired []PeerRecord
	err := s.withLock(func() error {
		peers, err := s.loadPeersLocked()
		if err != nil {
			return err
		}
		for _, p := range peers {
			if p.Revoked {
				continue
			}
			if !now.Before(p.ExpiresAt) {
				expired = append(expired, p)
				continue
			}
			active = append(active, p)
		}
		return nil
	})
	return active, expired, err
}

func (s *Store) RevokeDevice(deviceID string, now time.Time) (PeerRecord, error) {
	var revoked PeerRecord
	err := s.withLock(func() error {
		peers, err := s.loadPeersLocked()
		if err != nil {
			return err
		}

		idx := -1
		for i := range peers {
			if peers[i].DeviceID == deviceID {
				idx = i
				break
			}
		}
		if idx == -1 {
			return ErrDeviceNotFound
		}

		revokedAt := now.UTC()
		peers[idx].Revoked = true
		peers[idx].RevokedAt = &revokedAt
		revoked = peers[idx]

		return s.savePeersLocked(peers)
	})
	return revoked, err
}

func (s *Store) UpdateLastSeen(handshakes map[string]time.Time) error {
	if len(handshakes) == 0 {
		return nil
	}
	return s.withLock(func() error {
		peers, err := s.loadPeersLocked()
		if err != nil {
			return err
		}
		changed := false
		for i := range peers {
			if peers[i].Revoked {
				continue
			}
			if ts, ok := handshakes[peers[i].PublicKey]; ok && !ts.IsZero() {
				if peers[i].LastSeen == nil || ts.After(*peers[i].LastSeen) {
					t := ts.UTC()
					peers[i].LastSeen = &t
					changed = true
				}
			}
		}
		if !changed {
			return nil
		}
		return s.savePeersLocked(peers)
	})
}

func (s *Store) allocateNextIPLocked(existing []PeerRecord) (string, error) {
	used := make(map[string]bool, len(existing))
	for _, p := range existing {
		if !p.Revoked && p.TunnelIP != "" {
			used[p.TunnelIP] = true
		}
	}

	base := s.subnet.IP.To4()
	if base == nil {
		return "", errors.New("only IPv4 tunnel subnets are supported")
	}
	maskOnes, maskBits := s.subnet.Mask.Size()
	if maskBits != 32 || maskOnes >= 31 {
		return "", errors.New("subnet too small for peer allocation")
	}

	totalHosts := 1 << (32 - maskOnes)
	baseUint := uint32(base[0])<<24 | uint32(base[1])<<16 | uint32(base[2])<<8 | uint32(base[3])

	for offset := 2; offset < totalHosts-1; offset++ {
		candUint := baseUint + uint32(offset)
		cand := net.IPv4(
			byte(candUint>>24),
			byte(candUint>>16),
			byte(candUint>>8),
			byte(candUint),
		)
		cidr := cand.String() + "/32"
		if !used[cidr] {
			return cidr, nil
		}
	}

	return "", ErrNoAvailableTunnelIPs
}

func (s *Store) loadPeersLocked() ([]PeerRecord, error) {
	raw, err := os.ReadFile(s.peersPath)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return []PeerRecord{}, nil
		}
		return nil, err
	}
	var peers []PeerRecord
	if err := json.Unmarshal(raw, &peers); err != nil {
		return nil, err
	}
	return peers, nil
}

func (s *Store) savePeersLocked(peers []PeerRecord) error {
	raw, err := json.MarshalIndent(peers, "", "  ")
	if err != nil {
		return err
	}
	return writeJSONAtomic(s.peersPath, raw)
}

func (s *Store) loadTokensLocked() ([]PairingTokenRecord, error) {
	raw, err := os.ReadFile(s.tokensPath)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return []PairingTokenRecord{}, nil
		}
		return nil, err
	}
	var tokens []PairingTokenRecord
	if err := json.Unmarshal(raw, &tokens); err != nil {
		return nil, err
	}
	return tokens, nil
}

func (s *Store) saveTokensLocked(tokens []PairingTokenRecord) error {
	raw, err := json.MarshalIndent(tokens, "", "  ")
	if err != nil {
		return err
	}
	return writeJSONAtomic(s.tokensPath, raw)
}

func writeJSONAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer func() {
		_ = os.Remove(tmpName)
	}()

	if err := tmp.Chmod(0o600); err != nil {
		_ = tmp.Close()
		return err
	}
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, path)
}
