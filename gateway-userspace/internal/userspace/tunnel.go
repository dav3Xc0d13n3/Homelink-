package userspace

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"log"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/homelink/gateway/internal/config"
	"github.com/homelink/gateway/internal/wg"
	"github.com/homelink/gateway-userspace/internal/proxy"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/icmp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const nicID = tcpip.NICID(1)

// Engine runs WireGuard + gVisor netstack completely in userspace (no /dev/net/tun, no iptables, no root)
// and implements gateway/internal/api.PeerSyncer directly.
type Engine struct {
	cfg      config.Config
	router   *proxy.Router
	tunDev   *netstackTun
	wgDevice *device.Device
	mu       sync.Mutex
}

func StartEngine(cfg config.Config, privKeyB64 string, router *proxy.Router) (*Engine, error) {
	privHex, err := base64KeyToHex(privKeyB64)
	if err != nil {
		return nil, fmt.Errorf("decode server private key: %w", err)
	}

	tunDev, err := newNetstackTun(cfg.WGInterface, cfg.WGMTU, router)
	if err != nil {
		return nil, fmt.Errorf("init userspace netstack tun: %w", err)
	}

	logger := device.NewLogger(device.LogLevelError, fmt.Sprintf("(%s) ", cfg.WGInterface))
	wgDev := device.NewDevice(tunDev, conn.NewDefaultBind(), logger)

	uapi := fmt.Sprintf("private_key=%s\nlisten_port=%d\n", privHex, cfg.WGPort)
	if err := wgDev.IpcSet(uapi); err != nil {
		wgDev.Close()
		return nil, fmt.Errorf("configure wireguard device: %w", err)
	}
	if err := wgDev.Up(); err != nil {
		wgDev.Close()
		return nil, fmt.Errorf("bring up wireguard device: %w", err)
	}

	return &Engine{
		cfg:      cfg,
		router:   router,
		tunDev:   tunDev,
		wgDevice: wgDev,
	}, nil
}

func (e *Engine) Close() {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.wgDevice != nil {
		e.wgDevice.Close()
	}
	if e.tunDev != nil {
		_ = e.tunDev.Close()
	}
	if e.router != nil {
		e.router.CloseAll()
	}
}

func (e *Engine) AddOrUpdatePeer(publicKey string, allowedIP string) error {
	e.mu.Lock()
	defer e.mu.Unlock()

	pubHex, err := base64KeyToHex(publicKey)
	if err != nil {
		return fmt.Errorf("invalid peer public key: %w", err)
	}
	if !strings.Contains(allowedIP, "/") {
		allowedIP += "/32"
	}
	uapi := fmt.Sprintf("public_key=%s\nreplace_allowed_ips=true\nallowed_ip=%s\n", pubHex, allowedIP)
	return e.wgDevice.IpcSet(uapi)
}

func (e *Engine) RemovePeer(publicKey string) error {
	e.mu.Lock()
	defer e.mu.Unlock()

	pubHex, err := base64KeyToHex(publicKey)
	if err != nil {
		return fmt.Errorf("invalid peer public key: %w", err)
	}
	uapi := fmt.Sprintf("public_key=%s\nremove=true\n", pubHex)
	return e.wgDevice.IpcSet(uapi)
}

func (e *Engine) DumpPeers() (map[string]wg.PeerStats, error) {
	e.mu.Lock()
	defer e.mu.Unlock()

	raw, err := e.wgDevice.IpcGet()
	if err != nil {
		return nil, err
	}
	return parseUAPIPeerStats(raw), nil
}

// netstackTun implements wireguard-go's tun.Device backed entirely by gVisor's userspace TCP/IP stack.
type netstackTun struct {
	name      string
	mtu       int
	ep        *channel.Endpoint
	stack     *stack.Stack
	events    chan tun.Event
	closeOnce sync.Once
	ctx       context.Context
	cancel    context.CancelFunc
}

func newNetstackTun(name string, mtu int, router *proxy.Router) (*netstackTun, error) {
	s := stack.New(stack.Options{
		NetworkProtocols: []stack.NetworkProtocolFactory{
			ipv4.NewProtocol,
			ipv6.NewProtocol,
		},
		TransportProtocols: []stack.TransportProtocolFactory{
			tcp.NewProtocol,
			udp.NewProtocol,
			icmp.NewProtocol4,
			icmp.NewProtocol6,
		},
	})

	ep := channel.New(256, uint32(mtu), "")
	if tcpipErr := s.CreateNIC(nicID, ep); tcpipErr != nil {
		return nil, fmt.Errorf("create netstack NIC: %v", tcpipErr)
	}

	// Accept packets for any destination IP sent into the tunnel by phones (0.0.0.0/0, ::/0).
	_ = s.SetPromiscuousMode(nicID, true)
	_ = s.SetSpoofing(nicID, true)
	s.SetRouteTable([]tcpip.Route{
		{Destination: header.IPv4EmptySubnet, NIC: nicID},
		{Destination: header.IPv6EmptySubnet, NIC: nicID},
	})

	ctx, cancel := context.WithCancel(context.Background())

	tcpFwd := tcp.NewForwarder(s, 0, 1024, func(r *tcp.ForwarderRequest) {
		id := r.ID()
		srcIP, ok := netipAddrFromTCPIP(id.RemoteAddress)
		dstIP, dstOK := netipAddrFromTCPIP(id.LocalAddress)
		if !ok || !dstOK {
			r.Complete(true)
			return
		}

		var wq waiter.Queue
		epConn, tcpipErr := r.CreateEndpoint(&wq)
		if tcpipErr != nil {
			r.Complete(true)
			return
		}
		r.Complete(false)

		peerConn := gonet.NewTCPConn(&wq, epConn)
		go func() {
			if err := router.HandleTCPFlow(srcIP, dstIP, id.LocalPort, peerConn); err != nil {
				log.Printf("userspace tcp flow %s -> %s:%d ended: %v", srcIP, dstIP, id.LocalPort, err)
			}
		}()
	})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcpFwd.HandlePacket)

	udpFwd := udp.NewForwarder(s, func(r *udp.ForwarderRequest) bool {
		id := r.ID()
		srcIP, ok := netipAddrFromTCPIP(id.RemoteAddress)
		dstIP, dstOK := netipAddrFromTCPIP(id.LocalAddress)
		if !ok || !dstOK {
			return false
		}

		var wq waiter.Queue
		epConn, tcpipErr := r.CreateEndpoint(&wq)
		if tcpipErr != nil {
			return false
		}

		peerConn := gonet.NewUDPConn(&wq, epConn)
		go func() {
			if err := router.HandleUDPFlow(srcIP, dstIP, id.LocalPort, peerConn); err != nil {
				log.Printf("userspace udp flow %s -> %s:%d ended: %v", srcIP, dstIP, id.LocalPort, err)
			}
		}()
		return true
	})
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udpFwd.HandlePacket)

	events := make(chan tun.Event, 2)
	events <- tun.EventUp

	return &netstackTun{
		name:   name,
		mtu:    mtu,
		ep:     ep,
		stack:  s,
		events: events,
		ctx:    ctx,
		cancel: cancel,
	}, nil
}

func (t *netstackTun) File() *os.File { return nil }

func (t *netstackTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	pkt := t.ep.ReadContext(t.ctx)
	if pkt == nil {
		return 0, os.ErrClosed
	}
	defer pkt.DecRef()

	buf := pkt.ToBuffer()
	defer buf.Release()
	flat := buf.Flatten()
	if len(bufs) == 0 || offset+len(flat) > len(bufs[0]) {
		return 0, nil
	}
	n := copy(bufs[0][offset:], flat)
	sizes[0] = n
	return 1, nil
}

func (t *netstackTun) Write(bufs [][]byte, offset int) (int, error) {
	written := 0
	for _, b := range bufs {
		if len(b) <= offset {
			continue
		}
		payload := b[offset:]
		if len(payload) < 1 {
			continue
		}
		var proto tcpip.NetworkProtocolNumber
		switch payload[0] >> 4 {
		case 4:
			proto = ipv4.ProtocolNumber
		case 6:
			proto = ipv6.ProtocolNumber
		default:
			continue
		}
		pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{
			Payload: buffer.MakeWithData(payload),
		})
		t.ep.InjectInbound(proto, pkt)
		pkt.DecRef()
		written++
	}
	return written, nil
}

func (t *netstackTun) MTU() (int, error)       { return t.mtu, nil }
func (t *netstackTun) Name() (string, error)     { return t.name, nil }
func (t *netstackTun) Events() <-chan tun.Event  { return t.events }
func (t *netstackTun) BatchSize() int            { return 1 }

func (t *netstackTun) Close() error {
	t.closeOnce.Do(func() {
		t.cancel()
		t.ep.Close()
		t.stack.Close()
		close(t.events)
	})
	return nil
}

func netipAddrFromTCPIP(addr tcpip.Address) (netip.Addr, bool) {
	slice := addr.AsSlice()
	parsed, ok := netip.AddrFromSlice(slice)
	if !ok {
		return netip.Addr{}, false
	}
	return parsed.Unmap(), true
}

func base64KeyToHex(b64 string) (string, error) {
	raw, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b64))
	if err != nil {
		return "", err
	}
	if len(raw) != 32 {
		return "", fmt.Errorf("expected 32-byte key, got %d bytes", len(raw))
	}
	return hex.EncodeToString(raw), nil
}

func parseUAPIPeerStats(raw string) map[string]wg.PeerStats {
	stats := make(map[string]wg.PeerStats)
	var current *wg.PeerStats
	var hsSec int64

	flush := func() {
		if current == nil || current.PublicKey == "" {
			return
		}
		if hsSec > 0 {
			current.LastHandshake = time.Unix(hsSec, 0).UTC()
		}
		stats[current.PublicKey] = *current
	}

	scanner := bufio.NewScanner(strings.NewReader(raw))
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		switch k {
		case "public_key":
			flush()
			current = &wg.PeerStats{}
			hsSec = 0
			if rawBytes, err := hex.DecodeString(v); err == nil && len(rawBytes) == 32 {
				current.PublicKey = base64.StdEncoding.EncodeToString(rawBytes)
			}
		case "endpoint":
			if current != nil {
				current.Endpoint = v
			}
		case "allowed_ip":
			if current != nil {
				if current.AllowedIPs == "" {
					current.AllowedIPs = v
				} else {
					current.AllowedIPs += "," + v
				}
			}
		case "last_handshake_time_sec":
			hsSec, _ = strconv.ParseInt(v, 10, 64)
		case "rx_bytes":
			if current != nil {
				current.RxBytes, _ = strconv.ParseInt(v, 10, 64)
			}
		case "tx_bytes":
			if current != nil {
				current.TxBytes, _ = strconv.ParseInt(v, 10, 64)
			}
		}
	}
	flush()
	return stats
}
