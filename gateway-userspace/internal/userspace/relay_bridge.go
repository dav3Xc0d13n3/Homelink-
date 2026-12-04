package userspace

import (
	"context"
	"fmt"
	"log"
	"net"
	"net/netip"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/homelink/gateway/internal/config"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

// RelayBridge connects outbound from unprivileged Termux to the Stage 8 VPS relay
// using wireguard-go netstack (wg-relay, PersistentKeepalive=25) and forwards DNATed
// UDP 51820 WireGuard packets to/from the local userspace wg0 listener on 127.0.0.1.
type RelayBridge struct {
	cfg           config.Config
	relayPrivHex  string
	relayPubB64   string
	relayPubHex   string
	relayEndpoint string
	relayAllowed  string
	wgDev         *device.Device
	relayNet      *netstack.Net
	cancel        context.CancelFunc
	wg            sync.WaitGroup
}

func StartRelayBridge(ctx context.Context, cfg config.Config, relayPrivKeyPath string) (*RelayBridge, error) {
	rawPriv, err := os.ReadFile(relayPrivKeyPath)
	if err != nil {
		return nil, fmt.Errorf("read relay private key: %w", err)
	}
	privHex, err := base64KeyToHex(strings.TrimSpace(string(rawPriv)))
	if err != nil {
		return nil, fmt.Errorf("decode relay private key: %w", err)
	}
	pubHex, err := base64KeyToHex(cfg.Relay.RelayPublicKey)
	if err != nil {
		return nil, fmt.Errorf("decode relay_public_key: %w", err)
	}

	linkPrefix, err := netip.ParsePrefix(cfg.Relay.LinkIP)
	if err != nil {
		return nil, fmt.Errorf("parse relay.link_ip %q: %w", cfg.Relay.LinkIP, err)
	}

	tunDev, tnet, err := netstack.CreateNetTUN(
		[]netip.Addr{linkPrefix.Addr()},
		nil,
		cfg.WGMTU,
	)
	if err != nil {
		return nil, fmt.Errorf("create netstack wg-relay TUN: %w", err)
	}

	logger := device.NewLogger(device.LogLevelError, "(wg-relay) ")
	wgDev := device.NewDevice(tunDev, conn.NewDefaultBind(), logger)

	linkEndpoint := cfg.Relay.NormalizedLinkEndpoint()
	resolvedEP, resolveErr := resolveHostPortIP(linkEndpoint)
	if resolveErr != nil {
		resolvedEP = linkEndpoint
	}
	allowedIP := cfg.Relay.RelayServerLinkPeerIP()

	uapi := fmt.Sprintf(
		"private_key=%s\npublic_key=%s\nendpoint=%s\nallowed_ip=%s\npersistent_keepalive_interval=25\n",
		privHex, pubHex, resolvedEP, allowedIP,
	)
	if err := wgDev.IpcSet(uapi); err != nil {
		wgDev.Close()
		return nil, fmt.Errorf("configure userspace wg-relay peer: %w", err)
	}
	if err := wgDev.Up(); err != nil {
		wgDev.Close()
		return nil, fmt.Errorf("bring up userspace wg-relay: %w", err)
	}

	listenAddr := &net.UDPAddr{
		IP:   linkPrefix.Addr().AsSlice(),
		Port: cfg.Relay.EffectivePublicWGPort(),
	}
	relayPacketConn, err := tnet.ListenUDP(listenAddr)
	if err != nil {
		wgDev.Close()
		return nil, fmt.Errorf("listen on wg-relay UDP %s: %w", listenAddr, err)
	}

	localTarget, err := net.ResolveUDPAddr("udp4", fmt.Sprintf("127.0.0.1:%d", cfg.WGPort))
	if err != nil {
		_ = relayPacketConn.Close()
		wgDev.Close()
		return nil, err
	}
	localSock, err := net.DialUDP("udp4", nil, localTarget)
	if err != nil {
		_ = relayPacketConn.Close()
		wgDev.Close()
		return nil, fmt.Errorf("dial local wg0 listener %s: %w", localTarget, err)
	}

	bridgeCtx, cancel := context.WithCancel(ctx)
	rb := &RelayBridge{
		cfg:           cfg,
		relayPrivHex:  privHex,
		relayPubB64:   cfg.Relay.RelayPublicKey,
		relayPubHex:   pubHex,
		relayEndpoint: linkEndpoint,
		relayAllowed:  allowedIP,
		wgDev:         wgDev,
		relayNet:      tnet,
		cancel:        cancel,
	}

	var mu sync.Mutex
	var lastRemoteAddr net.Addr

	// Shutdown listener close on cancel
	rb.wg.Add(1)
	go func() {
		defer rb.wg.Done()
		<-bridgeCtx.Done()
		_ = relayPacketConn.Close()
		_ = localSock.Close()
		wgDev.Close()
	}()

	// VPS wg-relay -> local userspace wg0
	rb.wg.Add(1)
	go func() {
		defer rb.wg.Done()
		buf := make([]byte, 64*1024)
		for {
			n, remoteAddr, readErr := relayPacketConn.ReadFrom(buf)
			if readErr != nil {
				return
			}
			mu.Lock()
			lastRemoteAddr = remoteAddr
			mu.Unlock()
			_, _ = localSock.Write(buf[:n])
		}
	}()

	// local userspace wg0 -> VPS wg-relay
	rb.wg.Add(1)
	go func() {
		defer rb.wg.Done()
		buf := make([]byte, 64*1024)
		for {
			n, readErr := localSock.Read(buf)
			if readErr != nil {
				return
			}
			mu.Lock()
			target := lastRemoteAddr
			mu.Unlock()
			if target != nil {
				_, _ = relayPacketConn.WriteTo(buf[:n], target)
			}
		}
	}()

	// Auto-reconnect watchdog: refresh VPS endpoint / handshake if stale
	rb.wg.Add(1)
	go func() {
		defer rb.wg.Done()
		ticker := time.NewTicker(30 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-bridgeCtx.Done():
				return
			case <-ticker.C:
				if err := rb.reconcileHandshake(); err != nil {
					log.Printf("userspace wg-relay reconnect warning: %v", err)
				}
			}
		}
	}()

	return rb, nil
}

func (r *RelayBridge) reconcileHandshake() error {
	raw, err := r.wgDev.IpcGet()
	if err != nil {
		return err
	}
	stats := parseUAPIPeerStats(raw)
	peer, ok := stats[r.relayPubB64]
	if ok && !peer.LastHandshake.IsZero() && time.Since(peer.LastHandshake) <= 150*time.Second {
		return nil
	}
	resolved, err := resolveHostPortIP(r.relayEndpoint)
	if err != nil {
		resolved = r.relayEndpoint
	}
	uapi := fmt.Sprintf(
		"public_key=%s\nendpoint=%s\nallowed_ip=%s\npersistent_keepalive_interval=25\n",
		r.relayPubHex, resolved, r.relayAllowed,
	)
	return r.wgDev.IpcSet(uapi)
}

func (r *RelayBridge) Close() {
	if r.cancel != nil {
		r.cancel()
	}
	r.wg.Wait()
}

func resolveHostPortIP(hostPort string) (string, error) {
	host, port, err := net.SplitHostPort(hostPort)
	if err != nil {
		return hostPort, err
	}
	if ip := net.ParseIP(host); ip != nil {
		return net.JoinHostPort(ip.String(), port), nil
	}
	ips, err := net.LookupIP(host)
	if err != nil || len(ips) == 0 {
		return hostPort, fmt.Errorf("lookup %s: %w", host, err)
	}
	for _, ip := range ips {
		if ip4 := ip.To4(); ip4 != nil {
			return net.JoinHostPort(ip4.String(), port), nil
		}
	}
	return net.JoinHostPort(ips[0].String(), port), nil
}
