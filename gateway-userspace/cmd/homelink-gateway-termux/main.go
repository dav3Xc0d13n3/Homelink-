package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"text/tabwriter"
	"time"

	"github.com/homelink/gateway/internal/api"
	"github.com/homelink/gateway/internal/config"
	gwcrypto "github.com/homelink/gateway/internal/crypto"
	"github.com/homelink/gateway/internal/store"
	"github.com/homelink/gateway-userspace/internal/proxy"
	"github.com/homelink/gateway-userspace/internal/userspace"
	qrcode "github.com/skip2/go-qrcode"
)

func main() {
	if len(os.Args) < 2 {
		printUsage()
		os.Exit(2)
	}

	subcmd := os.Args[1]
	args := os.Args[2:]

	switch subcmd {
	case "serve":
		runServe(args)
	case "pair":
		runPair(args)
	case "devices":
		runDevices(args)
	case "revoke":
		runRevoke(args)
	case "relay-setup":
		runRelaySetup(args)
	default:
		printUsage()
		os.Exit(2)
	}
}

func printUsage() {
	fmt.Fprintln(os.Stderr, `Usage: homelink-gateway-termux <command> [flags]

Unprivileged userspace HomeLink gateway (Termux / non-root Android or Linux).
Reuses core pairing, peer store, tokens, and session expiry from gateway/.

Commands:
  serve        Start userspace WireGuard (netstack), TCP/UDP/DNS proxy, and LAN HTTPS pairing API
  pair         Generate a single-use 6-digit token and print terminal QR code
  devices      List paired and revoked devices
  revoke       Revoke a device by ID and disconnect its flows immediately
  relay-setup  Print the gateway relay link public key for Stage 8 VPS CGNAT relay`)
}

func defaultConfigPath() string {
	if env := os.Getenv("HOMELINK_CONFIG"); env != "" {
		return env
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		return filepath.Join(home, ".homelink", "config.json")
	}
	return "./homelink-config.json"
}

func loadTermuxConfig(path string) (config.Config, error) {
	cfg, err := config.Load(path)
	if err != nil {
		return cfg, err
	}
	// If config did not override Linux default /var/lib/homelink and we're non-root (e.g. Termux),
	// keep state inside ~/.homelink automatically.
	if cfg.DataDir == "/var/lib/homelink" && os.Geteuid() != 0 {
		if home, herr := os.UserHomeDir(); herr == nil && home != "" {
			cfg.DataDir = filepath.Join(home, ".homelink")
		}
	}
	return cfg, nil
}

func runServe(args []string) {
	fs := flag.NewFlagSet("serve", flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to config.json")
	maxFlows := fs.Int("max-flows-per-peer", 128, "Maximum concurrent TCP/UDP flows per peer")
	_ = fs.Parse(args)

	cfg, err := loadTermuxConfig(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}

	keys, err := gwcrypto.EnsureServerWGKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("server keys error: %v", err)
	}
	rawPrivBytes, err := os.ReadFile(keys.PrivateKeyPath)
	if err != nil {
		log.Fatalf("read server private key error: %v", err)
	}

	lanIP, err := config.ResolveLANBindIP(cfg.APIBindIP)
	if err != nil {
		log.Fatalf("LAN bind resolution failed: %v", err)
	}
	tlsAssets, err := gwcrypto.EnsureSelfSignedTLS(cfg.DataDir, lanIP)
	if err != nil {
		log.Fatalf("TLS initialization failed: %v", err)
	}
	adminToken, err := gwcrypto.EnsureAdminToken(cfg.DataDir)
	if err != nil {
		log.Fatalf("admin token error: %v", err)
	}
	st, err := store.New(cfg.DataDir, cfg.WGSubnet)
	if err != nil {
		log.Fatalf("store error: %v", err)
	}

	limits, err := proxy.DefaultLimitsConfig(cfg.WGSubnet, cfg.DNSServers)
	if err != nil {
		log.Fatalf("proxy limits error: %v", err)
	}
	limits.MaxFlowsPerPeer = *maxFlows
	router := proxy.NewRouter(limits)

	engine, err := userspace.StartEngine(cfg, strings.TrimSpace(string(rawPrivBytes)), router)
	if err != nil {
		log.Fatalf("userspace WireGuard startup failed: %v", err)
	}
	defer engine.Close()

	log.Printf("Userspace WireGuard engine up (netstack, udp_port=%d, subnet=%s, max_flows_per_peer=%d, no_root=true)",
		cfg.WGPort, cfg.WGSubnet, limits.MaxFlowsPerPeer)

	reconcileUserspacePeers(st, engine, router)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	var relayBridge *userspace.RelayBridge
	if cfg.Relay.Enabled {
		relayKeys, rErr := gwcrypto.EnsureRelayWGKeys(cfg.DataDir)
		if rErr != nil {
			log.Fatalf("relay keys error: %v", rErr)
		}
		relayBridge, err = userspace.StartRelayBridge(ctx, cfg, relayKeys.PrivateKeyPath)
		if err != nil {
			log.Fatalf("userspace relay bridge failed: %v", err)
		}
		defer relayBridge.Close()
		log.Printf("Userspace relay bridge active -> %s (keepalive=25s)", cfg.Relay.NormalizedLinkEndpoint())
	}

	srv := api.NewServer(cfg, st, engine, keys.PublicKey, adminToken)
	httpSrv := srv.NewHTTPServer(lanIP, tlsAssets.Certificate)
	log.Printf("Pairing/Admin HTTPS API bound to LAN https://%s:%d", lanIP, cfg.APIPort)
	log.Printf("TLS SPKI fingerprint: %s", tlsAssets.SPKIFingerprint)

	go func() {
		ticker := time.NewTicker(15 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				reconcileUserspacePeers(st, engine, router)
			}
		}
	}()

	errCh := make(chan error, 1)
	go func() {
		if err := httpSrv.ListenAndServeTLS("", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
			errCh <- err
		}
		close(errCh)
	}()

	select {
	case <-ctx.Done():
		log.Println("Shutting down HomeLink Termux userspace gateway...")
		shutCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutCtx)
	case serveErr := <-errCh:
		if serveErr != nil {
			log.Fatalf("HTTPS server error: %v", serveErr)
		}
	}
}

func reconcileUserspacePeers(st *store.Store, engine *userspace.Engine, router *proxy.Router) {
	now := time.Now().UTC()
	peers, err := st.ListPeers()
	if err != nil {
		log.Printf("reconcile peers read error: %v", err)
		return
	}
	router.SyncPeers(peers, now)

	active, expired, err := st.ActivePeers(now)
	if err != nil {
		return
	}
	for _, exp := range expired {
		_ = engine.RemovePeer(exp.PublicKey)
	}
	for _, p := range active {
		if err := engine.AddOrUpdatePeer(p.PublicKey, p.TunnelIP); err != nil {
			log.Printf("restore peer %s failed: %v", p.DeviceID, err)
		}
	}
	if stats, err := engine.DumpPeers(); err == nil {
		handshakes := make(map[string]time.Time, len(stats))
		for pub, s := range stats {
			if !s.LastHandshake.IsZero() {
				handshakes[pub] = s.LastHandshake
			}
		}
		_ = st.UpdateLastSeen(handshakes)
	}
}

func runPair(args []string) {
	fs := flag.NewFlagSet("pair", flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to config.json")
	ttlFlag := fs.Duration("ttl", 0, "Override pairing token TTL (e.g. 5m)")
	_ = fs.Parse(args)

	cfg, err := loadTermuxConfig(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	lanIP, err := config.ResolveLANBindIP(cfg.APIBindIP)
	if err != nil {
		log.Fatalf("LAN bind IP error: %v", err)
	}
	tlsAssets, err := gwcrypto.EnsureSelfSignedTLS(cfg.DataDir, lanIP)
	if err != nil {
		log.Fatalf("TLS cert error: %v", err)
	}
	st, err := store.New(cfg.DataDir, cfg.WGSubnet)
	if err != nil {
		log.Fatalf("store error: %v", err)
	}

	ttl := time.Duration(cfg.PairingTTLSeconds) * time.Second
	if *ttlFlag > 0 {
		ttl = *ttlFlag
	}
	token, err := gwcrypto.GenerateSixDigitToken()
	if err != nil {
		log.Fatalf("token generation error: %v", err)
	}
	expiresAt, err := st.CreatePairingToken(token, ttl, time.Now().UTC())
	if err != nil {
		log.Fatalf("save pairing token error: %v", err)
	}

	gatewayURL := fmt.Sprintf("https://%s:%d", lanIP, cfg.APIPort)
	payloadBytes, err := api.BuildPairingQRPayload(gatewayURL, token, tlsAssets.SPKIFingerprint, expiresAt)
	if err != nil {
		log.Fatalf("QR JSON error: %v", err)
	}
	qr, err := qrcode.New(string(payloadBytes), qrcode.Medium)
	if err != nil {
		log.Fatalf("QR render error: %v", err)
	}

	fmt.Println("\nScan this QR code in the HomeLink Android app (Pairing tab):")
	fmt.Println(qr.ToSmallString(false))
	fmt.Printf("6-Digit Code : %s\n", token)
	fmt.Printf("Gateway URL  : %s\n", gatewayURL)
	fmt.Printf("WG Endpoint  : %s (relay=%v)\n", cfg.EffectivePhoneEndpoint(lanIP), cfg.Relay.Enabled)
	fmt.Printf("Fingerprint  : %s\n", tlsAssets.SPKIFingerprint)
	fmt.Printf("Expires At   : %s (single-use)\n\n", expiresAt.Local().Format(time.RFC1123))
}

func runDevices(args []string) {
	fs := flag.NewFlagSet("devices", flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to config.json")
	_ = fs.Parse(args)

	cfg, err := loadTermuxConfig(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	st, err := store.New(cfg.DataDir, cfg.WGSubnet)
	if err != nil {
		log.Fatalf("store error: %v", err)
	}
	peers, err := st.ListPeers()
	if err != nil {
		log.Fatalf("list peers error: %v", err)
	}
	if len(peers) == 0 {
		fmt.Println("No devices paired yet.")
		return
	}

	w := tabwriter.NewWriter(os.Stdout, 0, 0, 2, ' ', 0)
	fmt.Fprintln(w, "DEVICE ID\tNAME\tTUNNEL IP\tSTATUS\tLAST SEEN\tEXPIRES AT")
	now := time.Now().UTC()
	for _, p := range peers {
		status := "ACTIVE"
		if p.Revoked {
			status = "REVOKED"
		} else if !now.Before(p.ExpiresAt) {
			status = "EXPIRED"
		}
		lastSeen := "never"
		if p.LastSeen != nil {
			lastSeen = p.LastSeen.Local().Format("2006-01-02 15:04")
		}
		fmt.Fprintf(w, "%s\t%s\t%s\t%s\t%s\t%s\n",
			p.DeviceID, p.DeviceName, p.TunnelIP, status, lastSeen, p.ExpiresAt.Local().Format("2006-01-02"))
	}
	_ = w.Flush()
}

func runRevoke(args []string) {
	fs := flag.NewFlagSet("revoke", flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to config.json")
	_ = fs.Parse(args)

	remaining := fs.Args()
	if len(remaining) < 1 || strings.TrimSpace(remaining[0]) == "" {
		log.Fatal("Usage: homelink-gateway-termux revoke [--config ...] <device_id>")
	}
	deviceID := strings.TrimSpace(remaining[0])

	cfg, err := loadTermuxConfig(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	st, err := store.New(cfg.DataDir, cfg.WGSubnet)
	if err != nil {
		log.Fatalf("store error: %v", err)
	}

	revokedPeer, err := st.RevokeDevice(deviceID, time.Now().UTC())
	if err != nil {
		log.Fatalf("revoke failed: %v", err)
	}
	fmt.Printf("Revoked device %s (%s). Active serve instance disconnects peer within 15s (or call DELETE /devices/%s).\n",
		revokedPeer.DeviceID, revokedPeer.DeviceName, revokedPeer.DeviceID)
}

func runRelaySetup(args []string) {
	fs := flag.NewFlagSet("relay-setup", flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to config.json")
	_ = fs.Parse(args)

	cfg, err := loadTermuxConfig(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	relayKeys, err := gwcrypto.EnsureRelayWGKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("relay keys error: %v", err)
	}

	fmt.Println("HomeLink Termux Relay Setup")
	fmt.Printf("Gateway Relay Public Key : %s\n", relayKeys.PublicKey)
	fmt.Printf("Gateway Link IP          : %s\n", cfg.Relay.LinkIP)
	fmt.Println("\nRun on your VPS to authorize this phone gateway:")
	fmt.Printf("  homelink-relay add-gateway %s\n", relayKeys.PublicKey)
}
