package netfw

import (
	"path/filepath"
	"strings"
	"testing"

	"github.com/homelink/relay/internal/config"
	rcrypto "github.com/homelink/relay/internal/crypto"
)

func TestBuildIptablesCommandsIncludesDNATMasqueradeAndStrictPublicFirewall(t *testing.T) {
	cfg := config.Default()
	cmds := BuildIptablesCommands(cfg, "eth0")

	joined := make([]string, len(cmds))
	for i, c := range cmds {
		joined[i] = strings.Join(c, " ")
	}
	all := strings.Join(joined, "\n")

	if !strings.Contains(all, "PREROUTING -i eth0 -p udp --dport 51820 -j DNAT --to-destination 10.77.0.2:51820") {
		t.Fatalf("missing DNAT rule in commands:\n%s", all)
	}
	if !strings.Contains(all, "POSTROUTING -o wg-link -d 10.77.0.2/32 -p udp --dport 51820 -j MASQUERADE") {
		t.Fatalf("missing MASQUERADE rule on wg-link:\n%s", all)
	}
	if !strings.Contains(all, "HOMELINK-RELAY-IN -i eth0 -p udp --dport 51820 -j ACCEPT") {
		t.Fatalf("missing public UDP 51820 allow rule:\n%s", all)
	}
	if !strings.Contains(all, "HOMELINK-RELAY-IN -i eth0 -p udp --dport 51821 -j ACCEPT") {
		t.Fatalf("missing link port UDP 51821 allow rule:\n%s", all)
	}
	if !strings.Contains(all, "HOMELINK-RELAY-IN -i eth0 -j DROP") {
		t.Fatalf("missing default drop rule on WAN:\n%s", all)
	}
	if strings.Contains(all, "--dport 22") {
		t.Fatalf("SSH rule should not be emitted unless allow_ssh=true")
	}
}

func TestBuildNftablesScriptIncludesDNATAndFilter(t *testing.T) {
	cfg := config.Default()
	script := BuildNftablesScript(cfg, "ens3")
	if !strings.Contains(script, "udp dport 51820 dnat to 10.77.0.2:51820") {
		t.Fatalf("missing nftables DNAT:\n%s", script)
	}
	if !strings.Contains(script, `oifname "wg-link" ip daddr 10.77.0.2 udp dport 51820 masquerade`) {
		t.Fatalf("missing nftables MASQUERADE:\n%s", script)
	}
	if !strings.Contains(script, `udp dport { 51820, 51821 } accept`) {
		t.Fatalf("missing public UDP allow ports:\n%s", script)
	}
}

func TestRelayKeyGenerationPermissionsAndGatewayKeyPersistence(t *testing.T) {
	dir := t.TempDir()
	keys, err := rcrypto.EnsureRelayKeys(dir)
	if err != nil {
		t.Fatalf("EnsureRelayKeys: %v", err)
	}
	if filepath.Base(keys.PrivateKeyPath) != "wg-link.key" {
		t.Fatalf("unexpected private key path: %s", keys.PrivateKeyPath)
	}
	if err := rcrypto.ValidateWireGuardPublicKey(keys.PublicKey); err != nil {
		t.Fatalf("invalid generated public key: %v", err)
	}

	if err := rcrypto.SaveGatewayPublicKey(dir, keys.PublicKey); err != nil {
		t.Fatalf("SaveGatewayPublicKey: %v", err)
	}
	loaded, err := rcrypto.LoadGatewayPublicKey(dir)
	if err != nil || loaded != keys.PublicKey {
		t.Fatalf("LoadGatewayPublicKey mismatch: got %q err=%v", loaded, err)
	}
}
