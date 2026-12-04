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

type Config struct {
	DataDir        string `json:"data_dir"`
	LinkInterface  string `json:"link_interface"`
	LinkCIDR       string `json:"link_cidr"`
	GatewayLinkIP  string `json:"gateway_link_ip"`
	LinkPort       int    `json:"link_port"`
	PublicWGPort   int    `json:"public_wg_port"`
	WANInterface   string `json:"wan_interface"`
	PublicEndpoint string `json:"public_endpoint"`
	AllowSSH       bool   `json:"allow_ssh"`
}

func Default() Config {
	return Config{
		DataDir:       "/var/lib/homelink-relay",
		LinkInterface: "wg-link",
		LinkCIDR:      "10.77.0.1/24",
		GatewayLinkIP: "10.77.0.2/32",
		LinkPort:      51821,
		PublicWGPort:  51820,
		WANInterface:  "auto",
		AllowSSH:      false,
	}
}

func Load(path string) (Config, error) {
	cfg := Default()
	if strings.TrimSpace(path) != "" {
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
	if v := os.Getenv("HOMELINK_RELAY_DATA_DIR"); v != "" {
		cfg.DataDir = v
	}
	if v := os.Getenv("HOMELINK_RELAY_LINK_INTERFACE"); v != "" {
		cfg.LinkInterface = v
	}
	if v := os.Getenv("HOMELINK_RELAY_LINK_CIDR"); v != "" {
		cfg.LinkCIDR = v
	}
	if v := os.Getenv("HOMELINK_RELAY_GATEWAY_LINK_IP"); v != "" {
		cfg.GatewayLinkIP = v
	}
	if v := os.Getenv("HOMELINK_RELAY_LINK_PORT"); v != "" {
		if p, err := strconv.Atoi(v); err == nil {
			cfg.LinkPort = p
		}
	}
	if v := os.Getenv("HOMELINK_RELAY_PUBLIC_WG_PORT"); v != "" {
		if p, err := strconv.Atoi(v); err == nil {
			cfg.PublicWGPort = p
		}
	}
	if v := os.Getenv("HOMELINK_RELAY_WAN_INTERFACE"); v != "" {
		cfg.WANInterface = v
	}
	if v := os.Getenv("HOMELINK_RELAY_PUBLIC_ENDPOINT"); v != "" {
		cfg.PublicEndpoint = v
	}
	if v := os.Getenv("HOMELINK_RELAY_ALLOW_SSH"); v == "1" || strings.EqualFold(v, "true") {
		cfg.AllowSSH = true
	}
}

func (c *Config) Validate() error {
	if strings.TrimSpace(c.DataDir) == "" {
		return errors.New("data_dir must not be empty")
	}
	c.DataDir = filepath.Clean(c.DataDir)

	if strings.TrimSpace(c.LinkInterface) == "" || len(c.LinkInterface) > 15 {
		return fmt.Errorf("invalid link_interface: %q", c.LinkInterface)
	}
	linkIP, linkNet, err := net.ParseCIDR(c.LinkCIDR)
	if err != nil || linkIP.To4() == nil {
		return fmt.Errorf("invalid link_cidr %q: must be IPv4 CIDR", c.LinkCIDR)
	}

	gwIPStr := strings.TrimSpace(c.GatewayLinkIP)
	if !strings.Contains(gwIPStr, "/") {
		gwIPStr += "/32"
	}
	gwIP, gwNet, err := net.ParseCIDR(gwIPStr)
	if err != nil || gwIP.To4() == nil {
		return fmt.Errorf("invalid gateway_link_ip %q", c.GatewayLinkIP)
	}
	ones, bits := gwNet.Mask.Size()
	if ones != 32 || bits != 32 {
		return fmt.Errorf("gateway_link_ip %q must be a /32 host CIDR", c.GatewayLinkIP)
	}
	if !linkNet.Contains(gwIP) || gwIP.Equal(linkIP) {
		return fmt.Errorf("gateway_link_ip %s must reside inside link_cidr %s and differ from %s", gwIP, c.LinkCIDR, linkIP)
	}
	c.GatewayLinkIP = fmt.Sprintf("%s/32", gwIP.String())

	if c.LinkPort < 1 || c.LinkPort > 65535 {
		return fmt.Errorf("invalid link_port: %d", c.LinkPort)
	}
	if c.PublicWGPort < 1 || c.PublicWGPort > 65535 {
		return fmt.Errorf("invalid public_wg_port: %d", c.PublicWGPort)
	}
	if c.LinkPort == c.PublicWGPort {
		return fmt.Errorf("link_port (%d) and public_wg_port (%d) must differ", c.LinkPort, c.PublicWGPort)
	}
	return nil
}

func (c Config) GatewayHostIP() string {
	ip, _, err := net.ParseCIDR(c.GatewayLinkIP)
	if err != nil {
		return "10.77.0.2"
	}
	return ip.String()
}
