package crypto

import (
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/hex"
	"encoding/pem"
	"errors"
	"fmt"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"
)

type ServerKeys struct {
	PrivateKeyPath string
	PublicKey      string
}

type TLSAssets struct {
	CertPath        string
	KeyPath         string
	SPKIFingerprint string
	Certificate     tls.Certificate
}

func EnsureDataDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("create data_dir %s: %w", dir, err)
	}
	return os.Chmod(dir, 0o700)
}

// EnsureServerWGKeys creates or loads the server X25519 WireGuard keypair for wg0.
// Private key is written with 0600 permissions and never returned or logged.
func EnsureServerWGKeys(dataDir string) (ServerKeys, error) {
	return ensureNamedWGKeys(dataDir, "wg0")
}

// EnsureRelayWGKeys creates or loads the outbound wg-relay X25519 keypair used to connect to the VPS relay.
// Private key is written with 0600 permissions and never returned or logged.
func EnsureRelayWGKeys(dataDir string) (ServerKeys, error) {
	return ensureNamedWGKeys(dataDir, "wg-relay")
}

func ensureNamedWGKeys(dataDir string, name string) (ServerKeys, error) {
	if err := EnsureDataDir(dataDir); err != nil {
		return ServerKeys{}, err
	}
	privPath := filepath.Join(dataDir, name+".key")
	pubPath := filepath.Join(dataDir, name+".pub")

	if rawPriv, err := os.ReadFile(privPath); err == nil {
		privStr := strings.TrimSpace(string(rawPriv))
		privBytes, err := base64.StdEncoding.DecodeString(privStr)
		if err == nil && len(privBytes) == 32 {
			privKey, err := ecdh.X25519().NewPrivateKey(privBytes)
			if err == nil {
				_ = os.Chmod(privPath, 0o600)
				pubB64 := base64.StdEncoding.EncodeToString(privKey.PublicKey().Bytes())
				_ = os.WriteFile(pubPath, []byte(pubB64+"\n"), 0o644)
				return ServerKeys{
					PrivateKeyPath: privPath,
					PublicKey:      pubB64,
				}, nil
			}
		}
	}

	privKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return ServerKeys{}, fmt.Errorf("generate X25519 %s key: %w", name, err)
	}
	privB64 := base64.StdEncoding.EncodeToString(privKey.Bytes())
	pubB64 := base64.StdEncoding.EncodeToString(privKey.PublicKey().Bytes())

	if err := writeFileAtomic(privPath, []byte(privB64+"\n"), 0o600); err != nil {
		return ServerKeys{}, fmt.Errorf("write %s private key: %w", name, err)
	}
	if err := writeFileAtomic(pubPath, []byte(pubB64+"\n"), 0o644); err != nil {
		return ServerKeys{}, fmt.Errorf("write %s public key: %w", name, err)
	}

	return ServerKeys{
		PrivateKeyPath: privPath,
		PublicKey:      pubB64,
	}, nil
}

// EnsureAdminToken creates or loads a 256-bit random bearer token for /status and /devices/{id}.
func EnsureAdminToken(dataDir string) (string, error) {
	if err := EnsureDataDir(dataDir); err != nil {
		return "", err
	}
	tokenPath := filepath.Join(dataDir, "admin.token")
	if raw, err := os.ReadFile(tokenPath); err == nil {
		tok := strings.TrimSpace(string(raw))
		if len(tok) >= 32 {
			_ = os.Chmod(tokenPath, 0o600)
			return tok, nil
		}
	}

	buf := make([]byte, 32)
	if _, err := rand.Read(buf); err != nil {
		return "", fmt.Errorf("generate admin token: %w", err)
	}
	tok := hex.EncodeToString(buf)
	if err := writeFileAtomic(tokenPath, []byte(tok+"\n"), 0o600); err != nil {
		return "", fmt.Errorf("write admin token: %w", err)
	}
	return tok, nil
}

// EnsureSelfSignedTLS creates or loads the self-signed ECDSA P-256 TLS cert for the LAN pairing API.
func EnsureSelfSignedTLS(dataDir string, bindIP string) (TLSAssets, error) {
	if err := EnsureDataDir(dataDir); err != nil {
		return TLSAssets{}, err
	}
	certPath := filepath.Join(dataDir, "tls.crt")
	keyPath := filepath.Join(dataDir, "tls.key")

	if cert, err := tls.LoadX509KeyPair(certPath, keyPath); err == nil {
		leaf, err := x509.ParseCertificate(cert.Certificate[0])
		if err == nil && time.Now().Add(7*24*time.Hour).Before(leaf.NotAfter) {
			_ = os.Chmod(keyPath, 0o600)
			return TLSAssets{
				CertPath:        certPath,
				KeyPath:         keyPath,
				SPKIFingerprint: ComputeSPKIFingerprint(leaf),
				Certificate:     cert,
			}, nil
		}
	}

	privKey, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return TLSAssets{}, fmt.Errorf("generate ECDSA TLS key: %w", err)
	}

	serialLimit := new(big.Int).Lsh(big.NewInt(1), 128)
	serial, err := rand.Int(rand.Reader, serialLimit)
	if err != nil {
		return TLSAssets{}, fmt.Errorf("generate TLS serial: %w", err)
	}

	hostname, _ := os.Hostname()
	dnsNames := []string{"localhost", "homelink.local"}
	if hostname != "" {
		dnsNames = append(dnsNames, hostname)
	}

	ips := []net.IP{net.ParseIP("127.0.0.1")}
	if parsedBind := net.ParseIP(bindIP); parsedBind != nil {
		ips = append(ips, parsedBind)
	}

	now := time.Now().UTC()
	tmpl := x509.Certificate{
		SerialNumber: serial,
		Subject: pkix.Name{
			CommonName:   "HomeLink Gateway",
			Organization: []string{"HomeLink"},
		},
		NotBefore:             now.Add(-5 * time.Minute),
		NotAfter:              now.Add(3650 * 24 * time.Hour),
		KeyUsage:              x509.KeyUsageKeyEncipherment | x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		DNSNames:              dnsNames,
		IPAddresses:           ips,
	}

	derBytes, err := x509.CreateCertificate(rand.Reader, &tmpl, &tmpl, &privKey.PublicKey, privKey)
	if err != nil {
		return TLSAssets{}, fmt.Errorf("create self-signed cert: %w", err)
	}

	keyDER, err := x509.MarshalECPrivateKey(privKey)
	if err != nil {
		return TLSAssets{}, fmt.Errorf("marshal TLS private key: %w", err)
	}

	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: derBytes})
	keyPEM := pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER})

	if err := writeFileAtomic(certPath, certPEM, 0o644); err != nil {
		return TLSAssets{}, fmt.Errorf("write TLS cert: %w", err)
	}
	if err := writeFileAtomic(keyPath, keyPEM, 0o600); err != nil {
		return TLSAssets{}, fmt.Errorf("write TLS key: %w", err)
	}

	pair, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		return TLSAssets{}, fmt.Errorf("load generated TLS pair: %w", err)
	}
	leaf, err := x509.ParseCertificate(derBytes)
	if err != nil {
		return TLSAssets{}, err
	}

	return TLSAssets{
		CertPath:        certPath,
		KeyPath:         keyPath,
		SPKIFingerprint: ComputeSPKIFingerprint(leaf),
		Certificate:     pair,
	}, nil
}

func ComputeSPKIFingerprint(cert *x509.Certificate) string {
	sum := sha256.Sum256(cert.RawSubjectPublicKeyInfo)
	return "sha256/" + base64.StdEncoding.EncodeToString(sum[:])
}

func ValidateWireGuardPublicKey(b64 string) error {
	trimmed := strings.TrimSpace(b64)
	if trimmed == "" {
		return errors.New("public_key is required")
	}
	raw, err := base64.StdEncoding.DecodeString(trimmed)
	if err != nil {
		return errors.New("public_key must be valid base64")
	}
	if len(raw) != 32 {
		return errors.New("public_key must decode to exactly 32 bytes")
	}
	// Reject all-zero low-order public key
	var nonZero byte
	for _, b := range raw {
		nonZero |= b
	}
	if nonZero == 0 {
		return errors.New("public_key cannot be all zeros")
	}
	return nil
}

func GenerateSixDigitToken() (string, error) {
	n, err := rand.Int(rand.Reader, big.NewInt(1000000))
	if err != nil {
		return "", err
	}
	return fmt.Sprintf("%06d", n.Int64()), nil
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
