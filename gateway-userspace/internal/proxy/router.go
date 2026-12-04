package proxy

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"strings"
	"sync"
	"time"

	"github.com/homelink/gateway/internal/store"
)

var (
	ErrPeerUnauthorized  = errors.New("source IP is not an active paired peer")
	ErrPeerFlowLimit     = errors.New("per-peer active flow limit exceeded")
	ErrPeerIsolation     = errors.New("peer-to-peer lateral traffic blocked by isolation policy")
	ErrDNSNotConfigured  = errors.New("no DNS servers configured")
)

type LimitsConfig struct {
	MaxFlowsPerPeer int
	TCPIdleTimeout  time.Duration
	UDPIdleTimeout  time.Duration
	DNSIdleTimeout  time.Duration
	DialTimeout     time.Duration
	DNSServers      []string
	TunnelSubnet    netip.Prefix
	GatewayTunnelIP netip.Addr
}

func DefaultLimitsConfig(subnetCIDR string, dnsServers []string) (LimitsConfig, error) {
	prefix, err := netip.ParsePrefix(subnetCIDR)
	if err != nil {
		return LimitsConfig{}, fmt.Errorf("parse wg_subnet %q: %w", subnetCIDR, err)
	}
	baseBytes := prefix.Addr().As4()
	gwIP := netip.AddrFrom4([4]byte{baseBytes[0], baseBytes[1], baseBytes[2], baseBytes[3] + 1})
	if len(dnsServers) == 0 {
		dnsServers = []string{"1.1.1.1", "9.9.9.9"}
	}
	return LimitsConfig{
		MaxFlowsPerPeer: 128,
		TCPIdleTimeout:  5 * time.Minute,
		UDPIdleTimeout:  90 * time.Second,
		DNSIdleTimeout:  30 * time.Second,
		DialTimeout:     8 * time.Second,
		DNSServers:      dnsServers,
		TunnelSubnet:    prefix,
		GatewayTunnelIP: gwIP,
	}, nil
}

type peerState struct {
	deviceID  string
	tunnelIP  netip.Addr
	ctx       context.Context
	cancel    context.CancelFunc
	flowCount int
}

// Router enforces per-peer isolation, connection limits, idle timeouts, and forwards
// peer TCP/UDP/DNS flows over normal unprivileged OS sockets (Termux compatible).
type Router struct {
	mu       sync.Mutex
	limits   LimitsConfig
	peers    map[netip.Addr]*peerState
	dialFunc func(ctx context.Context, network, address string) (net.Conn, error)
}

func NewRouter(limits LimitsConfig) *Router {
	if limits.MaxFlowsPerPeer <= 0 {
		limits.MaxFlowsPerPeer = 128
	}
	if limits.TCPIdleTimeout <= 0 {
		limits.TCPIdleTimeout = 5 * time.Minute
	}
	if limits.UDPIdleTimeout <= 0 {
		limits.UDPIdleTimeout = 90 * time.Second
	}
	if limits.DNSIdleTimeout <= 0 {
		limits.DNSIdleTimeout = 30 * time.Second
	}
	if limits.DialTimeout <= 0 {
		limits.DialTimeout = 8 * time.Second
	}
	dialer := &net.Dialer{Timeout: limits.DialTimeout, KeepAlive: 30 * time.Second}
	return &Router{
		limits:   limits,
		peers:    make(map[netip.Addr]*peerState),
		dialFunc: dialer.DialContext,
	}
}

// SyncPeers updates the active peer allowlist from the shared store.
// Any revoked or expired peer has its context canceled so active flows tear down immediately.
func (r *Router) SyncPeers(peers []store.Peer, now time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()

	active := make(map[netip.Addr]store.Peer)
	for _, p := range peers {
		if p.Revoked || !now.Before(p.ExpiresAt) {
			continue
		}
		addr := parsePeerHostAddr(p.TunnelIP)
		if !addr.IsValid() {
			continue
		}
		active[addr] = p
	}

	// Remove / revoke peers no longer active
	for ip, st := range r.peers {
		next, ok := active[ip]
		if !ok || next.DeviceID != st.deviceID {
			st.cancel()
			delete(r.peers, ip)
		}
	}

	// Add newly paired peers
	for ip, p := range active {
		if _, exists := r.peers[ip]; !exists {
			ctx, cancel := context.WithCancel(context.Background())
			r.peers[ip] = &peerState{
				deviceID: p.DeviceID,
				tunnelIP: ip,
				ctx:      ctx,
				cancel:   cancel,
			}
		}
	}
}

func (r *Router) ActiveFlowCount(peerIP netip.Addr) int {
	r.mu.Lock()
	defer r.mu.Unlock()
	if st, ok := r.peers[peerIP]; ok {
		return st.flowCount
	}
	return 0
}

func (r *Router) CloseAll() {
	r.mu.Lock()
	defer r.mu.Unlock()
	for ip, st := range r.peers {
		st.cancel()
		delete(r.peers, ip)
	}
}

// ResolveDestination chooses the outbound target host:port, redirecting DNS port 53
// traffic to the configured resolver and checking peer isolation rules.
func (r *Router) ResolveDestination(srcIP netip.Addr, dstIP netip.Addr, dstPort uint16) (string, bool, error) {
	isDNS := dstPort == 53
	if dstIP.IsValid() && r.limits.TunnelSubnet.Contains(dstIP) {
		// Allow DNS queries addressed to gateway tunnel IP (e.g. 10.66.0.1:53),
		// but block peer-to-peer lateral connections across tunnel IPs.
		if !(isDNS && dstIP == r.limits.GatewayTunnelIP) {
			return "", isDNS, ErrPeerIsolation
		}
	}

	if isDNS {
		if len(r.limits.DNSServers) == 0 {
			return "", true, ErrDNSNotConfigured
		}
		resolver := strings.TrimSpace(r.limits.DNSServers[0])
		if _, _, err := net.SplitHostPort(resolver); err == nil {
			return resolver, true, nil
		}
		return net.JoinHostPort(resolver, "53"), true, nil
	}

	return net.JoinHostPort(dstIP.String(), fmt.Sprintf("%d", dstPort)), false, nil
}

func (r *Router) acquireSlot(srcIP netip.Addr) (context.Context, func(), error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	st, ok := r.peers[srcIP]
	if !ok {
		return nil, nil, ErrPeerUnauthorized
	}
	if st.flowCount >= r.limits.MaxFlowsPerPeer {
		return nil, nil, ErrPeerFlowLimit
	}
	st.flowCount++
	released := false
	release := func() {
		r.mu.Lock()
		defer r.mu.Unlock()
		if released {
			return
		}
		released = true
		if cur, exists := r.peers[srcIP]; exists && cur == st && cur.flowCount > 0 {
			cur.flowCount--
		}
	}
	return st.ctx, release, nil
}

// HandleTCPFlow authorizes a peer TCP flow, enforces peer limits & isolation,
// opens an outbound unprivileged TCP socket, and relays bidirectionally with idle timeout.
func (r *Router) HandleTCPFlow(srcIP netip.Addr, dstIP netip.Addr, dstPort uint16, peerConn net.Conn) error {
	defer peerConn.Close()

	target, _, err := r.ResolveDestination(srcIP, dstIP, dstPort)
	if err != nil {
		return err
	}

	peerCtx, release, err := r.acquireSlot(srcIP)
	if err != nil {
		return err
	}
	defer release()

	dialCtx, cancelDial := context.WithTimeout(peerCtx, r.limits.DialTimeout)
	defer cancelDial()

	outbound, err := r.dialFunc(dialCtx, "tcp", target)
	if err != nil {
		return fmt.Errorf("outbound tcp dial %s: %w", target, err)
	}
	defer outbound.Close()

	// Tear down both sides immediately if peer is revoked or engine stops
	stopWatcher := make(chan struct{})
	go func() {
		select {
		case <-peerCtx.Done():
			_ = peerConn.Close()
			_ = outbound.Close()
		case <-stopWatcher:
		}
	}()
	defer close(stopWatcher)

	idleTimeout := r.limits.TCPIdleTimeout
	errCh := make(chan error, 2)
	go func() {
		errCh <- copyWithIdleTimeout(outbound, peerConn, idleTimeout)
		if cw, ok := outbound.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
	}()
	go func() {
		errCh <- copyWithIdleTimeout(peerConn, outbound, idleTimeout)
		if cw, ok := peerConn.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
	}()

	firstErr := <-errCh
	<-errCh
	return firstErr
}

// HandleUDPFlow authorizes a peer UDP/DNS flow, enforces peer limits & isolation,
// opens a single outbound unprivileged UDP socket, and relays datagrams until idle timeout.
func (r *Router) HandleUDPFlow(srcIP netip.Addr, dstIP netip.Addr, dstPort uint16, peerConn net.Conn) error {
	defer peerConn.Close()

	target, isDNS, err := r.ResolveDestination(srcIP, dstIP, dstPort)
	if err != nil {
		return err
	}

	peerCtx, release, err := r.acquireSlot(srcIP)
	if err != nil {
		return err
	}
	defer release()

	dialCtx, cancelDial := context.WithTimeout(peerCtx, r.limits.DialTimeout)
	defer cancelDial()

	outbound, err := r.dialFunc(dialCtx, "udp", target)
	if err != nil {
		return fmt.Errorf("outbound udp dial %s: %w", target, err)
	}
	defer outbound.Close()

	idleTimeout := r.limits.UDPIdleTimeout
	if isDNS {
		idleTimeout = r.limits.DNSIdleTimeout
	}

	stopWatcher := make(chan struct{})
	go func() {
		select {
		case <-peerCtx.Done():
			_ = peerConn.Close()
			_ = outbound.Close()
		case <-stopWatcher:
		}
	}()
	defer close(stopWatcher)

	done := make(chan error, 2)
	go func() {
		done <- relayDatagrams(outbound, peerConn, idleTimeout)
	}()
	go func() {
		done <- relayDatagrams(peerConn, outbound, idleTimeout)
	}()

	err1 := <-done
	// Once one side expires or closes, unblock the other direction immediately.
	_ = peerConn.Close()
	_ = outbound.Close()
	<-done
	return err1
}

func copyWithIdleTimeout(dst net.Conn, src net.Conn, timeout time.Duration) error {
	buf := make([]byte, 32*1024)
	for {
		_ = src.SetReadDeadline(time.Now().Add(timeout))
		n, readErr := src.Read(buf)
		if n > 0 {
			_ = dst.SetWriteDeadline(time.Now().Add(timeout))
			if _, writeErr := dst.Write(buf[:n]); writeErr != nil {
				return writeErr
			}
		}
		if readErr != nil {
			if errors.Is(readErr, io.EOF) {
				return nil
			}
			return readErr
		}
	}
}

func relayDatagrams(dst net.Conn, src net.Conn, timeout time.Duration) error {
	buf := make([]byte, 64*1024)
	for {
		_ = src.SetReadDeadline(time.Now().Add(timeout))
		n, readErr := src.Read(buf)
		if n > 0 {
			_ = dst.SetWriteDeadline(time.Now().Add(timeout))
			if _, writeErr := dst.Write(buf[:n]); writeErr != nil {
				return writeErr
			}
		}
		if readErr != nil {
			if errors.Is(readErr, io.EOF) {
				return nil
			}
			return readErr
		}
	}
}

func parsePeerHostAddr(cidr string) netip.Addr {
	clean := strings.TrimSpace(cidr)
	if clean == "" {
		return netip.Addr{}
	}
	if prefix, err := netip.ParsePrefix(clean); err == nil {
		return prefix.Addr()
	}
	if addr, err := netip.ParseAddr(clean); err == nil {
		return addr
	}
	return netip.Addr{}
}
