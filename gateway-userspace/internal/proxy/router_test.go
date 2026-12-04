package proxy

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"sync"
	"testing"
	"time"

	"github.com/homelink/gateway/internal/store"
)

func activePeer(id, ip string) store.Peer {
	return store.Peer{
		DeviceID:   id,
		DeviceName: id,
		TunnelIP:   ip,
		ExpiresAt:  time.Now().UTC().Add(24 * time.Hour),
	}
}

func TestTCPFlowForwardingAndIdleTimeout(t *testing.T) {
	// Echo TCP listener representing an outbound internet destination
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen tcp: %v", err)
	}
	defer ln.Close()
	go func() {
		for {
			c, acceptErr := ln.Accept()
			if acceptErr != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}(c)
		}
	}()

	limits, err := DefaultLimitsConfig("10.66.0.0/24", []string{"1.1.1.1"})
	if err != nil {
		t.Fatalf("DefaultLimitsConfig: %v", err)
	}
	limits.TCPIdleTimeout = 200 * time.Millisecond
	router := NewRouter(limits)

	peerA := netip.MustParseAddr("10.66.0.2")
	router.SyncPeers([]store.Peer{activePeer("peer-a", "10.66.0.2/32")}, time.Now().UTC())

	tcpAddr := ln.Addr().(*net.TCPAddr)
	dstIP := netip.MustParseAddr(tcpAddr.IP.String())
	dstPort := uint16(tcpAddr.Port)

	clientSide, tunnelSide := net.Pipe()
	done := make(chan error, 1)
	go func() {
		done <- router.HandleTCPFlow(peerA, dstIP, dstPort, tunnelSide)
	}()

	msg := []byte("hello-homelink-userspace-tcp")
	if _, err := clientSide.Write(msg); err != nil {
		t.Fatalf("write to tcp pipe: %v", err)
	}
	buf := make([]byte, len(msg))
	if _, err := io.ReadFull(clientSide, buf); err != nil {
		t.Fatalf("read echoed tcp response: %v", err)
	}
	if !bytes.Equal(buf, msg) {
		t.Fatalf("expected %q, got %q", msg, buf)
	}

	// Verify idle timeout tears down inactive connection and releases flow slot
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatalf("expected idle TCP flow to terminate")
	}
	_ = clientSide.Close()
	if cnt := router.ActiveFlowCount(peerA); cnt != 0 {
		t.Fatalf("expected 0 active flows after close, got %d", cnt)
	}
}

func TestUDPAndDNSFlowForwarding(t *testing.T) {
	// Mock UDP resolver / echo server
	udpAddr, _ := net.ResolveUDPAddr("udp", "127.0.0.1:0")
	mockDNS, err := net.ListenUDP("udp", udpAddr)
	if err != nil {
		t.Fatalf("ListenUDP: %v", err)
	}
	defer mockDNS.Close()

	go func() {
		buf := make([]byte, 2048)
		for {
			n, remote, readErr := mockDNS.ReadFromUDP(buf)
			if readErr != nil {
				return
			}
			reply := append([]byte("dns-reply:"), buf[:n]...)
			_, _ = mockDNS.WriteToUDP(reply, remote)
		}
	}()

	limits, _ := DefaultLimitsConfig("10.66.0.0/24", []string{mockDNS.LocalAddr().String()})
	limits.DNSIdleTimeout = 250 * time.Millisecond
	router := NewRouter(limits)

	peerA := netip.MustParseAddr("10.66.0.2")
	router.SyncPeers([]store.Peer{activePeer("peer-a", "10.66.0.2/32")}, time.Now().UTC())

	// Query sent to gateway's tunnel IP port 53 must redirect to mockDNS
	clientSide, tunnelSide := net.Pipe()
	defer clientSide.Close()

	done := make(chan error, 1)
	go func() {
		done <- router.HandleUDPFlow(peerA, limits.GatewayTunnelIP, 53, tunnelSide)
	}()

	query := []byte("example.com A?")
	if _, err := clientSide.Write(query); err != nil {
		t.Fatalf("write dns query: %v", err)
	}
	replyBuf := make([]byte, 256)
	n, err := clientSide.Read(replyBuf)
	if err != nil {
		t.Fatalf("read dns reply: %v", err)
	}
	if string(replyBuf[:n]) != "dns-reply:example.com A?" {
		t.Fatalf("unexpected dns reply: %q", string(replyBuf[:n]))
	}

	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatalf("expected DNS idle timeout to close UDP flow")
	}
}

func TestPeerIsolationAndPerPeerConnectionLimits(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()

	var connsMu sync.Mutex
	var openServerConns []net.Conn
	defer func() {
		connsMu.Lock()
		for _, c := range openServerConns {
			_ = c.Close()
		}
		connsMu.Unlock()
	}()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			connsMu.Lock()
			openServerConns = append(openServerConns, c)
			connsMu.Unlock()
		}
	}()

	limits, _ := DefaultLimitsConfig("10.66.0.0/24", []string{"1.1.1.1"})
	limits.MaxFlowsPerPeer = 2
	limits.TCPIdleTimeout = 5 * time.Second
	router := NewRouter(limits)
	// Bypass OS loopback restriction inside unit test: use real tcp dial to ln
	router.dialFunc = func(ctx context.Context, network, address string) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, network, address)
	}

	peerA := netip.MustParseAddr("10.66.0.2")
	peerB := netip.MustParseAddr("10.66.0.3")
	spoofed := netip.MustParseAddr("10.66.0.99")
	router.SyncPeers([]store.Peer{
		activePeer("peer-a", "10.66.0.2/32"),
		activePeer("peer-b", "10.66.0.3/32"),
	}, time.Now().UTC())

	tcpAddr := ln.Addr().(*net.TCPAddr)
	dstIP := netip.MustParseAddr(tcpAddr.IP.String())
	dstPort := uint16(tcpAddr.Port)

	// 1. Spoofed / unpaired peer IP rejected immediately
	cSpoof, tSpoof := net.Pipe()
	defer cSpoof.Close()
	if err := router.HandleTCPFlow(spoofed, dstIP, dstPort, tSpoof); !errors.Is(err, ErrPeerUnauthorized) {
		t.Fatalf("expected ErrPeerUnauthorized for spoofed IP, got %v", err)
	}

	// 2. Peer-to-peer lateral traffic inside tunnel subnet blocked
	cLat, tLat := net.Pipe()
	defer cLat.Close()
	if err := router.HandleTCPFlow(peerA, peerB, 8080, tLat); !errors.Is(err, ErrPeerIsolation) {
		t.Fatalf("expected ErrPeerIsolation for lateral peer traffic, got %v", err)
	}

	// 3. Exhaust Peer A's 2-flow limit
	var clientConns []net.Conn
	var wg sync.WaitGroup
	for i := 0; i < 2; i++ {
		c, p := net.Pipe()
		clientConns = append(clientConns, c)
		wg.Add(1)
		go func() {
			defer wg.Done()
			_ = router.HandleTCPFlow(peerA, dstIP, dstPort, p)
		}()
	}
	deadline := time.Now().Add(2 * time.Second)
	for router.ActiveFlowCount(peerA) < 2 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	if router.ActiveFlowCount(peerA) != 2 {
		t.Fatalf("expected peerA active flows == 2, got %d", router.ActiveFlowCount(peerA))
	}

	// 3rd flow for Peer A must fail with ErrPeerFlowLimit
	cOver, pOver := net.Pipe()
	defer cOver.Close()
	if err := router.HandleTCPFlow(peerA, dstIP, dstPort, pOver); !errors.Is(err, ErrPeerFlowLimit) {
		t.Fatalf("expected ErrPeerFlowLimit on 3rd flow for peerA, got %v", err)
	}

	// 4. Isolation: Peer B must still be allowed while Peer A is maxed out!
	cB, pB := net.Pipe()
	clientConns = append(clientConns, cB)
	peerBDone := make(chan error, 1)
	go func() {
		peerBDone <- router.HandleTCPFlow(peerB, dstIP, dstPort, pB)
	}()
	deadline = time.Now().Add(2 * time.Second)
	for router.ActiveFlowCount(peerB) < 1 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	if router.ActiveFlowCount(peerB) != 1 {
		t.Fatalf("expected peerB to succeed independently while peerA saturated; peerB flows=%d", router.ActiveFlowCount(peerB))
	}

	// 5. Revoking Peer A immediately closes Peer A's flows without disconnecting Peer B
	router.SyncPeers([]store.Peer{activePeer("peer-b", "10.66.0.3/32")}, time.Now().UTC())
	wg.Wait()
	if router.ActiveFlowCount(peerB) != 1 {
		t.Fatalf("revoking peerA should not disrupt peerB; peerB flows=%d", router.ActiveFlowCount(peerB))
	}

	for _, c := range clientConns {
		_ = c.Close()
	}
	select {
	case <-peerBDone:
	case <-time.After(2 * time.Second):
		t.Fatalf("peerB flow did not exit after client close")
	}
	_ = fmt.Sprintf("")
}
