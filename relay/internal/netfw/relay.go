package netfw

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
	"time"

	"github.com/homelink/relay/internal/config"
)

type Status struct {
	InterfaceUp      bool
	InterfaceMode    string
	IPForwardEnabled bool
	NATRuleActive    bool
	FirewallActive   bool
	GatewayPeerKey   string
	GatewayAllowedIP string
	LastHandshake    time.Time
	RxBytes          int64
	TxBytes          int64
}

func SetupRelayLink(cfg config.Config, privKeyPath string, gatewayPubKey string) (string, error) {
	usingUserspace := false
	if !interfaceExists(cfg.LinkInterface) {
		if err := runCmd("ip", "link", "add", "dev", cfg.LinkInterface, "type", "wireguard"); err != nil {
			wgGo, lookErr := exec.LookPath("wireguard-go")
			if lookErr != nil {
				return "", fmt.Errorf("create wireguard link %s (%v) and wireguard-go missing: %w", cfg.LinkInterface, err, lookErr)
			}
			if runErr := runCmd(wgGo, cfg.LinkInterface); runErr != nil {
				return "", fmt.Errorf("wireguard-go %s failed: %w", cfg.LinkInterface, runErr)
			}
			usingUserspace = true
		}
	}

	_ = runCmd("ip", "-4", "addr", "flush", "dev", cfg.LinkInterface)
	if err := runCmd("ip", "-4", "addr", "add", cfg.LinkCIDR, "dev", cfg.LinkInterface); err != nil {
		return "", fmt.Errorf("assign %s to %s: %w", cfg.LinkCIDR, cfg.LinkInterface, err)
	}
	if err := runCmd("ip", "link", "set", "mtu", "1420", "up", "dev", cfg.LinkInterface); err != nil {
		return "", fmt.Errorf("bring up %s: %w", cfg.LinkInterface, err)
	}

	// Pass private key path via wg CLI; private key is never logged or exposed on CLI args.
	if err := runCmd("wg", "set", cfg.LinkInterface, "private-key", privKeyPath, "listen-port", strconv.Itoa(cfg.LinkPort)); err != nil {
		return "", fmt.Errorf("configure wg private-key/listen-port: %w", err)
	}

	if strings.TrimSpace(gatewayPubKey) != "" {
		if err := SetSingleGatewayPeer(cfg, gatewayPubKey); err != nil {
			return "", err
		}
	}

	if err := EnableIPv4Forwarding(); err != nil {
		return "", err
	}
	if err := ApplyNATAndFirewall(cfg); err != nil {
		return "", err
	}

	if usingUserspace {
		return "wireguard-go", nil
	}
	return "kernel", nil
}

func SetSingleGatewayPeer(cfg config.Config, gatewayPubKey string) error {
	if !interfaceExists(cfg.LinkInterface) {
		return fmt.Errorf("interface %s is not up; start homelink-relay serve first (key saved for startup)", cfg.LinkInterface)
	}

	// Remove any existing peers so wg-link strictly permits the single home gateway 10.77.0.2/32.
	existingPeers, err := listPeerPublicKeys(cfg.LinkInterface)
	if err == nil {
		for _, oldPub := range existingPeers {
			if oldPub != gatewayPubKey {
				_ = runCmd("wg", "set", cfg.LinkInterface, "peer", oldPub, "remove")
			}
		}
	}

	return runCmd("wg", "set", cfg.LinkInterface, "peer", gatewayPubKey, "allowed-ips", cfg.GatewayLinkIP)
}

func ApplyNATAndFirewall(cfg config.Config) error {
	wan, err := ResolveWANInterface(cfg.WANInterface)
	if err != nil {
		return err
	}

	if _, err := exec.LookPath("iptables"); err == nil {
		return applyIptablesRules(cfg, wan)
	}
	if _, err := exec.LookPath("nft"); err == nil {
		return applyNftablesRules(cfg, wan)
	}
	return errors.New("neither iptables nor nft is installed")
}

func BuildIptablesCommands(cfg config.Config, wan string) [][]string {
	dest := fmt.Sprintf("%s:%d", cfg.GatewayHostIP(), cfg.PublicWGPort)
	wgPortStr := strconv.Itoa(cfg.PublicWGPort)
	linkPortStr := strconv.Itoa(cfg.LinkPort)

	cmds := [][]string{
		// DNAT public UDP 51820 -> 10.77.0.2:51820
		{"iptables", "-t", "nat", "-A", "PREROUTING", "-i", wan, "-p", "udp", "--dport", wgPortStr, "-j", "DNAT", "--to-destination", dest},
		// MASQUERADE on wg-link so replies from home gateway target 10.77.0.1 and return through VPS DNAT
		{"iptables", "-t", "nat", "-A", "POSTROUTING", "-o", cfg.LinkInterface, "-d", cfg.GatewayLinkIP, "-p", "udp", "--dport", wgPortStr, "-j", "MASQUERADE"},
		// Permit forwarding between WAN and wg-link for UDP 51820
		{"iptables", "-A", "FORWARD", "-i", wan, "-o", cfg.LinkInterface, "-d", cfg.GatewayLinkIP, "-p", "udp", "--dport", wgPortStr, "-j", "ACCEPT"},
		{"iptables", "-A", "FORWARD", "-i", cfg.LinkInterface, "-o", wan, "-s", cfg.GatewayLinkIP, "-m", "conntrack", "--ctstate", "RELATED,ESTABLISHED", "-j", "ACCEPT"},
	}

	// Host firewall chain allowing ONLY public UDP 51820 and link port (plus established/loopback, and optional SSH)
	cmds = append(cmds,
		[]string{"iptables", "-A", "HOMELINK-RELAY-IN", "-i", "lo", "-j", "ACCEPT"},
		[]string{"iptables", "-A", "HOMELINK-RELAY-IN", "-m", "conntrack", "--ctstate", "RELATED,ESTABLISHED", "-j", "ACCEPT"},
		[]string{"iptables", "-A", "HOMELINK-RELAY-IN", "-i", cfg.LinkInterface, "-j", "ACCEPT"},
		[]string{"iptables", "-A", "HOMELINK-RELAY-IN", "-i", wan, "-p", "udp", "--dport", wgPortStr, "-j", "ACCEPT"},
		[]string{"iptables", "-A", "HOMELINK-RELAY-IN", "-i", wan, "-p", "udp", "--dport", linkPortStr, "-j", "ACCEPT"},
	)
	if cfg.AllowSSH {
		cmds = append(cmds, []string{"iptables", "-A", "HOMELINK-RELAY-IN", "-i", wan, "-p", "tcp", "--dport", "22", "-j", "ACCEPT"})
	}
	cmds = append(cmds, []string{"iptables", "-A", "HOMELINK-RELAY-IN", "-i", wan, "-j", "DROP"})
	return cmds
}

func applyIptablesRules(cfg config.Config, wan string) error {
	dest := fmt.Sprintf("%s:%d", cfg.GatewayHostIP(), cfg.PublicWGPort)
	wgPortStr := strconv.Itoa(cfg.PublicWGPort)
	linkPortStr := strconv.Itoa(cfg.LinkPort)

	ensureRule := func(table string, checkAndAdd ...string) error {
		checkArgs := make([]string, 0, len(checkAndAdd)+3)
		addArgs := make([]string, 0, len(checkAndAdd)+3)
		if table != "" {
			checkArgs = append(checkArgs, "-t", table)
			addArgs = append(addArgs, "-t", table)
		}
		checkArgs = append(checkArgs, "-C")
		checkArgs = append(checkArgs, checkAndAdd...)
		addArgs = append(addArgs, "-A")
		addArgs = append(addArgs, checkAndAdd...)
		if runCmd("iptables", checkArgs...) != nil {
			return runCmd("iptables", addArgs...)
		}
		return nil
	}

	if err := ensureRule("nat", "PREROUTING", "-i", wan, "-p", "udp", "--dport", wgPortStr, "-j", "DNAT", "--to-destination", dest); err != nil {
		return fmt.Errorf("add DNAT PREROUTING rule: %w", err)
	}
	if err := ensureRule("nat", "POSTROUTING", "-o", cfg.LinkInterface, "-d", cfg.GatewayLinkIP, "-p", "udp", "--dport", wgPortStr, "-j", "MASQUERADE"); err != nil {
		return fmt.Errorf("add MASQUERADE on %s: %w", cfg.LinkInterface, err)
	}
	if err := ensureRule("", "FORWARD", "-i", wan, "-o", cfg.LinkInterface, "-d", cfg.GatewayLinkIP, "-p", "udp", "--dport", wgPortStr, "-j", "ACCEPT"); err != nil {
		return fmt.Errorf("add FORWARD wan->wg-link rule: %w", err)
	}
	if err := ensureRule("", "FORWARD", "-i", cfg.LinkInterface, "-o", wan, "-s", cfg.GatewayLinkIP, "-m", "conntrack", "--ctstate", "RELATED,ESTABLISHED", "-j", "ACCEPT"); err != nil {
		return fmt.Errorf("add FORWARD wg-link->wan rule: %w", err)
	}

	// Rebuild dedicated public ingress chain cleanly
	_ = runCmd("iptables", "-N", "HOMELINK-RELAY-IN")
	_ = runCmd("iptables", "-F", "HOMELINK-RELAY-IN")
	for _, cmd := range BuildIptablesCommands(cfg, wan) {
		if len(cmd) >= 4 && cmd[2] == "HOMELINK-RELAY-IN" {
			if err := runCmd(cmd[0], cmd[1:]...); err != nil {
				return fmt.Errorf("configure firewall chain: %w", err)
			}
		}
	}
	if runCmd("iptables", "-C", "INPUT", "-j", "HOMELINK-RELAY-IN") != nil {
		if err := runCmd("iptables", "-I", "INPUT", "1", "-j", "HOMELINK-RELAY-IN"); err != nil {
			return fmt.Errorf("attach HOMELINK-RELAY-IN to INPUT: %w", err)
		}
	}
	_ = linkPortStr
	return nil
}

func BuildNftablesScript(cfg config.Config, wan string) string {
	sshRule := ""
	if cfg.AllowSSH {
		sshRule = "\n        iifname \"" + wan + "\" tcp dport 22 accept"
	}
	return fmt.Sprintf(`table ip homelink_relay_nat
delete table ip homelink_relay_nat
table ip homelink_relay_nat {
    chain prerouting {
        type nat hook prerouting priority dstnat; policy accept;
        iifname "%s" udp dport %d dnat to %s:%d
    }
    chain postrouting {
        type nat hook postrouting priority srcnat; policy accept;
        oifname "%s" ip daddr %s udp dport %d masquerade
    }
}
table inet homelink_relay_filter
delete table inet homelink_relay_filter
table inet homelink_relay_filter {
    chain input {
        type filter hook input priority filter; policy accept;
        iifname "lo" accept
        ct state established,related accept
        iifname "%s" accept
        iifname "%s" udp dport { %d, %d } accept%s
        iifname "%s" drop
    }
    chain forward {
        type filter hook forward priority filter; policy accept;
        iifname "%s" oifname "%s" ip daddr %s udp dport %d accept
        iifname "%s" oifname "%s" ct state established,related accept
    }
}
`, wan, cfg.PublicWGPort, cfg.GatewayHostIP(), cfg.PublicWGPort,
		cfg.LinkInterface, cfg.GatewayHostIP(), cfg.PublicWGPort,
		cfg.LinkInterface, wan, cfg.PublicWGPort, cfg.LinkPort, sshRule, wan,
		wan, cfg.LinkInterface, cfg.GatewayHostIP(), cfg.PublicWGPort,
		cfg.LinkInterface, wan)
}

func applyNftablesRules(cfg config.Config, wan string) error {
	script := BuildNftablesScript(cfg, wan)
	cmd := exec.Command("nft", "-f", "-")
	cmd.Stdin = strings.NewReader(script)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("apply nftables rules: %v (%s)", err, strings.TrimSpace(stderr.String()))
	}
	return nil
}

func InspectStatus(cfg config.Config) Status {
	st := Status{
		IPForwardEnabled: IsIPv4ForwardingEnabled(),
	}
	if iface, err := net.InterfaceByName(cfg.LinkInterface); err == nil && iface.Flags&net.FlagUp != 0 {
		st.InterfaceUp = true
		st.InterfaceMode = "kernel"
		if _, err := os.Stat(fmt.Sprintf("/var/run/wireguard/%s.sock", cfg.LinkInterface)); err == nil {
			st.InterfaceMode = "wireguard-go"
		}
	}

	if wan, err := ResolveWANInterface(cfg.WANInterface); err == nil {
		dest := fmt.Sprintf("%s:%d", cfg.GatewayHostIP(), cfg.PublicWGPort)
		wgPortStr := strconv.Itoa(cfg.PublicWGPort)
		dnatOK := runCmd("iptables", "-t", "nat", "-C", "PREROUTING", "-i", wan, "-p", "udp", "--dport", wgPortStr, "-j", "DNAT", "--to-destination", dest) == nil
		masqOK := runCmd("iptables", "-t", "nat", "-C", "POSTROUTING", "-o", cfg.LinkInterface, "-d", cfg.GatewayLinkIP, "-p", "udp", "--dport", wgPortStr, "-j", "MASQUERADE") == nil
		if dnatOK && masqOK {
			st.NATRuleActive = true
		} else if out, nftErr := exec.Command("nft", "list", "table", "ip", "homelink_relay_nat").Output(); nftErr == nil && len(out) > 0 {
			st.NATRuleActive = true
		}

		fwOK := runCmd("iptables", "-C", "INPUT", "-j", "HOMELINK-RELAY-IN") == nil
		if fwOK {
			st.FirewallActive = true
		} else if out, nftErr := exec.Command("nft", "list", "table", "inet", "homelink_relay_filter").Output(); nftErr == nil && len(out) > 0 {
			st.FirewallActive = true
		}
	}

	if out, err := exec.Command("wg", "show", cfg.LinkInterface, "dump").Output(); err == nil {
		scanner := bufio.NewScanner(bytes.NewReader(out))
		first := true
		for scanner.Scan() {
			line := scanner.Text()
			if first {
				first = false
				continue
			}
			fields := strings.Split(line, "\t")
			if len(fields) < 7 {
				continue
			}
			st.GatewayPeerKey = fields[0]
			st.GatewayAllowedIP = fields[3]
			hsUnix, _ := strconv.ParseInt(fields[4], 10, 64)
			if hsUnix > 0 {
				st.LastHandshake = time.Unix(hsUnix, 0).UTC()
			}
			st.RxBytes, _ = strconv.ParseInt(fields[5], 10, 64)
			st.TxBytes, _ = strconv.ParseInt(fields[6], 10, 64)
			break
		}
	}

	return st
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

func listPeerPublicKeys(iface string) ([]string, error) {
	out, err := exec.Command("wg", "show", iface, "peers").Output()
	if err != nil {
		return nil, err
	}
	var keys []string
	for _, line := range strings.Split(strings.TrimSpace(string(out)), "\n") {
		k := strings.TrimSpace(line)
		if k != "" {
			keys = append(keys, k)
		}
	}
	return keys, nil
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
