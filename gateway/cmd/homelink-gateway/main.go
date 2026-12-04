package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"text/tabwriter"
	"time"

	"github.com/homelink/gateway/internal/api"
	"github.com/homelink/gateway/internal/config"
	gwcrypto "github.com/homelink/gateway/internal/crypto"
	"github.com/homelink/gateway/internal/doctor"
	"github.com/homelink/gateway/internal/store"
	"github.com/homelink/gateway/internal/wg"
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
	case "doctor":
		runDoctor(args)
	case "relay-setup":
		runRelaySetup(args)
	default:
		printUsage()
		os.Exit(2)
	}
}

func printUsage() {
	fmt.Fprintln(os.Stderr, `Usage: homelink-gateway <command> [flags]

Commands:
  serve        Start WireGuard interface, NAT forwarding, peer reaper, and LAN HTTPS pairing API
  pair         Generate a single-use 6-digit token and print terminal QR code
  devices      List paired and revoked devices
  revoke       Revoke a device by ID and remove it from wg0 immediately
  doctor       Verify IP forwarding, NAT masquerade, wg0, relay link, and CGNAT status
  relay-setup  Print gateway relay public key and configure/verify the outbound wg-relay link`)
}

func parseConfigFlag(name string, args []string) (config.Config, *flag.FlagSet) {
	fs := flag.NewFlagSet(name, flag.ExitOnError)
	cfgPath := fs.String("config", defaultConfigPath(), "Path to config.json")
	_ = fs.Parse(args)
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	return cfg, fs
}

func defaultConfigPath() string {
	if env := os.Getenv("HOMELINK_CONFIG"); env != "" {
		return env
	}
	return "/etc/homelink/config.json"
}

func runServe(args []string) {
	cfg, _ := parseConfigFlag("serve", args)

	keys, err := gwcrypto.EnsureServerWGKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("server keys error: %v", err)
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

	wgMgr := wg.NewManager(
		cfg.WGInterface,
		cfg.WGPort,
		cfg.WGSubnet,
		cfg.WGMTU,
		keys.PrivateKeyPath,
		cfg.WANInterface,
	)

	mode, err := wgMgr.SetupInterface()
	if err != nil {
		log.Fatalf("WireGuard setup failed: %v", err)
	}
	log.Printf("WireGuard interface %s up (backend=%s, udp_port=%d, subnet=%s)",
		cfg.WGInterface, mode, cfg.WGPort, cfg.WGSubnet)

	// Restore active peers and purge any expired ones on startup
	reconcilePeers(st, wgMgr)

	var relayKeyPath string
	if cfg.Relay.Enabled {
		relayKeys, err := gwcrypto.EnsureRelayWGKeys(cfg.DataDir)
		if err != nil {
			log.Fatalf("relay keys error: %v", err)
		}
		relayKeyPath = relayKeys.PrivateKeyPath
		relayMode, err := wgMgr.SetupRelayLink(
			cfg.Relay.LinkInterface,
			cfg.Relay.LinkIP,
			cfg.WGMTU,
			relayKeyPath,
			cfg.Relay.RelayPublicKey,
			cfg.Relay.NormalizedLinkEndpoint(),
			cfg.Relay.RelayServerLinkPeerIP(),
		)
		if err != nil {
			log.Fatalf("relay link %s setup failed: %v", cfg.Relay.LinkInterface, err)
		}
		log.Printf("Relay link %s up (backend=%s, endpoint=%s, link_ip=%s, keepalive=25s)",
			cfg.Relay.LinkInterface, relayMode, cfg.Relay.NormalizedLinkEndpoint(), cfg.Relay.LinkIP)
	}

	srv := api.NewServer(cfg, st, wgMgr, keys.PublicKey, adminToken)
	httpSrv := srv.NewHTTPServer(lanIP, tlsAssets.Certificate)

	log.Printf("Pairing/Admin HTTPS API bound strictly to LAN https://%s:%d", lanIP, cfg.APIPort)
	log.Printf("TLS SPKI fingerprint: %s", tlsAssets.SPKIFingerprint)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	go func() {
		ticker := time.NewTicker(30 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				reconcilePeers(st, wgMgr)
				if cfg.Relay.Enabled {
					if err := wgMgr.ReconcileRelayLink(
						cfg.Relay.LinkInterface,
						cfg.Relay.LinkIP,
						cfg.WGMTU,
						relayKeyPath,
						cfg.Relay.RelayPublicKey,
						cfg.Relay.NormalizedLinkEndpoint(),
						cfg.Relay.RelayServerLinkPeerIP(),
						150*time.Second,
					); err != nil {
						log.Printf("relay link reconnect warning: %v", err)
					}
				}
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
		log.Println("Shutting down HomeLink gateway...")
		shutCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutCtx)
	case serveErr := <-errCh:
		if serveErr != nil {
			log.Fatalf("HTTPS server error: %v", serveErr)
		}
	}
}

func reconcilePeers(st *store.Store, wgMgr *wg.Manager) {
	now := time.Now().UTC()
	active, expired, err := st.ActivePeers(now)
	if err != nil {
		log.Printf("reconcile peers read error: %v", err)
		return
	}
	for _, exp := range expired {
		_ = wgMgr.RemovePeer(exp.PublicKey)
	}
	for _, p := range active {
		if err := wgMgr.AddOrUpdatePeer(p.PublicKey, p.TunnelIP); err != nil {
			log.Printf("restore peer %s failed: %v", p.DeviceID, err)
		}
	}
	if stats, err := wgMgr.DumpPeers(); err == nil {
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

	cfg, err := config.Load(*cfgPath)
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
	if cfg.Relay.Enabled {
		fmt.Printf("WG Endpoint  : %s (via VPS relay)\n", cfg.EffectivePhoneEndpoint(lanIP))
	} else {
		fmt.Printf("WG Endpoint  : %s\n", cfg.EffectivePhoneEndpoint(lanIP))
	}
	fmt.Printf("Fingerprint  : %s\n", tlsAssets.SPKIFingerprint)
	fmt.Printf("Expires At   : %s (single-use)\n\n", expiresAt.Local().Format(time.RFC1123))
}

func runDevices(args []string) {
	cfg, _ := parseConfigFlag("devices", args)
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
		log.Fatal("Usage: homelink-gateway revoke [--config ...] <device_id>")
	}
	deviceID := strings.TrimSpace(remaining[0])

	cfg, err := config.Load(*cfgPath)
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

	keys, _ := gwcrypto.EnsureServerWGKeys(cfg.DataDir)
	wgMgr := wg.NewManager(cfg.WGInterface, cfg.WGPort, cfg.WGSubnet, cfg.WGMTU, keys.PrivateKeyPath, cfg.WANInterface)
	if err := wgMgr.RemovePeer(revokedPeer.PublicKey); err != nil {
		log.Printf("warning: revoked in store, wg0 removal returned: %v", err)
	}

	fmt.Printf("Revoked device %s (%s) and removed peer from %s.\n",
		revokedPeer.DeviceID, revokedPeer.DeviceName, cfg.WGInterface)
}

func runDoctor(args []string) {
	cfg, _ := parseConfigFlag("doctor", args)
	results := doctor.RunAll(cfg)
	output, allOK := doctor.FormatResults(results)
	fmt.Print(output)
	if !allOK {
		os.Exit(1)
	}
}

func runRelaySetup(args []string) {
	cfg, _ := parseConfigFlag("relay-setup", args)
	relayKeys, err := gwcrypto.EnsureRelayWGKeys(cfg.DataDir)
	if err != nil {
		log.Fatalf("relay keys error: %v", err)
	}

	fmt.Println("HomeLink Relay Setup")
	fmt.Printf("Gateway Relay Public Key : %s\n", relayKeys.PublicKey)
	fmt.Printf("Gateway Link IP          : %s\n", cfg.Relay.LinkIP)
	fmt.Println("\nRun on your VPS to authorize this gateway:")
	fmt.Printf("  homelink-relay add-gateway %s\n\n", relayKeys.PublicKey)

	if !cfg.Relay.Enabled {
		fmt.Println("Relay mode is currently disabled in config.")
		fmt.Println("Add the relay block to config.json, then re-run 'homelink-gateway relay-setup' to verify handshake:")
		fmt.Println(`  "relay": { "enabled": true, "relay_public_key": "<VPS_KEY>", "relay_endpoint": "<VPS_IP>:51821", "link_ip": "10.77.0.2/32" }`)
		return
	}

	wgMgr := wg.NewManager(cfg.WGInterface, cfg.WGPort, cfg.WGSubnet, cfg.WGMTU, relayKeys.PrivateKeyPath, cfg.WANInterface)
	mode, err := wgMgr.SetupRelayLink(
		cfg.Relay.LinkInterface,
		cfg.Relay.LinkIP,
		cfg.WGMTU,
		relayKeys.PrivateKeyPath,
		cfg.Relay.RelayPublicKey,
		cfg.Relay.NormalizedLinkEndpoint(),
		cfg.Relay.RelayServerLinkPeerIP(),
	)
	if err != nil {
		log.Fatalf("failed bringing up %s: %v", cfg.Relay.LinkInterface, err)
	}
	fmt.Printf("Brought up %s (%s) -> %s. Waiting up to 6s for VPS handshake...\n",
		cfg.Relay.LinkInterface, mode, cfg.Relay.NormalizedLinkEndpoint())

	deadline := time.Now().Add(6 * time.Second)
	for time.Now().Before(deadline) {
		stats, dumpErr := wgMgr.DumpInterfacePeers(cfg.Relay.LinkInterface)
		if dumpErr == nil {
			if peer, ok := stats[cfg.Relay.RelayPublicKey]; ok && !peer.LastHandshake.IsZero() && time.Since(peer.LastHandshake) < 30*time.Second {
				fmt.Printf("PASS: Relay link handshake confirmed (%s ago, rx=%d B, tx=%d B)\n",
					time.Since(peer.LastHandshake).Round(time.Second), peer.RxBytes, peer.TxBytes)
				fmt.Printf("Phones will pair with endpoint %s (relay mode).\n", cfg.EffectivePhoneEndpoint(""))
				return
			}
		}
		time.Sleep(500 * time.Millisecond)
	}
	fmt.Println("WARN: No handshake from VPS relay yet. Confirm 'homelink-relay add-gateway' ran on the VPS and UDP port matches.")
	os.Exit(1)
}
var _ = json.Marshal
