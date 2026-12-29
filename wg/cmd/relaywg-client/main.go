// Command relaywg-client is the Windows half of Full Mode: it stands up a
// WinTun adapter and runs a userspace WireGuard tunnel to the phone.
//
// It exists as a separate executable rather than as code inside the app for one
// reason: creating a network adapter and changing routes requires
// Administrator, and Relay is deliberately a per-user install that never asks
// for it (ADR-0005). Putting the privileged part in its own short-lived process
// keeps that property for everything except the mode that genuinely cannot have
// it, and keeps the elevation prompt tied to a single visible action.
//
// The configuration is handed over a stream, never as a file. It carries the
// client's private key, and a key written to a temp file survives a crash, a
// backup, and anyone reading the disk afterwards. A command line is no better:
// any process on the machine can read one.
//
// Protocol with the parent process, over a named pipe (-config-pipe) or over
// stdin and stdout when run by hand:
//
//	in      the wireguard-go IPC configuration, ended by "END-CONFIG"; then
//	        optional control lines ("ENDPOINT <ip:port>", "DISCONNECT")
//	out     "READY" once the peer has handshaked and traffic can flow, or
//	        "NO-HANDSHAKE" if the adapter came up and the peer never answered;
//	        then, only with -hold-on-loss, "PEER-LOST" and "PEER-BACK" as the
//	        phone stops and resumes answering
//	stderr  human-readable progress and errors
//	exit    tear the tunnel down when the stream closes, on "DISCONNECT",
//	        or on Ctrl+Break
package main

import (
	"bufio"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"flag"
	"fmt"
	"io"
	"net/netip"
	"os"
	"os/signal"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"

	"github.com/Mahdi-mortazavi/relay/wg/internal/phoneline"
	"github.com/Mahdi-mortazavi/relay/wg/internal/tcpbridge"
)

const (
	// Matches the endpoint's MTU (/wg/relaywg.go). A mismatch shows up as large
	// replies vanishing while small ones work, which reads like a broken site.
	mtu = 1420

	// Lower than any physical adapter's, so the tunnel wins for the prefixes it
	// is given without having to delete anyone else's routes. It was 5, which is what
	// Windows gives the fastest adapters by itself. Windows asks every network for a
	// name and waits for the ones it prefers, so on such a PC each name waited twelve
	// seconds for a resolver that the leak filters keep it from reaching.
	routeMetric = 0

	// Ends the configuration on stdin without closing it. See [readConfig].
	configTerminator = "END-CONFIG"

	// Graceful disconnect command sent before closing the pipe so persistent
	// kill-switch filters know the shutdown is intentional rather than a crash.
	disconnectCommand = "DISCONNECT"

	// Printed when the filters that keep traffic inside the tunnel could not
	// be installed. With -strict-leak-block (default), the tunnel refuses to
	// come up; with -strict-leak-block=false, it warns and continues.
	leakProtectionFailedLine = "LEAK-PROTECTION-FAILED"

	// Printed when Windows' filter service is off, so nobody can tell whether an
	// earlier kill switch is stored in it. It would be back with the service.
	lockdownUncheckedLine = "LOCKDOWN-UNCHECKED"

	// Prefix of the line the app sends when the phone turns up at a new address,
	// e.g. "ENDPOINT 192.168.1.14:51820". See [roam].
	endpointPrefix = "ENDPOINT "

	// Printed instead of READY when the adapter came up but the peer never
	// answered.
	noHandshakeLine = "NO-HANDSHAKE"

	// How long to wait for the first handshake before giving up on the peer.
	handshakeTimeout = 20 * time.Second

	// How stale the last handshake may get before a peer that does not answer on the
	// line (ADR-0019) counts as gone.
	handshakeStale = 3 * time.Minute

	handshakePoll = 250 * time.Millisecond

	// Printed when the peer goes quiet and again when it answers. See [watchPeer].
	peerLostLine = "PEER-LOST"
	peerBackLine = "PEER-BACK"

	// Printed when the phone says that it has stopped sharing, and when its internet
	// takes another way.
	peerStoppedLine    = "PEER-STOPPED"
	networkChangedLine = "NETWORK-CHANGED"
)

type runConfig struct {
	name              string
	address           string
	address6          string
	dns               string
	dns6              string
	routes            string
	routes6           string
	wgTcpBridge       string
	emitStats         bool
	pipe              string
	blockLeaks        bool
	strictLeakBlock   bool
	holdOnLoss        bool
	persistKillSwitch bool
	allowLAN          bool
	allowDiscovery    bool
	discoveryApp      string
	excludePrefixes   []netip.Prefix
	clearKillSwitch   bool
	// keepFor is the account to leave the service for, once permission was given (ADR-0022).
	keepFor string
	// peerNearby is that only a phone on a local network will do.
	peerNearby bool
	// blockUDP keeps every program's UDP out of the tunnel, except its lookups.
	blockUDP bool
}

func main() {
	if handled, err := runServiceCommand(os.Args[1:]); handled {
		if err != nil {
			fmt.Fprintf(os.Stderr, "relaywg-client: %v\n", err)
			os.Exit(1)
		}
		return
	}
	cfg, err := parseOptions(os.Args[1:])
	if errors.Is(err, flag.ErrHelp) {
		return
	}
	if err != nil {
		fmt.Fprintf(os.Stderr, "relaywg-client: %v\n", err)
		os.Exit(1)
	}
	if cfg.clearKillSwitch {
		if err := clearPersistentKillSwitch(); err != nil {
			fmt.Fprintf(os.Stderr, "relaywg-client: clear kill-switch failed: %v\n", err)
			os.Exit(1)
		}
		fmt.Fprintln(os.Stderr, "relaywg-client: persistent kill-switch filters cleared")
		return
	}
	if cfg.keepFor != "" {
		// The connection the person is waiting for matters more. Without it they are asked again.
		if err := installService(cfg.keepFor); err != nil {
			fmt.Fprintf(os.Stderr, "relaywg-client: permission could not be kept: %v\n", err)
		}
	}
	if err := run(cfg); err != nil {
		fmt.Fprintf(os.Stderr, "relaywg-client: %v\n", err)
		os.Exit(exitCodeOf(err))
	}
}

func exitCodeOf(err error) int {
	switch {
	case err == nil:
		return 0
	case errors.Is(err, errFiltersLeft):
		return exitFiltersLeft
	}
	return exitCleanFailure
}

func parseOptions(args []string) (runConfig, error) {
	flags := flag.NewFlagSet("relaywg-client", flag.ContinueOnError)
	name := flags.String("name", "Relay", "adapter name")
	address := flags.String("address", "10.13.37.2/32", "this end of the tunnel (IPv4)")
	address6 := flags.String("address6", "", "optional dual-stack IPv6 address on the tunnel (e.g. fd13:37::2/128)")
	dns := flags.String("dns", "", "DNS server to set on the adapter; empty leaves it alone")
	dns6 := flags.String("dns6", "", "optional IPv6 DNS server to set on the adapter")
	routes := flags.String("routes", "0.0.0.0/0", "comma-separated prefixes to send through the tunnel")
	routes6 := flags.String("routes6", "", "comma-separated IPv6 prefixes to send through the tunnel (defaults to ::/0 when -address6 is set)")
	wgTcpBridge := flags.String("wg-tcp-bridge", "", "optional WireGuard-over-TCP loopback/ADB bridge endpoint (e.g. 127.0.0.1:51821)")
	emitStats := flags.Bool("emit-stats", false, "periodically emit STATS rx=<bytes> tx=<bytes> lines on the control channel")
	pipe := flags.String("config-pipe", "",
		"named pipe carrying the configuration and readiness; stdin/stdout when empty")
	blockLeaks := flags.Bool("block-leaks", true,
		"block traffic that would bypass the tunnel (non-tunnel adapters, other resolvers, IPv6, mDNS/LLMNR/NBNS)")
	strictLeakBlock := flags.Bool("strict-leak-block", true,
		"fail closed and refuse to bring up the tunnel if WFP leak protection cannot be installed")
	holdOnLoss := flags.Bool("hold-on-loss", false,
		"kill switch: when the phone stops answering, keep the tunnel's routes and filters active so nothing leaks")
	persistKillSwitch := flags.Bool("persist-killswitch", false,
		"with -hold-on-loss, persist WFP lockdown filters across process crashes until DISCONNECT or -clear-killswitch")
	clearKillSwitch := flags.Bool("clear-killswitch", false,
		"remove any persisted Relay kill-switch filters from Windows Filtering Platform and exit")
	allowLAN := flags.Bool("allow-lan", false,
		"exclusion: permit RFC1918 and link-local IPv4 LAN traffic outside the tunnel, local name lookups included (DNS stays blocked)")
	allowDiscovery := flags.Bool("allow-discovery", false,
		"exclusion: permit Relay UI UDP port 47654 discovery and roaming beacons on physical adapters")
	discoveryApp := flags.String("discovery-app", "",
		"optional path to Relay.App.exe used with -allow-discovery")
	blockUDP := flags.Bool("block-udp", false,
		"refuse UDP inside the tunnel except lookups, for a VPN on the phone that does not carry it")
	excludeCIDRs := flags.String("exclude-cidrs", "",
		"exclusion: comma-separated CIDR prefixes allowed to bypass the tunnel (non-DNS only)")
	keepFor := flags.String("keep-permission", "",
		"account to leave the tunnel service for, so that it is not asked again")
	if err := flags.Parse(args); err != nil {
		return runConfig{}, err
	}

	parsedCIDRs, err := parsePrefixExclusions(*excludeCIDRs)
	if err != nil {
		return runConfig{}, err
	}
	var validatedBridge string
	if strings.TrimSpace(*wgTcpBridge) != "" {
		validatedBridge, err = tcpbridge.ValidateAddr(*wgTcpBridge)
		if err != nil {
			return runConfig{}, err
		}
	}

	return runConfig{
		name:              *name,
		address:           *address,
		address6:          *address6,
		dns:               *dns,
		dns6:              *dns6,
		routes:            *routes,
		routes6:           *routes6,
		wgTcpBridge:       validatedBridge,
		emitStats:         *emitStats,
		pipe:              *pipe,
		blockLeaks:        *blockLeaks,
		strictLeakBlock:   *strictLeakBlock,
		holdOnLoss:        *holdOnLoss,
		persistKillSwitch: *persistKillSwitch,
		allowLAN:          *allowLAN,
		allowDiscovery:    *allowDiscovery,
		discoveryApp:      *discoveryApp,
		excludePrefixes:   parsedCIDRs,
		clearKillSwitch:   *clearKillSwitch,
		keepFor:           *keepFor,
		blockUDP:          *blockUDP,
	}, nil
}

func run(cfg runConfig) error {
	channel, err := openChannel(cfg.pipe)
	if err != nil {
		return err
	}
	defer channel.Close()
	return runOn(cfg, channel)
}

// runOn is [run] on a channel that is open already.
func runOn(cfg runConfig, channel io.ReadWriter) (failure error) {
	reader := bufio.NewReader(channel)
	config, parentGone, err := readConfig(reader)
	if err != nil {
		return err
	}
	if parentGone && cfg.pipe != "" {
		// By hand, the end of stdin ends the configuration. The app ends it with a
		// line, so this is Cancel, and what was read may be half of one.
		return errHungUp
	}
	if cfg.peerNearby {
		if err := peersNearby(config); err != nil {
			return err
		}
	}

	prefix, err := netip.ParsePrefix(cfg.address)
	if err != nil {
		return fmt.Errorf("address %q: %w", cfg.address, err)
	}
	parsedRoutes, err := parsePrefixes(cfg.routes)
	if err != nil {
		return err
	}
	var tunnelRoutes []netip.Prefix
	var routesFromRoutes6 []netip.Prefix
	for _, r := range parsedRoutes {
		if r.Addr().Is4() {
			tunnelRoutes = append(tunnelRoutes, r)
		} else {
			routesFromRoutes6 = append(routesFromRoutes6, r)
		}
	}
	if len(tunnelRoutes) == 0 {
		return errors.New("no IPv4 routes to install — the tunnel would carry nothing")
	}

	var prefix6 netip.Prefix
	var routes6 []netip.Prefix
	hasIPv6 := strings.TrimSpace(cfg.address6) != ""
	if hasIPv6 {
		prefix6, err = netip.ParsePrefix(strings.TrimSpace(cfg.address6))
		if err != nil {
			return fmt.Errorf("address6 %q: %w", cfg.address6, err)
		}
		r6 := strings.TrimSpace(cfg.routes6)
		if r6 != "" {
			parsed6, err := parsePrefixes(r6)
			if err != nil {
				return err
			}
			for _, r := range parsed6 {
				if r.Addr().Is6() {
					routes6 = append(routes6, r)
				}
			}
		} else if len(routesFromRoutes6) > 0 {
			routes6 = routesFromRoutes6
		}
		if len(routes6) == 0 {
			routes6 = []netip.Prefix{netip.MustParsePrefix("::/0")}
		}
	}

	var resolvers []netip.Addr
	if cfg.dns != "" {
		server, err := netip.ParseAddr(cfg.dns)
		if err != nil {
			return fmt.Errorf("dns %q: %w", cfg.dns, err)
		}
		resolvers = append(resolvers, server)
	}
	if cfg.dns6 != "" {
		server6, err := netip.ParseAddr(cfg.dns6)
		if err != nil {
			return fmt.Errorf("dns6 %q: %w", cfg.dns6, err)
		}
		resolvers = append(resolvers, server6)
	}

	tunnelRoutes, routes6 = withResolverRoutes(tunnelRoutes, routes6, resolvers)

	var bridge *tcpbridge.Client
	if strings.TrimSpace(cfg.wgTcpBridge) != "" {
		b, err := tcpbridge.Dial(strings.TrimSpace(cfg.wgTcpBridge))
		if err != nil {
			return err
		}
		bridge = b
		defer bridge.Close()
		config = replaceIpcEndpoint(config, bridge.LocalEndpoint())
		fmt.Fprintf(os.Stderr, "WireGuard-over-TCP bridge active via %s -> %s\n", bridge.LocalEndpoint(), cfg.wgTcpBridge)
	}

	// Always the same identity, or Windows takes every connection for a network it
	// has never seen: "Relay 9", asked about and probed from scratch (#204).
	adapter, err := createAdapter(func() (tun.Device, error) {
		return tun.CreateTUNWithRequestedGUID(cfg.name, adapterGUID(cfg.name), mtu)
	})
	if err != nil {
		return fmt.Errorf("could not create the %q adapter (Administrator required): %w", cfg.name, err)
	}
	defer adapter.Close()

	native, ok := adapter.(*tun.NativeTun)
	if !ok {
		return errors.New("the adapter is not a WinTun device")
	}
	luid := winipcfg.LUID(native.LUID())

	// Install blanket WFP leak protection IMMEDIATELY once the WinTun LUID exists,
	// before assigning IPs/routes or bringing WireGuard up, so no packet or DNS
	// query can race out physical NICs during interface bring-up.
	persistent := cfg.blockLeaks && cfg.holdOnLoss && cfg.persistKillSwitch
	var stopWfp func() error
	disarmOnExit := true
	defer func() {
		if stopWfp != nil && (!persistent || disarmOnExit) {
			if err := stopWfp(); err != nil {
				failure = errors.Join(failure, fmt.Errorf("%w: %w", errFiltersLeft, err))
			}
		}
	}()

	if cfg.blockLeaks {
		stop, err := enableLeakProtection(leakOptions{
			tunLUID:         uint64(luid),
			resolvers:       resolvers,
			ipv6Tunnel:      hasIPv6,
			allowLAN:        cfg.allowLAN,
			allowDiscovery:  cfg.allowDiscovery,
			discoveryApp:    cfg.discoveryApp,
			excludePrefixes: cfg.excludePrefixes,
			persistent:      persistent,
			blockUDP:        cfg.blockUDP,
		})
		if err != nil {
			fmt.Fprintf(os.Stderr, "leak protection unavailable: %v\n", err)
			if _, werr := fmt.Fprintln(channel, leakProtectionFailedLine); werr != nil {
				return fmt.Errorf("reporting that leak protection is unavailable: %w", werr)
			}
			if cfg.strictLeakBlock {
				return fmt.Errorf("refusing to start without WFP leak protection: %w", err)
			}
		} else {
			stopWfp = stop
			if hasIPv6 {
				fmt.Fprintln(os.Stderr, "leak protection on: non-tunnel traffic blocked, DNS pinned to tunnel, off-tunnel IPv6 refused")
			} else {
				fmt.Fprintln(os.Stderr, "leak protection on: non-tunnel traffic blocked, DNS pinned to tunnel, IPv6 refused")
			}
		}
	}

	// A lockdown an earlier crash left behind only permits an adapter that is
	// gone. Unless it is cleared this tunnel handshakes and carries nothing, and
	// the app would be told that nothing is left to clear. After the new filters
	// and not before, or the machine is open in between. New persistent ones have
	// already replaced it.
	if stopWfp == nil || !persistent {
		if err := clearEarlierLockdown(clearPersistentKillSwitch, channel); err != nil {
			return err
		}
	}

	// Cut pre-existing foreign IPv4 TCP connections right away (before waiting
	// up to 20s for handshake) so long-lived flows don't keep leaking out the
	// physical NIC during bring-up. Existing UDP/QUIC and IPv6 sockets are
	// simultaneously blocked via BFE ALE reauthorization above.
	resetEarlier := func() {
		allowLAN := cfg.allowLAN || !cfg.blockLeaks
		if closed := resetForeignConnections(prefix.Addr(), peerEndpointAddr(config), cfg.excludePrefixes, allowLAN); closed > 0 {
			fmt.Fprintf(os.Stderr, "closed %d connection(s) that predated the tunnel\n", closed)
		}
	}
	if cfg.blockLeaks {
		resetEarlier()
	}

	dev := device.NewDevice(adapter, newResilientBind(),
		device.NewLogger(device.LogLevelError, "relaywg-client: "))
	defer dev.Close()

	if err := dev.IpcSet(config); err != nil {
		return fmt.Errorf("the configuration was rejected: %w", err)
	}
	if err := dev.Up(); err != nil {
		return fmt.Errorf("the tunnel did not come up: %w", err)
	}

	local, err := localNetworks(luid)
	if err != nil {
		return err
	}
	if err := configureAdapter(luid, prefix, cfg.dns, tunnelRoutesAround(tunnelRoutes, cfg.excludePrefixes, local, netip.IPv4Unspecified())); err != nil {
		return err
	}
	if hasIPv6 {
		if err := configureAdapter6(luid, prefix6, cfg.dns6, tunnelRoutesAround(routes6, cfg.excludePrefixes, local, netip.IPv6Unspecified())); err != nil {
			return err
		}
	}

	fmt.Fprintf(os.Stderr, "tunnel up on %s via %q\n", prefix, cfg.name)

	// Listened to from here on, so that Cancel does not have to wait for a phone
	// that is not answering. With the configuration read to its end there is
	// nobody to listen to, and a nil channel never says anything.
	var commands chan string
	if !parentGone {
		commands = make(chan string)
		go readCommands(reader, commands)
	}

	peerKey := peerPublicKey(config)
	follow := func(line string) bool {
		endpoint, ok := strings.CutPrefix(line, endpointPrefix)
		if !ok {
			return false
		}
		endpoint = strings.TrimSpace(endpoint)
		if cfg.peerNearby && !nearby(endpoint) {
			fmt.Fprintf(os.Stderr, "not following the peer to %q: not a local network\n", endpoint)
			return false
		}
		if err := roam(dev, peerKey, endpoint); err != nil {
			fmt.Fprintf(os.Stderr, "could not follow the peer to %q: %v\n", endpoint, err)
			return false
		}
		fmt.Fprintf(os.Stderr, "the peer moved to %s\n", endpoint)
		return true
	}

	answered, hungUp := waitForHandshake(dev, handshakeTimeout, commands, follow)
	if hungUp {
		return errHungUp
	}
	if !answered {
		fmt.Fprintln(os.Stderr, "no handshake: the peer never answered")
		io.WriteString(channel, noHandshakeLine+"\n")
		return errors.New("the peer never completed a handshake")
	}

	if !cfg.blockLeaks {
		// Nothing is being protected, so nothing is cut for a tunnel that might
		// never have come up, and the LAN is left alone.
		resetEarlier()
	}

	if _, err := io.WriteString(channel, "READY\n"); err != nil {
		return fmt.Errorf("reporting readiness: %w", err)
	}

	// Once READY is sent under persistent kill-switch mode, abnormal crashes or
	// unexpected pipe loss must leave persistent BFE lockdown filters intact
	// until an explicit DISCONNECT command or -clear-killswitch runs.
	if persistent {
		disarmOnExit = false
	}

	phone := openPhoneLine(prefix.Addr(), func() {
		if err := forgetNames(luid); err != nil {
			fmt.Fprintf(os.Stderr, "browsers were not told that the network changed: %v\n", err)
		}
		io.WriteString(channel, networkChangedLine+"\n")
	})
	// Before the device closes, and only heard while the phone is still there.
	defer phone.Leave()
	gone := watchPeer(dev, phone, cfg.holdOnLoss, func(line string) {
		fmt.Fprintln(os.Stderr, strings.ToLower(line))
		io.WriteString(channel, line+"\n")
	})

	stopBg := make(chan struct{})
	defer close(stopBg)

	if cfg.emitStats {
		go emitTunnelStats(dev, channel, stopBg)
	}

	intentionalStop := waitForShutdown(commands, gone, func(line string) {
		if follow(line) {
			phone.Speak()
		}
	})

	if intentionalStop {
		disarmOnExit = true
	}

	fmt.Fprintln(os.Stderr, "tearing down")
	return nil
}

// roam re-points the tunnel at the peer's new address without rebuilding it.
func roam(dev *device.Device, peerKey, endpoint string) error {
	if peerKey == "" {
		return errors.New("the configuration named no peer to move")
	}
	if _, err := netip.ParseAddrPort(endpoint); err != nil {
		return fmt.Errorf("not an address and port: %w", err)
	}
	if err := dev.IpcSet(fmt.Sprintf(
		"public_key=%s\nupdate_only=true\nendpoint=%s\n", peerKey, endpoint)); err != nil {
		return err
	}
	// Say so at once. Whatever the phone still sends from its old address would lead
	// this tunnel back there, and it goes on until it hears from the PC at the new one.
	var key device.NoisePublicKey
	if key.FromHex(peerKey) == nil {
		if peer := dev.LookupPeer(key); peer != nil {
			peer.SendKeepalive()
		}
	}
	return nil
}

// peerPublicKey returns the peer's key from an IPC configuration.
func peerPublicKey(config string) string {
	for _, line := range strings.Split(config, "\n") {
		if key, ok := strings.CutPrefix(strings.TrimSpace(line), "public_key="); ok {
			return key
		}
	}
	return ""
}

// peerEndpointAddr extracts the literal endpoint IP from an IPC configuration,
// returning an invalid Addr if none is present or malformed.
func peerEndpointAddr(config string) netip.Addr {
	for _, line := range strings.Split(config, "\n") {
		if ep, ok := strings.CutPrefix(strings.TrimSpace(line), "endpoint="); ok {
			if ap, err := netip.ParseAddrPort(strings.TrimSpace(ep)); err == nil {
				return ap.Addr()
			}
		}
	}
	return netip.Addr{}
}

// waitForHandshake reports whether the peer answered within [within], and stops
// waiting when the app hangs up. A phone that goes over to its helper meanwhile listens at
// another port from then on, and gets the time once more there.
func waitForHandshake(dev *device.Device, within time.Duration, commands <-chan string, follow func(line string) bool) (answered, hungUp bool) {
	deadline := time.Now().Add(within)
	moved := false
	for {
		if lastHandshakeUnix(dev) > 0 {
			return true, false
		}
		if time.Now().After(deadline) {
			return false, false
		}
		select {
		case line, open := <-commands:
			if !open || line == disconnectCommand {
				return false, true
			}
			if follow(line) && !moved {
				moved = true // Once, or a phone that goes to and fro would hold this for good.
				deadline = time.Now().Add(within)
			}
		case <-time.After(handshakePoll):
		}
	}
}

// watchPeer says when the phone stops answering and when it is back. The channel closes
// once it counts as gone, which with the kill switch on (hold) it never does.
//
// A phone that answers on the line is found out in seconds. For an older one there is only
// the age of its last handshake.
func watchPeer(dev *device.Device, phone *phoneline.PC, hold bool, say func(line string)) <-chan struct{} {
	gone := make(chan struct{})
	go func() {
		var pulse phoneline.Pulse
		var stoppedAt int64
		lost, stopped := false, phone.Stopped()
		for beat := time.NewTicker(phoneline.Beat); ; {
			select {
			case <-stopped:
				if !hold {
					say(peerStoppedLine)
					close(gone)
					return
				}
				stopped, stoppedAt = nil, time.Now().Unix()
			case <-beat.C:
			}
			last := lastHandshakeUnix(dev)
			silent, ask := pulse.Take(peerBytes(dev))
			// The age of a handshake goes by the clock, and a PC that slept for three
			// minutes would end a session that only had to be spoken to again.
			stale := false
			if !phone.Answers() {
				silent, ask = 0, false
				stale = peerIsStale(last, time.Now(), handshakeStale)
			}
			if ask {
				phone.Speak()
			}
			if !hold && (stale || silent >= phoneline.GoneAfter) {
				fmt.Fprintln(os.Stderr, "the peer stopped answering; tearing down")
				close(gone)
				return
			}
			if now := stale || silent >= phoneline.QuietAfter || (stoppedAt != 0 && last <= stoppedAt); now != lost {
				lost = now
				if lost {
					say(peerLostLine)
				} else {
					say(peerBackLine)
				}
			}
		}
	}()
	return gone
}

// peerIsStale is the rule for a phone that does not answer on the line.
func peerIsStale(lastHandshake int64, now time.Time, stale time.Duration) bool {
	if lastHandshake == 0 {
		return false
	}
	return now.Sub(time.Unix(lastHandshake, 0)) > stale
}

// peerBytes is what WireGuard has let in from the peer and sent to it.
func peerBytes(dev *device.Device) (rx, tx int64) {
	status, err := dev.IpcGet()
	if err != nil {
		return 0, 0
	}
	for _, line := range strings.Split(status, "\n") {
		if v, ok := strings.CutPrefix(strings.TrimSpace(line), "rx_bytes="); ok {
			if n, err := strconv.ParseInt(v, 10, 64); err == nil {
				rx += n
			}
		} else if v, ok := strings.CutPrefix(strings.TrimSpace(line), "tx_bytes="); ok {
			if n, err := strconv.ParseInt(v, 10, 64); err == nil {
				tx += n
			}
		}
	}
	return rx, tx
}

func lastHandshakeUnix(dev *device.Device) int64 {
	status, err := dev.IpcGet()
	if err != nil {
		return 0
	}
	for _, line := range strings.Split(status, "\n") {
		value, ok := strings.CutPrefix(strings.TrimSpace(line), "last_handshake_time_sec=")
		if !ok {
			continue
		}
		seconds, err := strconv.ParseInt(value, 10, 64)
		if err != nil {
			return 0
		}
		return seconds
	}
	return 0
}

func adapterGUID(name string) *windows.GUID {
	sum := sha256.Sum256([]byte("Relay adapter " + name))
	return &windows.GUID{
		Data1: binary.LittleEndian.Uint32(sum[0:]),
		Data2: binary.LittleEndian.Uint16(sum[4:]),
		Data3: binary.LittleEndian.Uint16(sum[6:]),
		Data4: [8]byte(sum[8:16]),
	}
}

func configureAdapter(luid winipcfg.LUID, prefix netip.Prefix, dns string, routes []*winipcfg.RouteData) error {
	if err := luid.SetIPAddressesForFamily(windows.AF_INET, []netip.Prefix{prefix}); err != nil {
		return fmt.Errorf("setting %s on the adapter: %w", prefix, err)
	}

	iface, err := luid.IPInterface(windows.AF_INET)
	if err != nil {
		return fmt.Errorf("reading the adapter's IP settings: %w", err)
	}
	iface.NLMTU = mtu
	iface.UseAutomaticMetric = false
	iface.Metric = routeMetric
	iface.RouterDiscoveryBehavior = winipcfg.RouterDiscoveryDisabled
	iface.DadTransmits = 0
	if err := iface.Set(); err != nil {
		return fmt.Errorf("applying the adapter's IP settings: %w", err)
	}

	if dns != "" {
		server, err := netip.ParseAddr(dns)
		if err != nil {
			return fmt.Errorf("dns %q: %w", dns, err)
		}
		if err := luid.SetDNS(windows.AF_INET, []netip.Addr{server}, nil); err != nil {
			return fmt.Errorf("setting DNS: %w", err)
		}
	}

	if err := luid.SetRoutesForFamily(windows.AF_INET, routes); err != nil {
		return fmt.Errorf("setting routes: %w", err)
	}
	return nil
}

func configureAdapter6(luid winipcfg.LUID, prefix netip.Prefix, dns string, routes []*winipcfg.RouteData) error {
	if err := luid.SetIPAddressesForFamily(windows.AF_INET6, []netip.Prefix{prefix}); err != nil {
		return fmt.Errorf("setting IPv6 %s on the adapter: %w", prefix, err)
	}

	iface, err := luid.IPInterface(windows.AF_INET6)
	if err != nil {
		return fmt.Errorf("reading the adapter's IPv6 settings: %w", err)
	}
	iface.NLMTU = mtu
	iface.UseAutomaticMetric = false
	iface.Metric = routeMetric
	iface.RouterDiscoveryBehavior = winipcfg.RouterDiscoveryDisabled
	iface.DadTransmits = 0
	if err := iface.Set(); err != nil {
		return fmt.Errorf("applying the adapter's IPv6 settings: %w", err)
	}

	if dns != "" {
		server, err := netip.ParseAddr(dns)
		if err != nil {
			return fmt.Errorf("dns6 %q: %w", dns, err)
		}
		if err := luid.SetDNS(windows.AF_INET6, []netip.Addr{server}, nil); err != nil {
			return fmt.Errorf("setting IPv6 DNS: %w", err)
		}
	}

	if err := luid.SetRoutesForFamily(windows.AF_INET6, routes); err != nil {
		return fmt.Errorf("setting IPv6 routes: %w", err)
	}
	return nil
}

func emitTunnelStats(dev *device.Device, channel io.Writer, done <-chan struct{}) {
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-done:
			return
		case <-ticker.C:
			rx, tx := peerBytes(dev)
			if _, err := fmt.Fprintf(channel, "STATS rx=%d tx=%d\n", rx, tx); err != nil {
				return
			}
		}
	}
}

// errNoFilterEngine is Windows' filtering service not answering at all.
var errNoFilterEngine = errors.New("the Windows filter engine is not available")

// errFiltersLeft is a kill switch that may still be in Windows. The app learns it
// from the exit code and keeps the marker that makes it try again
// (WgTunnelSession.FiltersLeftExitCode).
var errFiltersLeft = errors.New("the kill switch could not be removed")

const exitFiltersLeft = 3

// errHungUp is Cancel: the app closed its pipe before READY.
var errHungUp = errors.New("the app hung up before the tunnel was ready")

// exitCleanFailure is every failure that left nothing of this process in Windows. It is
// not 1, because a killed process exits with that, and it took no filters down
// (WgTunnelSession.CleanFailureExitCode).
const exitCleanFailure = 4

// clearEarlierLockdown removes what an earlier session left, or tells the app that
// nobody could look, so that it does not forget about it.
func clearEarlierLockdown(clear func() error, app io.Writer) error {
	err := clear()
	if errors.Is(err, errNoFilterEngine) {
		// Then no filter is in force either, and the tunnel can go on.
		fmt.Fprintf(os.Stderr, "could not look for an earlier kill switch: %v\n", err)
		if _, err := io.WriteString(app, lockdownUncheckedLine+"\n"); err != nil {
			return fmt.Errorf("reporting an unchecked kill switch: %w", err)
		}
		return nil
	}
	if err != nil {
		return fmt.Errorf("clearing an earlier kill switch: %w: %w", errFiltersLeft, err)
	}
	return nil
}

// withResolverRoutes adds a host route for each resolver. Without it an excluded
// prefix that contains the resolver sends its queries to the physical adapter,
// where port 53 is always blocked, and no name resolves.
func withResolverRoutes(routes4, routes6 []netip.Prefix, resolvers []netip.Addr) ([]netip.Prefix, []netip.Prefix) {
	for _, resolver := range resolvers {
		host := netip.PrefixFrom(resolver, resolver.BitLen())
		switch {
		case resolver.Is4() && !slices.Contains(routes4, host):
			routes4 = append(routes4, host)
		case resolver.Is6() && len(routes6) > 0 && !slices.Contains(routes6, host):
			routes6 = append(routes6, host)
		}
	}
	return routes4, routes6
}

func parsePrefixes(list string) ([]netip.Prefix, error) {
	parsed := []netip.Prefix{}
	for _, item := range strings.Split(list, ",") {
		item = strings.TrimSpace(item)
		if item == "" {
			continue
		}
		prefix, err := netip.ParsePrefix(item)
		if err != nil {
			return nil, fmt.Errorf("route %q: %w", item, err)
		}
		parsed = append(parsed, prefix)
	}
	if len(parsed) == 0 {
		return nil, errors.New("no routes to install — the tunnel would carry nothing")
	}
	return parsed, nil
}

func openChannel(pipe string) (io.ReadWriteCloser, error) {
	if pipe == "" {
		return stdioChannel{}, nil
	}
	path := `\\.\pipe\` + pipe
	name, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return nil, fmt.Errorf("opening %s: %w", path, err)
	}
	// Overlapped, because Windows runs one operation at a time on a handle that
	// is not: the read that waits for a command would hold back every PEER-LOST
	// and STATS line until the app happened to say something.
	handle, err := windows.CreateFile(name, windows.GENERIC_READ|windows.GENERIC_WRITE,
		0, nil, windows.OPEN_EXISTING,
		// Whoever made the pipe may learn who this is, and may not act in its name.
		windows.FILE_FLAG_OVERLAPPED|windows.SECURITY_SQOS_PRESENT|windows.SECURITY_IDENTIFICATION, 0)
	if err != nil {
		return nil, fmt.Errorf("opening %s: %w", path, err)
	}
	return os.NewFile(uintptr(handle), path), nil
}

type stdioChannel struct{}

func (stdioChannel) Read(p []byte) (int, error)  { return os.Stdin.Read(p) }
func (stdioChannel) Write(p []byte) (int, error) { return os.Stdout.Write(p) }
func (stdioChannel) Close() error                { return nil }

func readConfig(stdin *bufio.Reader) (config string, parentGone bool, err error) {
	var builder strings.Builder
	for {
		line, readErr := stdin.ReadString('\n')
		trimmed := strings.TrimRight(line, "\r\n")
		if trimmed == configTerminator {
			break
		}
		if trimmed != "" {
			builder.WriteString(trimmed)
			builder.WriteByte('\n')
		}
		if readErr != nil {
			if !errors.Is(readErr, io.EOF) {
				return "", true, fmt.Errorf("reading the configuration: %w", readErr)
			}
			parentGone = true
			break
		}
	}
	if builder.Len() == 0 {
		return "", parentGone, errors.New("no configuration on stdin")
	}
	return builder.String(), parentGone, nil
}

// readCommands passes on what the app says, and closes [commands] when it hangs up.
func readCommands(channel *bufio.Reader, commands chan<- string) {
	defer close(commands)
	scanner := bufio.NewScanner(channel)
	for scanner.Scan() {
		commands <- strings.TrimSpace(scanner.Text())
	}
}

// waitForShutdown returns true if the shutdown was requested intentionally
// (explicit DISCONNECT command, console interrupt, or normal non-hold peer loss),
// and false if the parent pipe broke unexpectedly (crash/kill).
func waitForShutdown(
	commands <-chan string,
	peerGone <-chan struct{},
	onLine func(string),
) bool {
	signals := make(chan os.Signal, 1)
	signal.Notify(signals, os.Interrupt, syscall.SIGTERM)

	for {
		select {
		case <-signals:
			return true
		case <-peerGone:
			return true
		case line, open := <-commands:
			if !open {
				return false
			}
			if line == disconnectCommand {
				return true
			}
			onLine(line)
		}
	}
}

func replaceIpcEndpoint(ipcConfig, newEndpoint string) string {
	var out strings.Builder
	replaced := false
	for _, line := range strings.Split(ipcConfig, "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" {
			continue
		}
		if strings.HasPrefix(trimmed, "endpoint=") {
			out.WriteString("endpoint=")
			out.WriteString(newEndpoint)
			out.WriteByte('\n')
			replaced = true
		} else {
			out.WriteString(trimmed)
			out.WriteByte('\n')
		}
	}
	if !replaced {
		out.WriteString("endpoint=")
		out.WriteString(newEndpoint)
		out.WriteByte('\n')
	}
	return out.String()
}

// createAdapter tries a second time. WinTun gives Windows fifteen seconds to bring a new
// adapter up. Just after a tunnel that was killed, Windows is still removing the adapter
// it left, and that can take longer: the first connection after a crash then failed, and
// the next one worked. Being refused is not that, and would only be refused again.
func createAdapter(create func() (tun.Device, error)) (tun.Device, error) {
	adapter, err := create()
	if err == nil || errors.Is(err, windows.ERROR_ACCESS_DENIED) {
		return adapter, err
	}
	fmt.Fprintf(os.Stderr, "the adapter did not come up, trying once more: %v\n", err)
	return create()
}
