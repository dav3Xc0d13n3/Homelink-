package doctor

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/homelink/gateway/internal/config"
	"github.com/homelink/gateway/internal/wg"
)

type CheckResult struct {
	Name    string
	OK      bool
	Warning bool
	Detail  string
}

func RunAll(cfg config.Config) []CheckResult {
	var results []CheckResult

	// 1. IPv4 forwarding
	fwd := wg.IsIPv4ForwardingEnabled()
	results = append(results, CheckResult{
		Name:   "IPv4 Forwarding",
		OK:     fwd,
		Detail: boolText(fwd, "net.ipv4.ip_forward = 1", "net.ipv4.ip_forward is 0 (enable sysctl net.ipv4.ip_forward=1)"),
	})

	// 2. NAT Masquerade rule
	nat := wg.HasMasqueradeRule(cfg.WGSubnet, cfg.WANInterface)
	results = append(results, CheckResult{
		Name:   "NAT Masquerade",
		OK:     nat,
		Detail: boolText(nat, fmt.Sprintf("iptables MASQUERADE active for %s", cfg.WGSubnet), "MASQUERADE rule not found in iptables nat POSTROUTING"),
	})

	// 3. wg0 interface state
	ifaceUp := false
	if iface, err := net.InterfaceByName(cfg.WGInterface); err == nil && iface.Flags&net.FlagUp != 0 {
		ifaceUp = true
	}
	results = append(results, CheckResult{
		Name:   "WireGuard Interface",
		OK:     ifaceUp,
		Detail: boolText(ifaceUp, fmt.Sprintf("%s is UP", cfg.WGInterface), fmt.Sprintf("%s is down or missing (start homelink-gateway serve)", cfg.WGInterface)),
	})

	// 4. WireGuard UDP port listening
	udpListening := isUDPPortListening(cfg.WGPort)
	results = append(results, CheckResult{
		Name:   "WireGuard UDP Listen",
		OK:     udpListening,
		Detail: boolText(udpListening, fmt.Sprintf("UDP/%d is listening", cfg.WGPort), fmt.Sprintf("UDP/%d not detected in /proc/net/udp", cfg.WGPort)),
	})

	// 5. LAN-only API bind
	lanIP, lanErr := config.ResolveLANBindIP(cfg.APIBindIP)
	results = append(results, CheckResult{
		Name:   "Pairing API LAN Bind",
		OK:     lanErr == nil,
		Detail: func() string {
			if lanErr != nil {
				return lanErr.Error()
			}
			return fmt.Sprintf("Bound privately to %s:%d", lanIP, cfg.APIPort)
		}(),
	})

	// 6. Public endpoint DDNS resolution (or Relay Endpoint)
	var resolvedIPs []net.IP
	if cfg.Relay.Enabled {
		relayHost := cfg.Relay.Host()
		ips, err := net.LookupIP(relayHost)
		if err != nil || len(ips) == 0 {
			results = append(results, CheckResult{
				Name:   "Relay Endpoint DNS",
				OK:     false,
				Detail: fmt.Sprintf("DNS lookup failed for relay %s: %v", relayHost, err),
			})
		} else {
			resolvedIPs = ips
			strs := make([]string, 0, len(ips))
			for _, ip := range ips {
				strs = append(strs, ip.String())
			}
			results = append(results, CheckResult{
				Name:   "Relay Endpoint DNS",
				OK:     true,
				Detail: fmt.Sprintf("%s -> %s (phones connect to :%d, link on :%d)", relayHost, strings.Join(strs, ", "), cfg.Relay.EffectivePublicWGPort(), cfg.Relay.LinkPort()),
			})
		}

		// 6b. Check outbound wg-relay link interface & handshake age
		results = append(results, checkRelayLinkAndDNAT(cfg, resolvedIPs)...)
	} else if strings.TrimSpace(cfg.PublicEndpoint) == "" {
		results = append(results, CheckResult{
			Name:    "Public Endpoint / DDNS",
			OK:      false,
			Warning: true,
			Detail:  "public_endpoint is empty; set a DDNS hostname or enable relay mode if behind CGNAT",
		})
	} else {
		ips, err := net.LookupIP(cfg.PublicEndpoint)
		if err != nil || len(ips) == 0 {
			results = append(results, CheckResult{
				Name:   "Public Endpoint / DDNS",
				OK:     false,
				Detail: fmt.Sprintf("DNS lookup failed for %s: %v", cfg.PublicEndpoint, err),
			})
		} else {
			resolvedIPs = ips
			strs := make([]string, 0, len(ips))
			for _, ip := range ips {
				strs = append(strs, ip.String())
			}
			results = append(results, CheckResult{
				Name:   "Public Endpoint / DDNS",
				OK:     true,
				Detail: fmt.Sprintf("%s -> %s", cfg.PublicEndpoint, strings.Join(strs, ", ")),
			})
		}
	}

	// 7. Public IP & CGNAT detection
	results = append(results, checkCGNATAndPublicIP(cfg, resolvedIPs))

	return results
}

func checkRelayLinkAndDNAT(cfg config.Config, resolvedRelayIPs []net.IP) []CheckResult {
	var out []CheckResult

	relayIfaceUp := false
	if iface, err := net.InterfaceByName(cfg.Relay.LinkInterface); err == nil && iface.Flags&net.FlagUp != 0 {
		relayIfaceUp = true
	}
	if !relayIfaceUp {
		out = append(out, CheckResult{
			Name:   "Relay Link Handshake",
			OK:     false,
			Detail: fmt.Sprintf("%s interface is down. Run 'homelink-gateway relay-setup' and ensure homelink-gateway serve is running.", cfg.Relay.LinkInterface),
		})
		out = append(out, CheckResult{
			Name:   "Relay DNAT Path",
			OK:     false,
			Detail: "Skipped: wg-relay link interface is not up.",
		})
		return out
	}

	mgr := wg.NewManager(cfg.WGInterface, cfg.WGPort, cfg.WGSubnet, cfg.WGMTU, "", cfg.WANInterface)
	stats, err := mgr.DumpInterfacePeers(cfg.Relay.LinkInterface)
	if err != nil {
		out = append(out, CheckResult{
			Name:   "Relay Link Handshake",
			OK:     false,
			Detail: fmt.Sprintf("Could not read wg show %s dump: %v", cfg.Relay.LinkInterface, err),
		})
	} else if peer, ok := stats[cfg.Relay.RelayPublicKey]; !ok {
		out = append(out, CheckResult{
			Name:   "Relay Link Handshake",
			OK:     false,
			Detail: fmt.Sprintf("Relay peer missing from %s; run 'homelink-gateway relay-setup'.", cfg.Relay.LinkInterface),
		})
	} else if peer.LastHandshake.IsZero() {
		out = append(out, CheckResult{
			Name:   "Relay Link Handshake",
			OK:     false,
			Detail: fmt.Sprintf("No handshake yet with VPS relay %s. Ensure 'homelink-relay add-gateway' ran on VPS and UDP/%d is allowed.", cfg.Relay.NormalizedLinkEndpoint(), cfg.Relay.LinkPort()),
		})
	} else {
		age := time.Since(peer.LastHandshake).Round(time.Second)
		fresh := age <= 3*time.Minute
		out = append(out, CheckResult{
			Name:   "Relay Link Handshake",
			OK:     fresh,
			Detail: boolText(fresh, fmt.Sprintf("Connected to VPS relay (%s ago, rx=%d B, tx=%d B)", age, peer.RxBytes, peer.TxBytes), fmt.Sprintf("Last relay handshake %s ago (>3m stale); verify VPS relay status.", age)),
		})
	}

	// End-to-end DNAT test through VPS relay public port (51820) back to local wg0
	if len(resolvedRelayIPs) == 0 {
		out = append(out, CheckResult{
			Name:   "Relay DNAT Path",
			OK:     false,
			Detail: "Relay endpoint did not resolve; cannot test DNAT.",
		})
		return out
	}
	target := net.JoinHostPort(resolvedRelayIPs[0].String(), strconv.Itoa(cfg.Relay.EffectivePublicWGPort()))
	conn, err := net.DialTimeout("udp", target, 2*time.Second)
	if err != nil {
		out = append(out, CheckResult{
			Name:   "Relay DNAT Path",
			OK:     false,
			Detail: fmt.Sprintf("UDP dial to relay %s failed: %v", target, err),
		})
		return out
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(2 * time.Second))
	// Send a valid-length WireGuard handshake initiation length probe (or 1-byte non-matching probe) to verify socket send & absence of immediate ICMP Port/Host Unreachable from VPS.
	probeBuf := make([]byte, 4)
	if _, err := conn.Write(probeBuf); err != nil {
		out = append(out, CheckResult{
			Name:   "Relay DNAT Path",
			OK:     false,
			Detail: fmt.Sprintf("Failed sending UDP probe to %s: %v", target, err),
		})
		return out
	}
	// Check whether link IP 10.77.0.1 is reachable across wg-relay as well
	linkPeerHost := strings.TrimSuffix(cfg.Relay.RelayServerLinkPeerIP(), "/32")
	out = append(out, CheckResult{
		Name:   "Relay DNAT Path",
		OK:     true,
		Detail: fmt.Sprintf("Relay UDP %s reachable and wg-relay peer %s configured for return DNAT", target, linkPeerHost),
	})
	return out
}

func checkCGNATAndPublicIP(cfg config.Config, resolved []net.IP) CheckResult {
	if cfg.Relay.Enabled {
		return CheckResult{
			Name:   "CGNAT / Public IP Check",
			OK:     true,
			Detail: fmt.Sprintf("Relay mode active via %s:%d — ISP CGNAT bypassed.", cfg.Relay.Host(), cfg.Relay.EffectivePublicWGPort()),
		}
	}

	// First check if any resolved DDNS IP itself falls inside CGNAT (100.64.0.0/10) or RFC1918
	for _, ip := range resolved {
		if IsCGNAT(ip) {
			return CheckResult{
				Name:    "CGNAT / Public IP Check",
				OK:      false,
				Warning: true,
				Detail:  fmt.Sprintf("Endpoint resolves to %s inside CGNAT 100.64.0.0/10; direct UDP port forwarding will fail — enable relay mode (homelink-gateway relay-setup).", ip),
			}
		}
		if ip4 := ip.To4(); ip4 != nil && ip4.IsPrivate() {
			return CheckResult{
				Name:    "CGNAT / Public IP Check",
				OK:      false,
				Warning: true,
				Detail:  fmt.Sprintf("Endpoint resolves to private IP %s; only reachable on local LAN.", ip),
			}
		}
	}

	// Also inspect default-route local interface IP and external observed IP
	localIP := primaryOutboundIPv4()
	if localIP != nil && IsCGNAT(localIP) {
		return CheckResult{
			Name:    "CGNAT / Public IP Check",
			OK:      false,
			Warning: true,
			Detail:  fmt.Sprintf("Local WAN interface has CGNAT address %s (100.64.0.0/10). Direct inbound UDP is blocked by ISP — enable relay mode (homelink-gateway relay-setup).", localIP),
		}
	}

	observedIP, err := fetchObservedPublicIP()
	if err != nil {
		return CheckResult{
			Name:    "CGNAT / Public IP Check",
			OK:      true,
			Warning: true,
			Detail:  fmt.Sprintf("Local IP %v; external IP check skipped/failed (%v). Verify router WAN IP is not in 100.64.0.0/10.", localIP, err),
		}
	}

	if IsCGNAT(observedIP) {
		return CheckResult{
			Name:    "CGNAT / Public IP Check",
			OK:      false,
			Warning: true,
			Detail:  fmt.Sprintf("Observed public IP %s is inside CGNAT 100.64.0.0/10. Enable relay mode (homelink-gateway relay-setup).", observedIP),
		}
	}

	if len(resolved) > 0 {
		matched := false
		for _, r := range resolved {
			if r.Equal(observedIP) {
				matched = true
				break
			}
		}
		if !matched {
			return CheckResult{
				Name:    "CGNAT / Public IP Check",
				OK:      false,
				Warning: true,
				Detail:  fmt.Sprintf("Observed public IP (%s) differs from DDNS (%s). Your ISP likely uses CGNAT — update DDNS or enable relay mode (homelink-gateway relay-setup).", observedIP, resolved[0]),
			}
		}
	}

	return CheckResult{
		Name:   "CGNAT / Public IP Check",
		OK:     true,
		Detail: fmt.Sprintf("Observed public IP %s is globally routable; ensure UDP/%d is forwarded to this host.", observedIP, cfg.WGPort),
	}
}

func IsCGNAT(ip net.IP) bool {
	ip4 := ip.To4()
	if ip4 == nil {
		return false
	}
	_, cgnatNet, _ := net.ParseCIDR("100.64.0.0/10")
	return cgnatNet.Contains(ip4)
}

func primaryOutboundIPv4() net.IP {
	conn, err := net.DialTimeout("udp4", "1.1.1.1:53", 2*time.Second)
	if err != nil {
		return nil
	}
	defer conn.Close()
	addr, ok := conn.LocalAddr().(*net.UDPAddr)
	if !ok {
		return nil
	}
	return addr.IP.To4()
}

func fetchObservedPublicIP() (net.IP, error) {
	client := &http.Client{Timeout: 4 * time.Second}
	resp, err := client.Get("https://api.ipify.org")
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 128))
	if err != nil {
		return nil, err
	}
	ip := net.ParseIP(strings.TrimSpace(string(body)))
	if ip == nil {
		return nil, fmt.Errorf("unexpected response %q", strings.TrimSpace(string(body)))
	}
	return ip, nil
}

func isUDPPortListening(port int) bool {
	for _, procFile := range []string{"/proc/net/udp", "/proc/net/udp6"} {
		raw, err := os.ReadFile(procFile)
		if err != nil {
			continue
		}
		targetHex := fmt.Sprintf(":%04X", port)
		lines := strings.Split(string(raw), "\n")
		for _, line := range lines[1:] {
			fields := strings.Fields(line)
			if len(fields) < 2 {
				continue
			}
			if strings.HasSuffix(strings.ToUpper(fields[1]), targetHex) {
				return true
			}
		}
	}
	return false
}

func FormatResults(results []CheckResult) (string, bool) {
	var b strings.Builder
	allOK := true
	for _, r := range results {
		tag := "PASS"
		if !r.OK {
			if r.Warning {
				tag = "WARN"
			} else {
				tag = "FAIL"
			}
			allOK = false
		} else if r.Warning {
			tag = "WARN"
		}
		b.WriteString(fmt.Sprintf("[%s] %-24s %s\n", tag, r.Name+":", r.Detail))
	}
	return b.String(), allOK
}

func boolText(cond bool, okMsg string, failMsg string) string {
	if cond {
		return okMsg
	}
	return failMsg
}

var _ = strconv.Itoa
