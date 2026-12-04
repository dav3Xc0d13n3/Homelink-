package store

import (
	"testing"
	"time"
)

func TestSingleUseAndExpiredTokens(t *testing.T) {
	dir := t.TempDir()
	st, err := New(dir, "10.66.0.0/24")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}

	now := time.Date(2026, 12, 1, 12, 0, 0, 0, time.UTC)
	if _, err := st.CreatePairingToken("482915", 5*time.Minute, now); err != nil {
		t.Fatalf("CreatePairingToken failed: %v", err)
	}

	// Wrong token rejected
	if err := st.ConsumePairingToken("111111", now.Add(time.Minute)); err != ErrTokenInvalidOrExpired {
		t.Fatalf("expected ErrTokenInvalidOrExpired, got %v", err)
	}

	// Valid token succeeds once
	if err := st.ConsumePairingToken("482915", now.Add(2*time.Minute)); err != nil {
		t.Fatalf("expected token to succeed, got %v", err)
	}

	// Replay rejected as already used
	if err := st.ConsumePairingToken("482915", now.Add(3*time.Minute)); err != ErrTokenAlreadyUsed {
		t.Fatalf("expected ErrTokenAlreadyUsed, got %v", err)
	}

	// Expired token rejected
	if _, err := st.CreatePairingToken("777888", 5*time.Minute, now); err != nil {
		t.Fatalf("CreatePairingToken failed: %v", err)
	}
	if err := st.ConsumePairingToken("777888", now.Add(6*time.Minute)); err != ErrTokenInvalidOrExpired {
		t.Fatalf("expected ErrTokenInvalidOrExpired for expired token, got %v", err)
	}
}

func TestPeerAllocationAndRevocation(t *testing.T) {
	dir := t.TempDir()
	st, err := New(dir, "10.66.0.0/24")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}

	now := time.Date(2026, 12, 1, 12, 0, 0, 0, time.UTC)
	p1, _, err := st.RegisterOrRenewPeer("dev-1", "Pixel 9", "pub1", 30, now)
	if err != nil {
		t.Fatalf("Register p1 failed: %v", err)
	}
	if p1.TunnelIP != "10.66.0.2/32" {
		t.Fatalf("expected 10.66.0.2/32, got %s", p1.TunnelIP)
	}

	p2, _, err := st.RegisterOrRenewPeer("dev-2", "Tablet", "pub2", 30, now)
	if err != nil {
		t.Fatalf("Register p2 failed: %v", err)
	}
	if p2.TunnelIP != "10.66.0.3/32" {
		t.Fatalf("expected 10.66.0.3/32, got %s", p2.TunnelIP)
	}

	if _, err := st.RevokeDevice("dev-1", now.Add(time.Hour)); err != nil {
		t.Fatalf("RevokeDevice failed: %v", err)
	}

	active, _, err := st.ActivePeers(now.Add(2 * time.Hour))
	if err != nil {
		t.Fatalf("ActivePeers failed: %v", err)
	}
	if len(active) != 1 || active[0].DeviceID != "dev-2" {
		t.Fatalf("expected only dev-2 active, got %+v", active)
	}
}
