package api

import (
	"bytes"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/homelink/gateway/internal/config"
	"github.com/homelink/gateway/internal/store"
	"github.com/homelink/gateway/internal/wg"
)

type fakePeerSyncer struct {
	peers map[string]string
}

func newFakePeerSyncer() *fakePeerSyncer {
	return &fakePeerSyncer{peers: make(map[string]string)}
}

func (f *fakePeerSyncer) AddOrUpdatePeer(publicKey string, allowedIP string) error {
	f.peers[publicKey] = allowedIP
	return nil
}

func (f *fakePeerSyncer) RemovePeer(publicKey string) error {
	delete(f.peers, publicKey)
	return nil
}

func (f *fakePeerSyncer) DumpPeers() (map[string]wg.PeerStats, error) {
	return map[string]wg.PeerStats{}, nil
}

func TestPairStatusDeleteAndBadTokenLockout(t *testing.T) {
	dir := t.TempDir()
	cfg := config.Default()
	cfg.DataDir = dir
	cfg.PublicEndpoint = "home.example.net"

	st, err := store.New(dir, cfg.WGSubnet)
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	now := time.Now().UTC()
	if _, err := st.CreatePairingToken("654321", 5*time.Minute, now); err != nil {
		t.Fatalf("CreatePairingToken: %v", err)
	}

	priv, _ := ecdh.X25519().GenerateKey(rand.Reader)
	devPub := base64.StdEncoding.EncodeToString(priv.PublicKey().Bytes())

	syncer := newFakePeerSyncer()
	srv := NewServer(cfg, st, syncer, "srvPubKey==", "secret-admin-token")
	handler := srv.Handler()

	// Valid /pair
	body, _ := json.Marshal(map[string]string{
		"token":       "654321",
		"device_id":   "phone-1",
		"device_name": "Pixel",
		"public_key":  devPub,
	})
	req := httptest.NewRequest(http.MethodPost, "/pair", bytes.NewReader(body))
	req.RemoteAddr = "192.168.1.25:50000"
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on /pair, got %d (%s)", rec.Code, rec.Body.String())
	}
	if syncer.peers[devPub] != "10.66.0.2/32" {
		t.Fatalf("expected peer allowed-ip 10.66.0.2/32, got %q", syncer.peers[devPub])
	}

	// Authenticated /status
	statusReq := httptest.NewRequest(http.MethodGet, "/status", nil)
	statusReq.RemoteAddr = "192.168.1.25:50001"
	statusReq.Header.Set("Authorization", "Bearer secret-admin-token")
	statusRec := httptest.NewRecorder()
	handler.ServeHTTP(statusRec, statusReq)
	if statusRec.Code != http.StatusOK {
		t.Fatalf("expected 200 on /status, got %d", statusRec.Code)
	}

	// Unauthenticated DELETE rejected
	delUnauth := httptest.NewRequest(http.MethodDelete, "/devices/phone-1", nil)
	delUnauth.RemoteAddr = "192.168.1.25:50002"
	delUnauthRec := httptest.NewRecorder()
	handler.ServeHTTP(delUnauthRec, delUnauth)
	if delUnauthRec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 on unauth DELETE, got %d", delUnauthRec.Code)
	}

	// Authenticated DELETE revokes and removes peer
	delReq := httptest.NewRequest(http.MethodDelete, "/devices/phone-1", nil)
	delReq.RemoteAddr = "192.168.1.25:50003"
	delReq.Header.Set("Authorization", "Bearer secret-admin-token")
	delRec := httptest.NewRecorder()
	handler.ServeHTTP(delRec, delReq)
	if delRec.Code != http.StatusOK {
		t.Fatalf("expected 200 on DELETE, got %d", delRec.Code)
	}
	if _, stillPresent := syncer.peers[devPub]; stillPresent {
		t.Fatalf("expected peer removed from wg0 after DELETE")
	}

	// 5 bad tokens trigger lockout -> 429 on 6th
	for i := 0; i < 5; i++ {
		badBody, _ := json.Marshal(map[string]string{
			"token":       "999999",
			"device_id":   "attacker",
			"device_name": "Evil",
			"public_key":  devPub,
		})
		badReq := httptest.NewRequest(http.MethodPost, "/pair", bytes.NewReader(badBody))
		badReq.RemoteAddr = "192.168.1.99:55555"
		badRec := httptest.NewRecorder()
		handler.ServeHTTP(badRec, badReq)
		if badRec.Code != http.StatusUnauthorized {
			t.Fatalf("attempt %d: expected 401, got %d", i+1, badRec.Code)
		}
	}

	lockedReq := httptest.NewRequest(http.MethodPost, "/pair", bytes.NewReader(body))
	lockedReq.RemoteAddr = "192.168.1.99:55556"
	lockedRec := httptest.NewRecorder()
	handler.ServeHTTP(lockedRec, lockedReq)
	if lockedRec.Code != http.StatusTooManyRequests {
		t.Fatalf("expected 429 lockout after repeated bad tokens, got %d", lockedRec.Code)
	}
}

func TestPairUsesRelayEndpointWhenEnabled(t *testing.T) {
	dir := t.TempDir()
	cfg := config.Default()
	cfg.DataDir = dir
	cfg.PublicEndpoint = "192.168.1.50"
	cfg.Relay = config.RelayConfig{
		Enabled:        true,
		RelayPublicKey: "rAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE=",
		RelayEndpoint:  "203.0.113.88:51821",
		LinkIP:         "10.77.0.2/32",
		LinkInterface:  "wg-relay",
		PublicWGPort:   51820,
	}
	if err := cfg.Validate(); err != nil {
		t.Fatalf("cfg.Validate: %v", err)
	}

	st, err := store.New(dir, cfg.WGSubnet)
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	now := time.Now().UTC()
	if _, err := st.CreatePairingToken("123123", 5*time.Minute, now); err != nil {
		t.Fatalf("CreatePairingToken: %v", err)
	}

	priv, _ := ecdh.X25519().GenerateKey(rand.Reader)
	devPub := base64.StdEncoding.EncodeToString(priv.PublicKey().Bytes())

	syncer := newFakePeerSyncer()
	srv := NewServer(cfg, st, syncer, "srvPubKey==", "secret-admin-token")
	body, _ := json.Marshal(map[string]string{
		"token":       "123123",
		"device_id":   "phone-relay-1",
		"device_name": "Pixel Relay",
		"public_key":  devPub,
	})
	req := httptest.NewRequest(http.MethodPost, "/pair", bytes.NewReader(body))
	req.RemoteAddr = "192.168.1.25:50000"
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 on /pair, got %d (%s)", rec.Code, rec.Body.String())
	}

	var parsed pairResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &parsed); err != nil {
		t.Fatalf("unmarshal /pair response: %v", err)
	}
	if parsed.Endpoint != "203.0.113.88:51820" {
		t.Fatalf("expected relay endpoint 203.0.113.88:51820, got %q", parsed.Endpoint)
	}
	if !parsed.IsRelay || parsed.RelayLinkPort != 51821 {
		t.Fatalf("expected is_relay=true and relay_link_port=51821, got is_relay=%v port=%d", parsed.IsRelay, parsed.RelayLinkPort)
	}
}
