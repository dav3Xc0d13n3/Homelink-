package main

import (
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/homelink/relay/internal/config"
	rcrypto "github.com/homelink/relay/internal/crypto"
	"github.com/homelink/relay/internal/netfw"
)

func main() {
	if len(os.Args) < 2 {
		printUsage()
		os.Exit(2)
	}

	subcmd := os.Args[1]
	args := os.Args[2:]

	switch subcmd {
	case "init":
		runInit(args)
	case "serve":
		runServe(args)
	case "add-gateway":
		runAddGateway(args)
	case "status":
		runStatus(args)
	default:
		printUsage()
		os.Exit(2)
	}
}

func printUsage() {
	fmt.Fprintln(os.Stderr, `Usage: homelink-relay <command> [flags]

Commands:
  init                      Generate VPS wg-link keypair (0600) and print relay public key
  serve                     Bring up wg-link, ip_forward, DNAT (51820->10.77.0.2:51820), MASQUERADE, and firewall
  add-gateway <public_key>  Register the home gateway's WireGuard link public key (10.77.0.2/32)
  status                    Show wg-link status, gateway handshake age, bytes, and NAT/firewall state`)
}

func defaultConfigPath() string {
	if env := os.Getenv("HOMELINK_RELAY_CONFIG"); env != "" {
		return env
	}
	return "/etc/homelink-relay/config.json"
}

func parseConfig(name string, args []string) (config.Config, *flag.FlagSet) {
	fs := flag.NewFlagSet(name, flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to relay config.json")
	_ = fs.Parse(args)
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	return cfg, fs
}

func runInit(args []string) {
	cfg, _ := parseConfig("init", args)
	keys, err := rcrypto.EnsureRelayKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("key generation failed: %v", err)
	}
	fmt.Println("HomeLink Relay initialized.")
	fmt.Printf("Relay Public Key : %s\n", keys.PublicKey)
	fmt.Printf("Link Port (UDP)  : %d\n", cfg.LinkPort)
	fmt.Printf("Public WG Port   : %d\n", cfg.PublicWGPort)
	fmt.Printf("Private Key Path : %s (0600)\n", keys.PrivateKeyPath)
}

func runServe(args []string) {
	cfg, _ := parseConfig("serve", args)
	keys, err := rcrypto.EnsureRelayKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("relay keys error: %v", err)
	}
	gwPubKey, err := rcrypto.LoadGatewayPublicKey(cfg.DataDir)
	if err != nil {
		log.Fatalf("load gateway public key failed: %v", err)
	}

	mode, err := netfw.SetupRelayLink(cfg, keys.PrivateKeyPath, gwPubKey)
	if err != nil {
		log.Fatalf("relay setup failed: %v", err)
	}

	log.Printf("HomeLink relay up (iface=%s, mode=%s, link_port=%d/udp, public_dnat=%d/udp->%s:%d)",
		cfg.LinkInterface, mode, cfg.LinkPort, cfg.PublicWGPort, cfg.GatewayHostIP(), cfg.PublicWGPort)
	log.Printf("Relay Public Key: %s", keys.PublicKey)
	if gwPubKey == "" {
		log.Printf("No gateway peer registered yet. Run: homelink-relay add-gateway <gateway_wg_relay_public_key>")
	}

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	<-sigCh
	log.Println("Shutting down HomeLink relay...")
}

func runAddGateway(args []string) {
	fs := flag.NewFlagSet("add-gateway", flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to relay config.json")
	_ = fs.Parse(args)

	remaining := fs.Args()
	if len(remaining) < 1 || strings.TrimSpace(remaining[0]) == "" {
		log.Fatal("Usage: homelink-relay add-gateway [--config ...] <gateway_public_key>")
	}
	pubKey := strings.TrimSpace(remaining[0])

	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	if _, err := rcrypto.EnsureRelayKeys(cfg.DataDir); err != nil {
		log.Fatalf("relay keys error: %v", err)
	}
	if err := rcrypto.SaveGatewayPublicKey(cfg.DataDir, pubKey); err != nil {
		log.Fatalf("invalid gateway public key: %v", err)
	}

	if err := netfw.SetSingleGatewayPeer(cfg, pubKey); err != nil {
		fmt.Printf("Saved gateway public key (%s -> %s), will apply when %s starts (%v).\n",
			pubKey, cfg.GatewayLinkIP, cfg.LinkInterface, err)
		return
	}

	fmt.Printf("Registered gateway peer %s with AllowedIPs %s on %s.\n",
		pubKey, cfg.GatewayLinkIP, cfg.LinkInterface)
}

func runStatus(args []string) {
	cfg, _ := parseConfig("status", args)
	keys, err := rcrypto.EnsureRelayKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("relay keys error: %v", err)
	}
	savedGW, _ := rcrypto.LoadGatewayPublicKey(cfg.DataDir)
	st := netfw.InspectStatus(cfg)

	fmt.Printf("HomeLink VPS Relay Status\n")
	fmt.Printf("  Link Interface    : %s (up=%v, mode=%s)\n", cfg.LinkInterface, st.InterfaceUp, nonEmptyOr(st.InterfaceMode, "down"))
	fmt.Printf("  Link CIDR         : %s (listen UDP/%d)\n", cfg.LinkCIDR, cfg.LinkPort)
	fmt.Printf("  Public WG DNAT    : UDP/%d -> %s:%d (nat_rules=%v, ip_forward=%v)\n",
		cfg.PublicWGPort, cfg.GatewayHostIP(), cfg.PublicWGPort, st.NATRuleActive, st.IPForwardEnabled)
	fmt.Printf("  Host Firewall     : active=%v (allows only UDP/%d and UDP/%d publicly; allow_ssh=%v)\n",
		st.FirewallActive, cfg.PublicWGPort, cfg.LinkPort, cfg.AllowSSH)
	fmt.Printf("  Relay Public Key  : %s\n", keys.PublicKey)

	gwKey := st.GatewayPeerKey
	if gwKey == "" {
		gwKey = savedGW
	}
	if gwKey == "" {
		fmt.Printf("  Gateway Peer      : NOT REGISTERED (run 'homelink-relay add-gateway <key>')\n")
		return
	}
	fmt.Printf("  Gateway Peer Key  : %s\n", gwKey)
	fmt.Printf("  Gateway Link IP   : %s\n", nonEmptyOr(st.GatewayAllowedIP, cfg.GatewayLinkIP))
	if st.LastHandshake.IsZero() {
		fmt.Printf("  Last Handshake    : never (gateway offline or blocked)\n")
	} else {
		age := time.Since(st.LastHandshake).Round(time.Second)
		fmt.Printf("  Last Handshake    : %s (%s ago)\n", st.LastHandshake.Format(time.RFC3339), age)
	}
	fmt.Printf("  Link Traffic      : rx=%d bytes, tx=%d bytes\n", st.RxBytes, st.TxBytes)
}

func nonEmptyOr(v string, fallback string) string {
	if strings.TrimSpace(v) == "" {
		return fallback
	}
	return v
}
