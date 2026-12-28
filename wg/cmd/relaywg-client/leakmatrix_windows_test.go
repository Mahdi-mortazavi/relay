package main

import (
	"bufio"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"testing"
	"time"
	"unicode/utf16"

	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/tun"
	"golang.zx2c4.com/wireguard/tun/netstack"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

// What leak protection actually blocks, measured rather than reasoned about.
//
// Every probe runs twice -- once without filters, once with the filters live --
// and the assertion is on the transition so unreachable baseline targets report
// NOT MEASURED rather than false greens.
//
// With blanket non-tunnel blocking and LUID-pinned DNS active:
//
//	must keep working   loopback v4 and v6, link-local to self
//	must stop working   DNS to other resolvers, unpinned DNS to 1.1.1.1 over the
//	                    physical NIC, non-53 UDP/TCP outside the tunnel (including
//	                    DoH/443 and NTP; the mDNS block is asserted on the installed
//	                    filters), and IPv6 off-host
func TestLeakProtectionBlocksWhatItShouldAndNothingElse(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}

	const tunnelResolver = "1.1.1.1"
	const otherResolver = "9.9.9.9"
	const externalProbe = "1.1.1.1"

	loopback4 := listenOrSkip(t, "tcp4", "127.0.0.1:0")
	loopback6 := listenOrSkip(t, "tcp6", "[::1]:0")
	linkLocal := linkLocalListener(t)

	probes := []struct {
		what        string
		run         func() error
		mustSurvive bool
	}{
		{"loopback IPv4", func() error { return dialTCP(loopback4) }, true},
		{"loopback IPv6", func() error { return dialTCP(loopback6) }, true},
		// This machine's own LAN address is not probed: WFP classifies it as
		// loopback, so it says nothing about the physical NIC.
		// Off-tunnel query to 1.1.1.1:53 MUST fail when not routed via WinTun LUID.
		{"unpinned DNS via physical NIC (UDP)", func() error { return resolve(tunnelResolver + ":53") }, false},
		{"DNS to another resolver (UDP)", func() error { return resolve(otherResolver + ":53") }, false},
		{"DNS to another resolver (TCP)", func() error { return dialTCP(otherResolver + ":53") }, false},
		{"non-tunnel DoH/TCP transport (443)", func() error { return dialTCP(externalProbe + ":443") }, false},
		// NTP, because it is non-DNS UDP that answers: only a reply can show a block.
		{"non-tunnel UDP transport (NTP 123)", func() error { return askNTP("162.159.200.1:123") }, false},
		{"IPv6 off the machine", func() error { return resolve("[2606:4700:4700::1111]:53") }, false},
		// WFP classifies traffic to local link-local addresses as loopback.
		{"IPv6 to this machine", func() error { return dialTCP(linkLocal) }, true},
	}

	before := make([]error, len(probes))
	for i, probe := range probes {
		before[i] = probe.run()
		t.Logf("baseline   %-36s %s", probe.what, outcome(before[i]))
	}

	stop := startProtectedTunnel(t, "RelayTestMatrix", tunnelResolver)
	defer stop()

	for i, probe := range probes {
		after := probe.run()
		t.Logf("protected  %-36s %s", probe.what, outcome(after))

		if before[i] != nil {
			t.Logf("           %-36s NOT MEASURED: unreachable at baseline", probe.what)
			continue
		}

		switch {
		case probe.mustSurvive && after != nil:
			t.Errorf("%s worked before leak protection and not after (%v).", probe.what, after)
		case !probe.mustSurvive && after == nil:
			t.Errorf("%s bypassed leak protection and still succeeded.", probe.what)
		}
	}
}

// A UDP send with no reply cannot show a block: the filter drops the datagram
// silently and Write still returns nil. So mDNS is asserted on the installed
// filters; the blanket UDP block is also measured on traffic by the NTP probe above.
func TestLeakProtectionInstallsUDPBlocks(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}

	stop := startProtectedTunnel(t, "RelayTestFilters", "1.1.1.1")
	defer stop()

	dumped := installedFilters(t)
	for _, name := range []string{"Relay: block mDNS", "Relay: block all non-tunnel traffic"} {
		if !strings.Contains(dumped, name) {
			t.Errorf("filter %q is not installed while leak protection is on", name)
		}
	}
}

// installedFilters is every WFP filter on the machine, as netsh describes them.
func installedFilters(t *testing.T) string {
	t.Helper()
	dump := filepath.Join(t.TempDir(), "filters.xml")
	if out, err := exec.Command("netsh", "wfp", "show", "filters", "file="+dump).CombinedOutput(); err != nil {
		t.Fatalf("cannot dump WFP filters: %v: %s", err, out)
	}
	raw, err := os.ReadFile(dump)
	if err != nil {
		t.Fatalf("reading filter dump: %v", err)
	}
	dumped := string(raw)
	if len(raw) >= 2 && raw[0] == 0xFF && raw[1] == 0xFE {
		// netsh writes UTF-16 on some builds.
		u := make([]uint16, 0, len(raw)/2)
		for i := 2; i+1 < len(raw); i += 2 {
			u = append(u, uint16(raw[i])|uint16(raw[i+1])<<8)
		}
		dumped = string(utf16.Decode(u))
	}
	return dumped
}

func TestLeakProtectionExclusionAllowsCIDRButStillBlocksDNS(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}

	// A remote host: this machine's own addresses are loopback to WFP and pass
	// whatever the exclusion says, so they cannot tell the two cases apart.
	const excluded = "9.9.9.9"
	err := dialTCP(excluded + ":443")
	// The test before this one killed its client, and Windows takes a dead client's filters
	// away a moment after it. Only a filter gives this error; one that stays still fails.
	for end := time.Now().Add(10 * time.Second); errors.Is(err, windows.WSAEACCES) && time.Now().Before(end); {
		time.Sleep(100 * time.Millisecond)
		err = dialTCP(excluded + ":443")
	}
	if err != nil {
		t.Skipf("%s:443 unreachable at baseline: %v", excluded, err)
	}
	// Without these the DNS assertions below would pass on a dead network.
	if err := dialTCP(excluded + ":53"); err != nil {
		t.Skipf("%s:53 (TCP) unreachable at baseline: %v", excluded, err)
	}
	if err := resolve(excluded + ":53"); err != nil {
		t.Skipf("%s:53 (UDP) unreachable at baseline: %v", excluded, err)
	}
	if err := dialTCP(excluded + ":853"); err != nil {
		t.Skipf("%s:853 unreachable at baseline: %v", excluded, err)
	}

	stop := startProtectedTunnel(t, "RelayTestExcl", "1.1.1.1", "-exclude-cidrs", excluded+"/32")
	defer stop()

	if err := dialTCP(excluded + ":443"); err != nil {
		t.Errorf("excluded CIDR %s/32 failed to connect: %v", excluded, err)
	}
	if err := resolve(excluded + ":53"); err == nil {
		t.Errorf("excluded CIDR %s/32 was permitted to resolve DNS outside the tunnel", excluded)
	}
	if err := dialTCP(excluded + ":53"); err == nil {
		t.Errorf("excluded CIDR %s/32 was permitted to reach DNS over TCP outside the tunnel", excluded)
	}
	if err := dialTCP(excluded + ":853"); err == nil {
		t.Errorf("excluded CIDR %s/32 was permitted to reach DNS over TLS outside the tunnel", excluded)
	}
}

// The app passes -allow-lan unless the person blocks the local network. Runs with
// and without it against the same host, so it is the flag that opens the LAN.
func TestTheLANStaysOpenOnlyWhenAskedAndNeverForDNS(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}
	lan := lanNeighbour(t)
	lanHost, router := lan+":80", lan+":53"

	stop := startProtectedTunnel(t, "RelayTestLanShut", "1.1.1.1")
	if err := dialTCP(lanHost); err == nil {
		t.Error("the LAN was reachable without -allow-lan")
	}
	stop()

	stop = startProtectedTunnel(t, "RelayTestLanOpen", "1.1.1.1", "-allow-lan")
	defer stop()
	if err := dialTCP(lanHost); err != nil {
		t.Errorf("-allow-lan did not keep the LAN reachable: %v", err)
	}
	if err := dialTCP("1.1.1.1:443"); err == nil {
		t.Error("-allow-lan let a public address out around the tunnel")
	}
	// The likeliest DNS leak with the LAN open: the resolver the router hands out.
	if err := resolve(router); err == nil {
		t.Error("-allow-lan let DNS out to a resolver on the LAN")
	}
	if err := dialTCP(router); err == nil {
		t.Error("-allow-lan let DNS over TCP out to a resolver on the LAN")
	}
	if err := dialTCP(lan + ":853"); err == nil {
		t.Error("-allow-lan let DNS over TLS out to a resolver on the LAN")
	}
	dumped := installedFilters(t)
	if !strings.Contains(dumped, "Relay: permit LAN discovery") || !strings.Contains(dumped, "Relay: block non-tunnel DNS") {
		t.Error("the filters for local names and DNS are not both installed under -allow-lan")
	}
}

// A kill switch that a dead tunnel left stays until Relay connects again, and to do
// that Relay has to ask the phone, on a network that the same kill switch closed.
func TestRelayCanAskThePhoneThroughAClosedNetwork(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}
	phone := lanNeighbour(t)
	self, err := os.Executable() // in the place of Relay.App.exe
	if err != nil {
		t.Fatal(err)
	}
	// Windows knows a program by its long path, and the runner's temporary folder comes
	// as C:\Users\RUNNER~1. This spells it out.
	if self, err = filepath.EvalSymlinks(self); err != nil {
		t.Fatal(err)
	}
	defer startProtectedTunnel(t, "RelayTestPair", "1.1.1.1", "-allow-discovery", "-discovery-app", self)()

	// Nobody listens on either port, so what counts is who says no.
	if err := dialTCP(phone + ":47655"); errors.Is(err, windows.WSAEACCES) {
		t.Errorf("the filters stopped the pairing request of %s: %v", self, err)
	}
	if err := dialTCP(phone + ":47656"); !errors.Is(err, windows.WSAEACCES) {
		t.Errorf("another port on the closed network: %v, want it refused by the filters", err)
	}
}

// lanNeighbour puts another machine on a network of its own beside the tunnel, and
// returns its address once it answers. It is an adapter with a userspace stack
// behind it: this machine's own addresses are loopback to WFP, and the runner's
// network has nobody on it who answers.
func lanNeighbour(t *testing.T) string {
	t.Helper()
	const here, there = "192.168.213.1/24", "192.168.213.2"
	// The library looks for wintun.dll beside the program, which here is this test.
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	beside := filepath.Join(filepath.Dir(self), "wintun.dll")
	// Once this program has loaded it, Windows does not let it be written again.
	if _, err := os.Stat(beside); err != nil {
		dll, err := os.ReadFile(filepath.Join(filepath.Dir(os.Getenv("RELAYWG_CLIENT")), "wintun.dll"))
		if err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(beside, dll, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	adapter, err := tun.CreateTUN("RelayTestLan", mtu)
	if err != nil {
		t.Fatalf("a second adapter (Administrator required): %v", err)
	}
	host, stack, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr(there)}, nil, mtu)
	if err != nil {
		adapter.Close()
		t.Fatal(err)
	}
	t.Cleanup(func() { adapter.Close(); host.Close() })
	luid := winipcfg.LUID(adapter.(*tun.NativeTun).LUID())
	if err := luid.SetIPAddressesForFamily(windows.AF_INET, []netip.Prefix{netip.MustParsePrefix(here)}); err != nil {
		t.Fatal(err)
	}
	pump := func(from, to tun.Device) {
		bufs, sizes := [][]byte{make([]byte, 1<<16)}, []int{0}
		for {
			n, err := from.Read(bufs, sizes, 0)
			if err != nil {
				return
			}
			if n == 1 {
				_, _ = to.Write([][]byte{bufs[0][:sizes[0]]}, 0)
			}
		}
	}
	go pump(adapter, host)
	go pump(host, adapter)

	for _, port := range []uint16{80, 53, 853} {
		listener, err := stack.ListenTCPAddrPort(netip.AddrPortFrom(netip.MustParseAddr(there), port))
		if err != nil {
			t.Fatal(err)
		}
		go func() {
			for {
				conn, err := listener.Accept()
				if err != nil {
					return
				}
				conn.Close()
			}
		}()
	}
	resolver, err := stack.ListenUDPAddrPort(netip.AddrPortFrom(netip.MustParseAddr(there), 53))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		buf := make([]byte, 512)
		for {
			n, from, err := resolver.ReadFrom(buf)
			if err != nil {
				return
			}
			_, _ = resolver.WriteTo(buf[:n], from)
		}
	}()

	for deadline := time.Now().Add(20 * time.Second); ; time.Sleep(500 * time.Millisecond) {
		err := errors.Join(dialTCP(there+":80"), dialTCP(there+":53"), dialTCP(there+":853"), resolve(there+":53"))
		if err == nil {
			return there
		}
		if time.Now().After(deadline) {
			t.Fatalf("the neighbour never answered with no filters in the way: %v", err)
		}
	}
}

// startProtectedTunnel brings the client up far enough that its filters are
// live, and returns a function that tears it down.
func startProtectedTunnel(t *testing.T, adapter, resolver string, extraArgs ...string) func() {
	t.Helper()

	_, serverPublic := keyPair(t)
	clientPrivate, _ := keyPair(t)

	args := []string{
		"-name", adapter,
		"-address", "10.13.37.2/32",
		"-routes", "198.51.100.0/24",
		"-dns", resolver,
	}
	args = append(args, extraArgs...)

	client := exec.Command(os.Getenv("RELAYWG_CLIENT"), args...)
	stdin, err := client.StdinPipe()
	if err != nil {
		t.Fatalf("stdin: %v", err)
	}
	stderr, err := client.StderrPipe()
	if err != nil {
		t.Fatalf("stderr: %v", err)
	}
	if err := client.Start(); err != nil {
		t.Fatalf("starting the client (Administrator required): %v", err)
	}
	stop := func() {
		_ = client.Process.Kill()
		_, _ = client.Process.Wait()
		// Windows removes a dead process's filters a moment after the process is
		// gone. The next test's baseline must not be measured through them.
		for deadline := time.Now().Add(10 * time.Second); strings.Contains(installedFilters(t), "Relay: "); {
			if time.Now().After(deadline) {
				t.Error("the client's filters are still installed after it was killed")
				return
			}
			time.Sleep(100 * time.Millisecond)
		}
	}

	fmt.Fprintf(stdin,
		"private_key=%s\npublic_key=%s\nendpoint=127.0.0.1:9\nallowed_ip=0.0.0.0/0\n%s\n",
		clientPrivate, serverPublic, configTerminator)

	installed := make(chan bool, 1)
	go func() {
		scanner := bufio.NewScanner(stderr)
		for scanner.Scan() {
			line := scanner.Text()
			if strings.Contains(line, "leak protection on") {
				installed <- true
				return
			}
			if strings.Contains(line, "leak protection unavailable") {
				installed <- false
				return
			}
		}
		installed <- false
	}()

	select {
	case on := <-installed:
		if !on {
			stop()
			t.Skip("leak protection did not install here; nothing to measure")
		}
	case <-time.After(30 * time.Second):
		stop()
		t.Fatal("the client never said whether leak protection was installed")
	}
	return stop
}

func linkLocalListener(t *testing.T) string {
	t.Helper()

	interfaces, err := net.Interfaces()
	if err != nil {
		t.Skipf("cannot enumerate interfaces: %v", err)
	}
	for _, iface := range interfaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addresses, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, address := range addresses {
			ipNet, ok := address.(*net.IPNet)
			if !ok || ipNet.IP.To4() != nil || !ipNet.IP.IsLinkLocalUnicast() {
				continue
			}
			host := fmt.Sprintf("[%s%%%s]:0", ipNet.IP, iface.Name)
			listener, err := net.Listen("tcp6", host)
			if err != nil {
				continue
			}
			t.Cleanup(func() { listener.Close() })
			go func() {
				for {
					conn, err := listener.Accept()
					if err != nil {
						return
					}
					conn.Close()
				}
			}()
			return listener.Addr().String()
		}
	}
	t.Skip("this machine has no usable link-local IPv6 address")
	return ""
}

func listenOrSkip(t *testing.T, network, address string) string {
	t.Helper()
	listener, err := net.Listen(network, address)
	if err != nil {
		t.Skipf("cannot listen on %s %s here: %v", network, address, err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			conn.Close()
		}
	}()
	return listener.Addr().String()
}

func dialTCP(address string) error {
	conn, err := net.DialTimeout("tcp", address, 4*time.Second)
	if err != nil {
		return err
	}
	return conn.Close()
}

func resolve(address string) error {
	conn, err := net.DialTimeout("udp", address, 4*time.Second)
	if err != nil {
		return err
	}
	defer conn.Close()

	_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := conn.Write(dnsQuery); err != nil {
		return err
	}
	reply := make([]byte, 512)
	n, err := conn.Read(reply)
	if err != nil {
		return err
	}
	if n < 12 || reply[0] != dnsQuery[0] || reply[1] != dnsQuery[1] {
		return errors.New("no matching answer")
	}
	return nil
}

func askNTP(address string) error {
	conn, err := net.DialTimeout("udp", address, 4*time.Second)
	if err != nil {
		return err
	}
	defer conn.Close()

	_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
	request := make([]byte, 48)
	request[0] = 0x1b // version 3, client mode
	if _, err := conn.Write(request); err != nil {
		return err
	}
	reply := make([]byte, 48)
	n, err := conn.Read(reply)
	if err != nil {
		return err
	}
	if n < 48 || reply[0]&7 != 4 {
		return errors.New("not an NTP server reply")
	}
	return nil
}

var dnsQuery = []byte{
	0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
	0x07, 0x65, 0x78, 0x61, 0x6d, 0x70, 0x6c, 0x65,
	0x03, 0x63, 0x6f, 0x6d, 0x00, 0x00, 0x01, 0x00, 0x01,
}

func outcome(err error) string {
	if err == nil {
		return "allowed"
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return "timed out (not a filter)"
	}
	return "refused: " + err.Error()
}

func nonLoopbackAddr(t *testing.T) string {
	t.Helper()
	conn, err := net.Dial("udp4", "192.0.2.1:9")
	if err != nil {
		t.Skipf("no routable IPv4 address: %v", err)
	}
	defer conn.Close()
	return conn.LocalAddr().(*net.UDPAddr).IP.String()
}

func TestWhatLeakProtectionCosts(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}

	host := nonLoopbackAddr(t)
	destination := echoListener(t, host)

	connectBefore := medianConnectTime(t, destination)
	throughputBefore := localThroughput(t, destination)
	t.Logf("leak protection OFF  connect %v   throughput %.0f MB/s",
		connectBefore, throughputBefore)

	// Explicitly exclude the test echo host IP so WFP evaluates the filter chain
	// and permits the connection without changing non-excluded block semantics.
	stop := startProtectedTunnel(t, "RelayTestCost", "1.1.1.1", "-exclude-cidrs", host+"/32")
	defer stop()

	connectAfter := medianConnectTime(t, destination)
	throughputAfter := localThroughput(t, destination)
	t.Logf("leak protection ON   connect %v   throughput %.0f MB/s",
		connectAfter, throughputAfter)

	if connectBefore > 0 && connectAfter > 8*connectBefore {
		t.Errorf("opening a connection went from %v to %v with leak protection on.",
			connectBefore, connectAfter)
	}

	if throughputBefore > 0 && throughputAfter < throughputBefore/3 {
		t.Errorf("throughput on an established connection went from %.0f to %.0f MB/s with leak protection on.",
			throughputBefore, throughputAfter)
	}
}

func echoListener(t *testing.T, host string) string {
	t.Helper()

	listener, err := net.Listen("tcp4", host+":0")
	if err != nil {
		t.Skipf("no routable interface to measure against: %v", err)
	}
	t.Cleanup(func() { listener.Close() })

	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}()
		}
	}()
	return listener.Addr().String()
}

func medianConnectTime(t *testing.T, address string) time.Duration {
	t.Helper()

	const samples = 25
	times := make([]time.Duration, 0, samples)
	for i := 0; i < samples; i++ {
		start := time.Now()
		conn, err := net.DialTimeout("tcp", address, 5*time.Second)
		if err != nil {
			t.Fatalf("connect %d failed: %v", i, err)
		}
		times = append(times, time.Since(start))
		conn.Close()
	}
	sort.Slice(times, func(a, b int) bool { return times[a] < times[b] })
	return times[len(times)/2]
}

// The median of several, because one sample lasts about 10 ms: a single pause of
// the runner took one from 892 to 283 MB/s in code that had not changed.
func localThroughput(t *testing.T, address string) float64 {
	t.Helper()

	samples := make([]float64, 9)
	for i := range samples {
		samples[i] = throughputOnce(t, address)
	}
	sort.Float64s(samples)
	return samples[len(samples)/2]
}

func throughputOnce(t *testing.T, address string) float64 {
	t.Helper()

	const size = 8 << 20

	conn, err := net.DialTimeout("tcp", address, 5*time.Second)
	if err != nil {
		t.Fatalf("throughput connection: %v", err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(60 * time.Second))

	payload := make([]byte, 64<<10)
	start := time.Now()

	done := make(chan error, 1)
	go func() {
		_, err := io.CopyN(io.Discard, conn, size)
		done <- err
	}()
	for sent := 0; sent < size; sent += len(payload) {
		if _, err := conn.Write(payload); err != nil {
			t.Fatalf("throughput write: %v", err)
		}
	}
	if err := <-done; err != nil {
		t.Fatalf("throughput read: %v", err)
	}

	elapsed := time.Since(start).Seconds()
	if elapsed <= 0 {
		return 0
	}
	return float64(size) / elapsed / (1 << 20)
}

// Windows files a network under its adapter's identity. A new one on every
// connection is how a user came to have a network called "Relay 9" (#204).
func TestReconnectingIsTheSameNetworkToWindows(t *testing.T) {
	if os.Getenv("RELAYWG_CLIENT") == "" {
		t.Skip("RELAYWG_CLIENT is not set; CI builds the client and points this at it")
	}
	identity := func() windows.GUID {
		// Killed at once and started again at once: the old adapter may still be going.
		defer startProtectedTunnel(t, "RelayTestSame", "1.1.1.1")()
		adapter, err := net.InterfaceByName("RelayTestSame")
		if err != nil {
			t.Fatal(err)
		}
		luid, err := winipcfg.LUIDFromIndex(uint32(adapter.Index))
		if err != nil {
			t.Fatal(err)
		}
		guid, err := luid.GUID()
		if err != nil {
			t.Fatal(err)
		}
		return *guid
	}
	first, second := identity(), identity()
	if first != second || first != *adapterGUID("RelayTestSame") {
		t.Errorf("the adapter was %s and then %s", first, second)
	}
}
