package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

type RelayConfig struct {
	Enabled        bool   `json:"enabled"`
	RelayPublicKey string `json:"relay_public_key"`
	RelayEndpoint  string `json:"relay_endpoint"`
	LinkIP         string `json:"link_ip"`
	LinkInterface  string `json:"link_interface"`
	PublicWGPort   int    `json:"public_wg_port"`
}

type Config struct {
	GatewayName       string      `json:"gateway_name"`
	DataDir           string      `json:"data_dir"`
	APIBindIP         string      `json:"api_bind_ip"`
	APIPort           int         `json:"api_port"`
	WGInterface       string      `json:"wg_interface"`
	WGPort            int         `json:"wg_port"`
	WGSubnet          string      `json:"wg_subnet"`
	WGMTU             int         `json:"wg_mtu"`
	PublicEndpoint    string      `json:"public_endpoint"`
	WANInterface      string      `json:"wan_interface"`
	DNSServers        []string    `json:"dns_servers"`
	SessionDays       int         `json:"session_days"`
	PairingTTLSeconds int         `json:"pairing_ttl_seconds"`
	Relay             RelayConfig `json:"relay"`
}

func Default() Config {
	return Config{
		GatewayName:       "HomeLink-GW",
		DataDir:           "/var/lib/homelink",
		APIBindIP:         "auto-lan",
		APIPort:           8443,
		WGInterface:       "wg0",
		WGPort:            51820,
		WGSubnet:          "10.66.0.0/24",
		WGMTU:             1420,
		PublicEndpoint:    "",
		WANInterface:      "auto",
		DNSServers:        []string{"1.1.1.1", "9.9.9.9"},
		SessionDays:       30,
		PairingTTLSeconds: 300,
		Relay: RelayConfig{
			Enabled:       false,
			LinkIP:        "10.77.0.2/32",
			LinkInterface: "wg-relay",
			PublicWGPort:  51820,
		},
	}
}

func Load(path string) (Config, error) {
	cfg := Default()
	if path != "" {
		raw, err := os.ReadFile(path)
		if err != nil {
			if !errors.Is(err, os.ErrNotExist) {
				return cfg, fmt.Errorf("read config %s: %w", path, err)
			}
		} else {
			if err := json.Unmarshal(raw, &cfg); err != nil {
				return cfg, fmt.Errorf("parse config %s: %w", path, err)
			}
		}
	}

	applyEnvOverrides(&cfg)

	if err := cfg.Validate(); err != nil {
		return cfg, err
	}
	return cfg, nil
}

func applyEnvOverrides(cfg *Config) {
	if v := os.Getenv("HOMELINK_GATEWAY_NAME"); v != "" {
		cfg.GatewayName = v
	}
	if v := os.Getenv("HOMELINK_DATA_DIR"); v != "" {
		cfg.DataDir = v
	}
	if v := os.Getenv("HOMELINK_API_BIND_IP"); v != "" {
		cfg.APIBindIP = v
	}
	if v := os.Getenv("HOMELINK_PUBLIC_ENDPOINT"); v != "" {
		cfg.PublicEndpoint = v
	}
	if v := os.Getenv("HOMELINK_WAN_INTERFACE"); v != "" {
		cfg.WANInterface = v
	}
	if v := os.Getenv("HOMELINK_WG_INTERFACE"); v != "" {
		cfg.WGInterface = v
	}
	if v := os.Getenv("HOMELINK_WG_SUBNET"); v != "" {
		cfg.WGSubnet = v
	}
	if v := os.Getenv("HOMELINK_RELAY_ENABLED"); v != "" {
		cfg.Relay.Enabled = v == "1" || strings.EqualFold(v, "true")
	}
	if v := os.Getenv("HOMELINK_RELAY_PUBLIC_KEY"); v != "" {
		cfg.Relay.RelayPublicKey = v
	}
	if v := os.Getenv("HOMELINK_RELAY_ENDPOINT"); v != "" {
		cfg.Relay.RelayEndpoint = v
	}
	if v := os.Getenv("HOMELINK_RELAY_LINK_IP"); v != "" {
		cfg.Relay.LinkIP = v
	}
	if v := os.Getenv("HOMELINK_RELAY_LINK_INTERFACE"); v != "" {
		cfg.Relay.LinkInterface = v
	}
	if v := os.Getenv("HOMELINK_RELAY_PUBLIC_WG_PORT"); v != "" {
		if p, err := strconv.Atoi(v); err == nil {
			cfg.Relay.PublicWGPort = p
		}
	}
}

func (c *Config) Validate() error {
	if c.DataDir == "" {
		return errors.New("data_dir must not be empty")
	}
	c.DataDir = filepath.Clean(c.DataDir)
	if c.APIPort < 1 || c.APIPort > 65535 {
		return fmt.Errorf("invalid api_port: %d", c.APIPort)
	}
	if c.WGPort < 1 || c.WGPort > 65535 {
		return fmt.Errorf("invalid wg_port: %d", c.WGPort)
	}
	if c.WGInterface == "" || len(c.WGInterface) > 15 {
		return fmt.Errorf("invalid wg_interface: %q", c.WGInterface)
	}
	if _, _, err := net.ParseCIDR(c.WGSubnet); err != nil {
		return fmt.Errorf("invalid wg_subnet %q: %w", c.WGSubnet, err)
	}
	if c.WGMTU < 1280 || c.WGMTU > 1500 {
		return fmt.Errorf("invalid wg_mtu %d (expected 1280..1500)", c.WGMTU)
	}
	if c.SessionDays < 1 || c.SessionDays > 3650 {
		return fmt.Errorf("invalid session_days: %d", c.SessionDays)
	}
	if c.PairingTTLSeconds < 30 || c.PairingTTLSeconds > 900 {
		return fmt.Errorf("invalid pairing_ttl_seconds: %d", c.PairingTTLSeconds)
	}

	if strings.TrimSpace(c.Relay.LinkInterface) == "" {
		c.Relay.LinkInterface = "wg-relay"
	}
	if len(c.Relay.LinkInterface) > 15 {
		return fmt.Errorf("invalid relay.link_interface: %q", c.Relay.LinkInterface)
	}
	if strings.TrimSpace(c.Relay.LinkIP) == "" {
		c.Relay.LinkIP = "10.77.0.2/32"
	}
	if !strings.Contains(c.Relay.LinkIP, "/") {
		c.Relay.LinkIP += "/32"
	}
	linkIP, linkNet, err := net.ParseCIDR(c.Relay.LinkIP)
	if err != nil || linkIP.To4() == nil {
		return fmt.Errorf("invalid relay.link_ip %q", c.Relay.LinkIP)
	}
	ones, _ := linkNet.Mask.Size()
	if ones != 32 {
		c.Relay.LinkIP = fmt.Sprintf("%s/32", linkIP.To4().String())
	}
	if c.Relay.PublicWGPort == 0 {
		c.Relay.PublicWGPort = 51820
	}
	if c.Relay.PublicWGPort < 1 || c.Relay.PublicWGPort > 65535 {
		return fmt.Errorf("invalid relay.public_wg_port: %d", c.Relay.PublicWGPort)
	}
	if c.Relay.Enabled {
		if strings.TrimSpace(c.Relay.RelayPublicKey) == "" {
			return errors.New("relay.relay_public_key is required when relay.enabled is true")
		}
		if strings.TrimSpace(c.Relay.RelayEndpoint) == "" {
			return errors.New("relay.relay_endpoint is required when relay.enabled is true")
		}
		host := c.Relay.Host()
		if host == "" {
			return fmt.Errorf("invalid relay.relay_endpoint %q", c.Relay.RelayEndpoint)
		}
	}
	return nil
}

func (r RelayConfig) Host() string {
	ep := strings.TrimSpace(r.RelayEndpoint)
	if ep == "" {
		return ""
	}
	if h, _, err := net.SplitHostPort(ep); err == nil {
		return strings.TrimSpace(h)
	}
	return strings.Trim(ep, "[]")
}

func (r RelayConfig) LinkPort() int {
	ep := strings.TrimSpace(r.RelayEndpoint)
	if _, p, err := net.SplitHostPort(ep); err == nil {
		if port, convErr := strconv.Atoi(p); convErr == nil && port > 0 && port <= 65535 {
			return port
		}
	}
	return 51821
}

func (r RelayConfig) NormalizedLinkEndpoint() string {
	host := r.Host()
	if host == "" {
		return ""
	}
	return net.JoinHostPort(host, strconv.Itoa(r.LinkPort()))
}

func (r RelayConfig) EffectivePublicWGPort() int {
	if r.PublicWGPort > 0 && r.PublicWGPort <= 65535 {
		return r.PublicWGPort
	}
	return 51820
}

// RelayServerLinkPeerIP derives the VPS side link IP (e.g. 10.77.0.1/32 from 10.77.0.2/32).
func (r RelayConfig) RelayServerLinkPeerIP() string {
	ip, _, err := net.ParseCIDR(r.LinkIP)
	if err != nil || ip.To4() == nil {
		return "10.77.0.1/32"
	}
	ip4 := ip.To4()
	return fmt.Sprintf("%d.%d.%d.1/32", ip4[0], ip4[1], ip4[2])
}

// EffectivePhoneEndpoint returns the host:port phones should connect to over WireGuard.
// When relay mode is enabled, this points at the VPS relay public port (e.g. <vps>:51820).
func (c Config) EffectivePhoneEndpoint(fallbackLANHost string) string {
	if c.Relay.Enabled {
		host := c.Relay.Host()
		if host != "" {
			return net.JoinHostPort(host, strconv.Itoa(c.Relay.EffectivePublicWGPort()))
		}
	}
	endpointHost := strings.TrimSpace(c.PublicEndpoint)
	if endpointHost == "" {
		endpointHost = fallbackLANHost
	}
	if endpointHost == "" {
		endpointHost = "127.0.0.1"
	}
	if _, _, err := net.SplitHostPort(endpointHost); err == nil {
		return endpointHost
	}
	return net.JoinHostPort(endpointHost, strconv.Itoa(c.WGPort))
}

// ResolveLANBindIP resolves a private/loopback IPv4 bind address for the pairing/admin HTTPS API.
// It refuses to bind to 0.0.0.0 or public internet-routable addresses.
func ResolveLANBindIP(configured string) (string, error) {
	if configured != "" && configured != "auto-lan" {
		ip := net.ParseIP(configured)
		if ip == nil || ip.To4() == nil {
			return "", fmt.Errorf("api_bind_ip %q must be a valid IPv4 address", configured)
		}
		if ip.IsUnspecified() {
			return "", errors.New("api_bind_ip 0.0.0.0 is forbidden; pairing API must bind to a LAN or loopback IP only")
		}
		if !IsPrivateOrLoopbackIPv4(ip) {
			return "", fmt.Errorf("api_bind_ip %q is not a private LAN or loopback IP", configured)
		}
		return ip.String(), nil
	}

	ifaces, err := net.Interfaces()
	if err != nil {
		return "", fmt.Errorf("enumerate network interfaces: %w", err)
	}

	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		if isVirtualOrTunnelIface(iface.Name) {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, addr := range addrs {
			ipNet, ok := addr.(*net.IPNet)
			if !ok {
				continue
			}
			ip4 := ipNet.IP.To4()
			if ip4 == nil {
				continue
			}
			if ip4.IsPrivate() {
				return ip4.String(), nil
			}
		}
	}

	return "127.0.0.1", nil
}

func IsPrivateOrLoopbackIPv4(ip net.IP) bool {
	ip4 := ip.To4()
	if ip4 == nil {
		return false
	}
	return ip4.IsPrivate() || ip4.IsLoopback() || ip4.IsLinkLocalUnicast()
}

func isVirtualOrTunnelIface(name string) bool {
	prefixes := []string{"wg", "docker", "br-", "veth", "virbr", "tun", "tap"}
	for _, p := range prefixes {
		if len(name) >= len(p) && name[:len(p)] == p {
			return true
		}
	}
	return false
}
