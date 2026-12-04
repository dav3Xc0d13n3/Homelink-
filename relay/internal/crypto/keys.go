package crypto

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

type RelayKeys struct {
	PrivateKeyPath string
	PublicKey      string
}

func EnsureDataDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("create data_dir %s: %w", dir, err)
	}
	return os.Chmod(dir, 0o700)
}

// EnsureRelayKeys creates or loads the VPS WireGuard link keypair.
// Private key is stored with 0600 permissions and never printed or returned outside this struct.
func EnsureRelayKeys(dataDir string) (RelayKeys, error) {
	if err := EnsureDataDir(dataDir); err != nil {
		return RelayKeys{}, err
	}
	privPath := filepath.Join(dataDir, "wg-link.key")
	pubPath := filepath.Join(dataDir, "wg-link.pub")

	if rawPriv, err := os.ReadFile(privPath); err == nil {
		privBytes, decErr := base64.StdEncoding.DecodeString(strings.TrimSpace(string(rawPriv)))
		if decErr == nil && len(privBytes) == 32 {
			privKey, keyErr := ecdh.X25519().NewPrivateKey(privBytes)
			if keyErr == nil {
				_ = os.Chmod(privPath, 0o600)
				pubB64 := base64.StdEncoding.EncodeToString(privKey.PublicKey().Bytes())
				_ = os.WriteFile(pubPath, []byte(pubB64+"\n"), 0o644)
				return RelayKeys{
					PrivateKeyPath: privPath,
					PublicKey:      pubB64,
				}, nil
			}
		}
	}

	privKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return RelayKeys{}, fmt.Errorf("generate X25519 relay key: %w", err)
	}
	privB64 := base64.StdEncoding.EncodeToString(privKey.Bytes())
	pubB64 := base64.StdEncoding.EncodeToString(privKey.PublicKey().Bytes())

	if err := writeFileAtomic(privPath, []byte(privB64+"\n"), 0o600); err != nil {
		return RelayKeys{}, fmt.Errorf("write relay private key: %w", err)
	}
	if err := writeFileAtomic(pubPath, []byte(pubB64+"\n"), 0o644); err != nil {
		return RelayKeys{}, fmt.Errorf("write relay public key: %w", err)
	}

	return RelayKeys{
		PrivateKeyPath: privPath,
		PublicKey:      pubB64,
	}, nil
}

func ValidateWireGuardPublicKey(b64 string) error {
	trimmed := strings.TrimSpace(b64)
	if trimmed == "" {
		return errors.New("gateway public key is required")
	}
	raw, err := base64.StdEncoding.DecodeString(trimmed)
	if err != nil {
		return errors.New("gateway public key must be valid base64")
	}
	if len(raw) != 32 {
		return errors.New("gateway public key must decode to exactly 32 bytes")
	}
	var nonZero byte
	for _, b := range raw {
		nonZero |= b
	}
	if nonZero == 0 {
		return errors.New("gateway public key cannot be all zeros")
	}
	return nil
}

func SaveGatewayPublicKey(dataDir string, pubKey string) error {
	if err := ValidateWireGuardPublicKey(pubKey); err != nil {
		return err
	}
	if err := EnsureDataDir(dataDir); err != nil {
		return err
	}
	path := filepath.Join(dataDir, "gateway.pub")
	return writeFileAtomic(path, []byte(strings.TrimSpace(pubKey)+"\n"), 0o600)
}

func LoadGatewayPublicKey(dataDir string) (string, error) {
	path := filepath.Join(dataDir, "gateway.pub")
	raw, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return "", nil
		}
		return "", err
	}
	pub := strings.TrimSpace(string(raw))
	if pub == "" {
		return "", nil
	}
	if err := ValidateWireGuardPublicKey(pub); err != nil {
		return "", err
	}
	return pub, nil
}

func writeFileAtomic(path string, data []byte, mode os.FileMode) error {
	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer func() {
		_ = os.Remove(tmpName)
	}()

	if err := tmp.Chmod(mode); err != nil {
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
