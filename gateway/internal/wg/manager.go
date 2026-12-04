package wg

import (
	"bufio"
	"bytes"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"time"
)

type PeerStats struct {
	PublicKey     string
	Endpoint      string
	AllowedIPs    string
	LastHandshake time.Time
	RxBytes       int64
	TxBytes       int64
}

type Manager struct {
	mu          sync.Mutex
	iface       string
	port        int
	subnetCIDR  string
	mtu         int
	privKeyPath string
	wanIface    string
	usingUserspace bool
}

func NewManager(iface string, port int, subnetCIDR string, mtu int, privKeyPath string, wanIface string) *Manager {
	return &Manager{
		iface:       iface,
		port:        port,
		subnetCIDR:  subnetCIDR,
		mtu:         mtu,
		privKeyPath: privKeyPath,
		wanIface:    wanIface,
	}
}

func (m *Manager) SetupInterface() (string, error) {
	m.mu.Lock()
	defer m.mu.Unlock()

	if !interfaceExists(m.iface) {
		if err := runCmd("ip", "link", "add", "dev", m.iface, "type", "wireguard"); err != nil {
			// Fall back to wireguard-go userspace implementation
			wgGoPath, lookErr := exec.LookPath("wireguard-go")
			if lookErr != nil {
				return "", fmt.Errorf("create kernel wg interface (%v) and wireguard-go not found: %w", err, lookErr)
			}
			cmd := exec.Command(wgGoPath, m.iface)
			var stderr bytes.Buffer
			cmd.Stderr = &stderr
			if runErr := cmd.Run(); runErr != nil {
				return "", fmt.Errorf("wireguard-go fallback failed: %v (%s)", runErr, strings.TrimSpace(stderr.String()))
			}
			m.usingUserspace = true
		}
	}

	gatewayIPCIDR, err := GatewayInterfaceCIDR(m.subnetCIDR)
	if err != nil {
		return "", err
	}

	_ = runCmd("ip", "-4", "addr", "flush", "dev", m.iface)
	if err := runCmd("ip", "-4", "addr", "add", gatewayIPCIDR, "dev", m.iface); err != nil {
		return "", fmt.Errorf("assign address %s to %s: %w", gatewayIPCIDR, m.iface, err)
	}
	if err := runCmd("ip", "link", "set", "mtu", strconv.Itoa(m.mtu), "up", "dev", m.iface); err != nil {
		return "", fmt.Errorf("bring up %s: %w", m.iface, err)
	}

	// Pass private key via file path, never as a CLI value
	if err := runCmd("wg", "set", m.iface, "private-key", m.privKeyPath, "listen-port", strconv.Itoa(m.port)); err != nil {
		return "", fmt.Errorf("configure wg private-key/port: %w", err)
	}

	if err := m.enableForwardingAndNAT(); err != nil {
		return "", err
	}

	mode := "kernel"
	if m.usingUserspace {
		mode = "wireguard-go"
	}
	return mode, nil
}

func (m *Manager) AddOrUpdatePeer(publicKey string, allowedIP string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !strings.HasSuffix(allowedIP, "/32") {
		allowedIP = strings.TrimSuffix(allowedIP, "/24") + "/32"
	}
	return runCmd("wg", "set", m.iface, "peer", publicKey, "allowed-ips", allowedIP)
}

func (m *Manager) RemovePeer(publicKey string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !interfaceExists(m.iface) {
		return nil
	}
	return runCmd("wg", "set", m.iface, "peer", publicKey, "remove")
}

func (m *Manager) DumpPeers() (map[string]PeerStats, error) {
	return m.DumpInterfacePeers(m.iface)
}

func (m *Manager) DumpInterfacePeers(iface string) (map[string]PeerStats, error) {
	m.mu.Lock()
	defer m.mu.Unlock()

	out, err := exec.Command("wg", "show", iface, "dump").Output()
	if err != nil {
		return nil, err
	}

	stats := make(map[string]PeerStats)
	scanner := bufio.NewScanner(bytes.NewReader(out))
	first := true
	for scanner.Scan() {
		line := scanner.Text()
		if first {
			first = false // interface summary line
			continue
		}
		fields := strings.Split(line, "\t")
		if len(fields) < 7 {
			continue
		}
		pub := fields[0]
		endpoint := fields[2]
		allowed := fields[3]
		hsUnix, _ := strconv.ParseInt(fields[4], 10, 64)
		rx, _ := strconv.ParseInt(fields[5], 10, 64)
		tx, _ := strconv.ParseInt(fields[6], 10, 64)

		var hs time.Time
		if hsUnix > 0 {
			hs = time.Unix(hsUnix, 0).UTC()
		}
		stats[pub] = PeerStats{
			PublicKey:     pub,
			Endpoint:      endpoint,
			AllowedIPs:    allowed,
			LastHandshake: hs,
			RxBytes:       rx,
			TxBytes:       tx,
		}
	}
	return stats, nil
}

// SetupRelayLink creates or updates the outbound site-to-site WireGuard link (e.g. wg-relay)
// connecting the home gateway to the public VPS relay with PersistentKeepalive=25.
func (m *Manager) SetupRelayLink(
	relayIface string,
	linkIPCIDR string,
	mtu int,
	privKeyPath string,
	relayPubKey string,
	relayEndpoint string,
	relayPeerAllowedIP string,
) (string, error) {
	m.mu.Lock()
	defer m.mu.Unlock()

	if !strings.Contains(linkIPCIDR, "/") {
		linkIPCIDR += "/32"
	}
	if !strings.Contains(relayPeerAllowedIP, "/") {
		relayPeerAllowedIP += "/32"
	}

	usingUserspace := false
	if !interfaceExists(relayIface) {
		if err := runCmd("ip", "link", "add", "dev", relayIface, "type", "wireguard"); err != nil {
			wgGoPath, lookErr := exec.LookPath("wireguard-go")
			if lookErr != nil {
				return "", fmt.Errorf("create relay interface %s (%v) and wireguard-go not found: %w", relayIface, err, lookErr)
			}
			cmd := exec.Command(wgGoPath, relayIface)
			var stderr bytes.Buffer
			cmd.Stderr = &stderr
			if runErr := cmd.Run(); runErr != nil {
				return "", fmt.Errorf("wireguard-go %s fallback failed: %v (%s)", relayIface, runErr, strings.TrimSpace(stderr.String()))
			}
			usingUserspace = true
		}
	}

	_ = runCmd("ip", "-4", "addr", "flush", "dev", relayIface)
	if err := runCmd("ip", "-4", "addr", "add", linkIPCIDR, "dev", relayIface); err != nil {
		return "", fmt.Errorf("assign %s to %s: %w", linkIPCIDR, relayIface, err)
	}
	if err := runCmd("ip", "link", "set", "mtu", strconv.Itoa(mtu), "up", "dev", relayIface); err != nil {
		return "", fmt.Errorf("bring up %s: %w", relayIface, err)
	}

	// Ensure VPS link peer traffic (e.g. 10.77.0.1/32) routes back through wg-relay.
	_ = runCmd("ip", "-4", "route", "replace", relayPeerAllowedIP, "dev", relayIface)

	if err := runCmd("wg", "set", relayIface, "private-key", privKeyPath); err != nil {
		return "", fmt.Errorf("configure %s private-key: %w", relayIface, err)
	}
	if err := runCmd(
		"wg", "set", relayIface,
		"peer", relayPubKey,
		"endpoint", relayEndpoint,
		"allowed-ips", relayPeerAllowedIP,
		"persistent-keepalive", "25",
	); err != nil {
		return "", fmt.Errorf("configure %s relay peer: %w", relayIface, err)
	}

	if usingUserspace {
		return "wireguard-go", nil
	}
	return "kernel", nil
}

// ReconcileRelayLink ensures wg-relay stays up and refreshes peer endpoint resolution when handshake goes stale.
func (m *Manager) ReconcileRelayLink(
	relayIface string,
	linkIPCIDR string,
	mtu int,
	privKeyPath string,
	relayPubKey string,
	relayEndpoint string,
	relayPeerAllowedIP string,
	maxHandshakeAge time.Duration,
) error {
	if !interfaceExists(relayIface) {
		_, err := m.SetupRelayLink(relayIface, linkIPCIDR, mtu, privKeyPath, relayPubKey, relayEndpoint, relayPeerAllowedIP)
		return err
	}
	stats, err := m.DumpInterfacePeers(relayIface)
	if err != nil {
		_, setupErr := m.SetupRelayLink(relayIface, linkIPCIDR, mtu, privKeyPath, relayPubKey, relayEndpoint, relayPeerAllowedIP)
		return setupErr
	}
	peer, ok := stats[relayPubKey]
	if !ok || peer.LastHandshake.IsZero() || time.Since(peer.LastHandshake) > maxHandshakeAge {
		return runCmd(
			"wg", "set", relayIface,
			"peer", relayPubKey,
			"endpoint", relayEndpoint,
			"allowed-ips", relayPeerAllowedIP,
			"persistent-keepalive", "25",
		)
	}
	return nil
}

func (m *Manager) enableForwardingAndNAT() error {
	if err := EnableIPv4Forwarding(); err != nil {
		return err
	}
	wan, err := ResolveWANInterface(m.wanIface)
	if err != nil {
		return err
	}

	// Ensure MASQUERADE rule exists for traffic leaving WireGuard subnet via WAN/LAN interface
	if err := runCmd("iptables", "-t", "nat", "-C", "POSTROUTING", "-s", m.subnetCIDR, "-o", wan, "-j", "MASQUERADE"); err != nil {
		if addErr := runCmd("iptables", "-t", "nat", "-A", "POSTROUTING", "-s", m.subnetCIDR, "-o", wan, "-j", "MASQUERADE"); addErr != nil {
			return fmt.Errorf("add iptables MASQUERADE rule on %s: %w", wan, addErr)
		}
	}

	// Allow forwarding between wg0 and wan
	if err := runCmd("iptables", "-C", "FORWARD", "-i", m.iface, "-o", wan, "-j", "ACCEPT"); err != nil {
		if addErr := runCmd("iptables", "-A", "FORWARD", "-i", m.iface, "-o", wan, "-j", "ACCEPT"); addErr != nil {
			return fmt.Errorf("add forward wg->wan rule: %w", addErr)
		}
	}
	if err := runCmd("iptables", "-C", "FORWARD", "-i", wan, "-o", m.iface, "-m", "conntrack", "--ctstate", "RELATED,ESTABLISHED", "-j", "ACCEPT"); err != nil {
		if addErr := runCmd("iptables", "-A", "FORWARD", "-i", wan, "-o", m.iface, "-m", "conntrack", "--ctstate", "RELATED,ESTABLISHED", "-j", "ACCEPT"); addErr != nil {
			return fmt.Errorf("add forward wan->wg rule: %w", addErr)
		}
	}
	return nil
}

func EnableIPv4Forwarding() error {
	if err := os.WriteFile("/proc/sys/net/ipv4/ip_forward", []byte("1\n"), 0o644); err == nil {
		return nil
	}
	return runCmd("sysctl", "-w", "net.ipv4.ip_forward=1")
}

func IsIPv4ForwardingEnabled() bool {
	raw, err := os.ReadFile("/proc/sys/net/ipv4/ip_forward")
	if err != nil {
		return false
	}
	return strings.TrimSpace(string(raw)) == "1"
}

func HasMasqueradeRule(subnetCIDR string, wanIface string) bool {
	wan, err := ResolveWANInterface(wanIface)
	if err != nil {
		return false
	}
	return runCmd("iptables", "-t", "nat", "-C", "POSTROUTING", "-s", subnetCIDR, "-o", wan, "-j", "MASQUERADE") == nil
}

func ResolveWANInterface(configured string) (string, error) {
	if configured != "" && configured != "auto" {
		return configured, nil
	}
	out, err := exec.Command("ip", "route", "show", "default").Output()
	if err == nil {
		fields := strings.Fields(string(out))
		for i := 0; i < len(fields)-1; i++ {
			if fields[i] == "dev" && fields[i+1] != "" {
				return fields[i+1], nil
			}
		}
	}
	ifaces, err := net.Interfaces()
	if err != nil {
		return "", err
	}
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		if strings.HasPrefix(iface.Name, "wg") {
			continue
		}
		return iface.Name, nil
	}
	return "", errors.New("could not determine WAN interface; set wan_interface in config")
}

func GatewayInterfaceCIDR(subnetCIDR string) (string, error) {
	ip, ipNet, err := net.ParseCIDR(subnetCIDR)
	if err != nil {
		return "", err
	}
	ip4 := ip.To4()
	if ip4 == nil {
		return "", errors.New("only IPv4 subnets supported")
	}
	ones, _ := ipNet.Mask.Size()
	netIP := ipNet.IP.To4()
	gw := net.IPv4(netIP[0], netIP[1], netIP[2], netIP[3]+1)
	return fmt.Sprintf("%s/%d", gw.String(), ones), nil
}

func interfaceExists(name string) bool {
	_, err := net.InterfaceByName(name)
	return err == nil
}

func runCmd(name string, args ...string) error {
	cmd := exec.Command(name, args...)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		msg := strings.TrimSpace(stderr.String())
		if msg == "" {
			return err
		}
		return fmt.Errorf("%s %v: %s", name, args, msg)
	}
	return nil
}
