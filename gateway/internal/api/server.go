package api

import (
	"crypto/subtle"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/homelink/gateway/internal/config"
	gwcrypto "github.com/homelink/gateway/internal/crypto"
	"github.com/homelink/gateway/internal/store"
	"github.com/homelink/gateway/internal/wg"
)

type PeerSyncer interface {
	AddOrUpdatePeer(publicKey string, allowedIP string) error
	RemovePeer(publicKey string) error
	DumpPeers() (map[string]wg.PeerStats, error)
}

type Server struct {
	cfg             config.Config
	store           *store.Store
	wgMgr           PeerSyncer
	serverPublicKey string
	adminToken      string
	startedAt       time.Time
	limiter         *RateLimiter
	nowFn           func() time.Time
}

type pairRequest struct {
	Token      string `json:"token"`
	DeviceID   string `json:"device_id"`
	DeviceName string `json:"device_name"`
	PublicKey  string `json:"public_key"`
}

type pairResponse struct {
	GatewayName      string   `json:"gateway_name"`
	GatewayPublicKey string   `json:"gateway_public_key"`
	Endpoint         string   `json:"endpoint"`
	TunnelIP         string   `json:"tunnel_ip"`
	DNS              []string `json:"dns"`
	SessionExpiresAt string   `json:"session_expires_at"`
	IsRelay          bool     `json:"is_relay"`
	RelayLinkPort    int      `json:"relay_link_port,omitempty"`
}

type peerStatusDTO struct {
	DeviceID      string  `json:"device_id"`
	DeviceName    string  `json:"device_name"`
	TunnelIP      string  `json:"tunnel_ip"`
	LastHandshake *string `json:"last_handshake,omitempty"`
	LastSeen      *string `json:"last_seen,omitempty"`
	RxBytes       int64   `json:"rx_bytes"`
	TxBytes       int64   `json:"tx_bytes"`
	ExpiresAt     string  `json:"expires_at"`
	Revoked       bool    `json:"revoked"`
	Connected     bool    `json:"connected"`
}

type statusResponse struct {
	GatewayName    string          `json:"gateway_name"`
	Interface      string          `json:"interface"`
	UptimeSeconds  int64           `json:"uptime_seconds"`
	ActivePeers    int             `json:"active_peers"`
	ConnectedPeers int             `json:"connected_peers"`
	RelayEnabled   bool            `json:"relay_enabled"`
	Peers          []peerStatusDTO `json:"peers"`
}

func BuildPairingQRPayload(gatewayURL string, token string, spkiFingerprint string, expiresAt time.Time) ([]byte, error) {
	payload := map[string]any{
		"gateway_url":                    gatewayURL,
		"token":                          token,
		"gateway_public_key_fingerprint": spkiFingerprint,
		"expiry":                         expiresAt.Unix(),
	}
	return json.Marshal(payload)
}

func NewServer(
	cfg config.Config,
	st *store.Store,
	wgMgr PeerSyncer,
	serverPublicKey string,
	adminToken string,
) *Server {
	return &Server{
		cfg:             cfg,
		store:           st,
		wgMgr:           wgMgr,
		serverPublicKey: serverPublicKey,
		adminToken:      adminToken,
		startedAt:       time.Now().UTC(),
		limiter:         NewRateLimiter(20, 10, 5, 15*time.Minute),
		nowFn:           func() time.Time { return time.Now().UTC() },
	}
}

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /pair", s.withRateLimit(s.handlePair))
	mux.HandleFunc("GET /status", s.withRateLimit(s.withAdminAuth(s.handleStatus)))
	mux.HandleFunc("DELETE /devices/{id}", s.withRateLimit(s.withAdminAuth(s.handleDeleteDevice)))
	return mux
}

func (s *Server) NewHTTPServer(bindIP string, tlsCert tls.Certificate) *http.Server {
	return &http.Server{
		Addr:              fmt.Sprintf("%s:%d", bindIP, s.cfg.APIPort),
		Handler:           s.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      15 * time.Second,
		IdleTimeout:       30 * time.Second,
		TLSConfig: &tls.Config{
			MinVersion:   tls.VersionTLS13,
			Certificates: []tls.Certificate{tlsCert},
		},
	}
}

func (s *Server) withRateLimit(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ip := ExtractClientIP(r)
		allowed, retryAfter := s.limiter.Allow(ip, s.nowFn())
		if !allowed {
			secs := int(retryAfter.Seconds()) + 1
			w.Header().Set("Retry-After", fmt.Sprintf("%d", secs))
			writeError(w, http.StatusTooManyRequests, "rate limit or bad-token lockout active")
			return
		}
		next(w, r)
	}
}

func (s *Server) withAdminAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		authHeader := strings.TrimSpace(r.Header.Get("Authorization"))
		const prefix = "Bearer "
		if len(authHeader) <= len(prefix) || !strings.EqualFold(authHeader[:len(prefix)], prefix) {
			writeError(w, http.StatusUnauthorized, "missing bearer token")
			return
		}
		provided := strings.TrimSpace(authHeader[len(prefix):])
		if len(provided) != len(s.adminToken) ||
			subtle.ConstantTimeCompare([]byte(provided), []byte(s.adminToken)) != 1 {
			writeError(w, http.StatusUnauthorized, "invalid admin token")
			return
		}
		next(w, r)
	}
}

func (s *Server) handlePair(w http.ResponseWriter, r *http.Request) {
	ip := ExtractClientIP(r)
	now := s.nowFn()

	var req pairRequest
	dec := json.NewDecoder(io.LimitReader(r.Body, 64*1024))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&req); err != nil {
		writeError(w, http.StatusBadRequest, "invalid JSON payload")
		return
	}

	req.Token = strings.TrimSpace(req.Token)
	req.DeviceID = strings.TrimSpace(req.DeviceID)
	req.DeviceName = strings.TrimSpace(req.DeviceName)
	req.PublicKey = strings.TrimSpace(req.PublicKey)

	if req.Token == "" || req.DeviceID == "" || len(req.DeviceID) > 64 {
		writeError(w, http.StatusBadRequest, "token and device_id (<=64 chars) are required")
		return
	}
	if req.DeviceName == "" {
		req.DeviceName = "Android Device"
	}
	if len(req.DeviceName) > 64 {
		req.DeviceName = req.DeviceName[:64]
	}
	if err := gwcrypto.ValidateWireGuardPublicKey(req.PublicKey); err != nil {
		writeError(w, http.StatusUnprocessableEntity, err.Error())
		return
	}

	err := s.store.ConsumePairingToken(req.Token, now)
	if err != nil {
		s.limiter.RecordBadToken(ip, now)
		switch {
		case errors.Is(err, store.ErrTokenAlreadyUsed):
			writeError(w, http.StatusGone, "pairing token already used")
		case errors.Is(err, store.ErrTokenInvalidOrExpired):
			writeError(w, http.StatusUnauthorized, "pairing token invalid or expired")
		default:
			writeError(w, http.StatusInternalServerError, "token validation failed")
		}
		return
	}

	s.limiter.ResetBadTokens(ip)

	peer, superseded, err := s.store.RegisterOrRenewPeer(
		req.DeviceID,
		req.DeviceName,
		req.PublicKey,
		s.cfg.SessionDays,
		now,
	)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to allocate tunnel peer")
		return
	}

	for _, old := range superseded {
		_ = s.wgMgr.RemovePeer(old.PublicKey)
	}
	if err := s.wgMgr.AddOrUpdatePeer(peer.PublicKey, peer.TunnelIP); err != nil {
		writeError(w, http.StatusInternalServerError, "failed to configure WireGuard peer")
		return
	}

	fallbackHost := "127.0.0.1"
	if strings.TrimSpace(s.cfg.PublicEndpoint) == "" && !s.cfg.Relay.Enabled {
		if lanIP, ipErr := config.ResolveLANBindIP(s.cfg.APIBindIP); ipErr == nil {
			fallbackHost = lanIP
		}
	}

	relayLinkPort := 0
	if s.cfg.Relay.Enabled {
		relayLinkPort = s.cfg.Relay.LinkPort()
	}

	resp := pairResponse{
		GatewayName:      s.cfg.GatewayName,
		GatewayPublicKey: s.serverPublicKey,
		Endpoint:         s.cfg.EffectivePhoneEndpoint(fallbackHost),
		TunnelIP:         peer.TunnelIP,
		DNS:              s.cfg.DNSServers,
		SessionExpiresAt: peer.ExpiresAt.Format(time.RFC3339),
		IsRelay:          s.cfg.Relay.Enabled,
		RelayLinkPort:    relayLinkPort,
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleStatus(w http.ResponseWriter, r *http.Request) {
	now := s.nowFn()
	peers, err := s.store.ListPeers()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "failed to load peers")
		return
	}

	wgStats, _ := s.wgMgr.DumpPeers()
	dtos := make([]peerStatusDTO, 0, len(peers))
	activeCount := 0
	connectedCount := 0

	for _, p := range peers {
		if !p.Revoked && now.Before(p.ExpiresAt) {
			activeCount++
		}
		dto := peerStatusDTO{
			DeviceID:   p.DeviceID,
			DeviceName: p.DeviceName,
			TunnelIP:   p.TunnelIP,
			ExpiresAt:  p.ExpiresAt.Format(time.RFC3339),
			Revoked:    p.Revoked,
		}
		if p.LastSeen != nil {
			s := p.LastSeen.Format(time.RFC3339)
			dto.LastSeen = &s
		}
		if st, ok := wgStats[p.PublicKey]; ok {
			dto.RxBytes = st.RxBytes
			dto.TxBytes = st.TxBytes
			if !st.LastHandshake.IsZero() {
				hs := st.LastHandshake.Format(time.RFC3339)
				dto.LastHandshake = &hs
				if now.Sub(st.LastHandshake) <= 3*time.Minute && !p.Revoked && now.Before(p.ExpiresAt) {
					dto.Connected = true
					connectedCount++
				}
			}
		}
		dtos = append(dtos, dto)
	}

	writeJSON(w, http.StatusOK, statusResponse{
		GatewayName:    s.cfg.GatewayName,
		Interface:      s.cfg.WGInterface,
		UptimeSeconds:  int64(now.Sub(s.startedAt).Seconds()),
		ActivePeers:    activeCount,
		ConnectedPeers: connectedCount,
		RelayEnabled:   s.cfg.Relay.Enabled,
		Peers:          dtos,
	})
}

func (s *Server) handleDeleteDevice(w http.ResponseWriter, r *http.Request) {
	deviceID := strings.TrimSpace(r.PathValue("id"))
	if deviceID == "" {
		writeError(w, http.StatusBadRequest, "device id is required")
		return
	}

	revokedPeer, err := s.store.RevokeDevice(deviceID, s.nowFn())
	if err != nil {
		if errors.Is(err, store.ErrDeviceNotFound) {
			writeError(w, http.StatusNotFound, "device not found")
			return
		}
		writeError(w, http.StatusInternalServerError, "failed to revoke device")
		return
	}

	if err := s.wgMgr.RemovePeer(revokedPeer.PublicKey); err != nil {
		writeError(w, http.StatusInternalServerError, "revoked in store but failed to remove from wg0")
		return
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"revoked":   true,
		"device_id": deviceID,
	})
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}
