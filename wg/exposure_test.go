package relaywg

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/net/icmp"
	"golang.org/x/net/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip"
)

// What the endpoint must not do for, or to, the wrong party: answer an
// encrypted question in the clear, open a port on the wrong network, keep a
// connection a person has cut off, or hand one PC what belongs to another.

func bareTun(t *testing.T) *netTun {
	t.Helper()
	device, err := newNetTun(mtu)
	if err != nil {
		t.Fatalf("newNetTun: %v", err)
	}
	t.Cleanup(func() { device.Close() })
	return device
}

// dialRecorder is an upstream that says what it was asked to reach.
type dialRecorder struct {
	dials chan string
	then  func(network, address string) (net.Conn, error)
}

func (d *dialRecorder) Dial(network, address string) (net.Conn, error) {
	d.dials <- address
	if d.then == nil {
		return nil, errors.New("refused by the test")
	}
	return d.then(network, address)
}

func udpDatagram(destination string, port uint16) []byte {
	packet := transportPacket(17, destination)
	binary.BigEndian.PutUint16(packet[20:], 40000)
	binary.BigEndian.PutUint16(packet[22:], port)
	binary.BigEndian.PutUint16(packet[24:], 8)
	return packet
}

func TestDataAfterAnEarlyDeadlineIsStillDelivered(t *testing.T) {
	const idle = time.Second
	tunSide, pc := tcpPair(t)
	remoteSide, server := tcpPair(t)
	go forward(tunSide, remoteSide, idle)

	time.Sleep(3 * idle / 10)
	if _, err := server.Write([]byte("d")); err != nil {
		t.Fatal(err)
	}
	// Past the first deadline, inside the idle window that byte opened.
	time.Sleep(85 * idle / 100)
	if _, err := pc.Write([]byte("u")); err != nil {
		t.Fatal(err)
	}
	_ = server.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := io.ReadFull(server, make([]byte, 1)); err != nil {
		t.Fatalf("a byte sent inside the idle window never arrived: %v", err)
	}
}

func tcpPair(t *testing.T) (net.Conn, net.Conn) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	a, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	b, err := ln.Accept()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { a.Close(); b.Close() })
	return a, b
}

func TestAFailedDoHQueryIsNotRepeatedInTheClear(t *testing.T) {
	plain, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer plain.Close()
	var asked atomic.Int32
	go func() {
		buf := make([]byte, 512)
		for {
			n, from, err := plain.ReadFrom(buf)
			if err != nil {
				return
			}
			asked.Add(1)
			_, _ = plain.WriteTo(buf[:n], from)
		}
	}()
	doh := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		http.Error(w, "blocked", http.StatusForbidden)
	}))
	defer doh.Close()

	device := bareTun(t)
	if err := device.dns.configure(plain.LocalAddr().String(), doh.URL, device.dial); err != nil {
		t.Fatal(err)
	}
	device.dns.cfg.client = doh.Client()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if _, err := device.dns.resolveWire(ctx, "udp", buildSimpleAQuery("example.com", 1), device.dial); err == nil {
		t.Fatal("a query the encrypted resolver refused was answered anyway")
	}
	if n := asked.Load(); n != 0 {
		t.Fatalf("the plain resolver was asked %d times", n)
	}
}

func TestATCPQuestionIsAskedOverTCP(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	answer := make([]byte, 6000) // more than the UDP path can carry
	answer[0], answer[5999] = 7, 9
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		var size [2]byte
		_, _ = io.ReadFull(c, size[:])
		_, _ = io.CopyN(io.Discard, c, int64(binary.BigEndian.Uint16(size[:])))
		_, _ = c.Write(append(binary.BigEndian.AppendUint16(nil, uint16(len(answer))), answer...))
	}()

	device := bareTun(t)
	if err := device.dns.configure(ln.Addr().String(), "", device.dial); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	got, err := device.dns.resolveWire(ctx, "tcp", buildSimpleAQuery("example.com", 1), device.dial)
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != len(answer) || got[0] != 7 || got[5999] != 9 {
		t.Fatalf("got %d bytes of a %d byte answer", len(got), len(answer))
	}
}

func TestDoHMovesToTheNewRoute(t *testing.T) {
	doh := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write(make([]byte, 12))
	}))
	doh.EnableHTTP2 = true
	doh.StartTLS()
	defer doh.Close()

	device := bareTun(t)
	first := &dialRecorder{dials: make(chan string, 8), then: net.Dial}
	second := &dialRecorder{dials: make(chan string, 8), then: net.Dial}
	device.setUpstream(first)
	if err := device.dns.configure("", doh.URL, device.dial); err != nil {
		t.Fatal(err)
	}
	// Trust the test server, in every client this configuration builds.
	build := device.dns.cfg.newClient
	device.dns.cfg.newClient = func() *http.Client {
		c := build()
		c.Transport.(*http.Transport).TLSClientConfig = &tls.Config{
			RootCAs: doh.Client().Transport.(*http.Transport).TLSClientConfig.RootCAs,
		}
		return c
	}
	device.dns.cfg.client = device.dns.cfg.newClient()

	ask := func() {
		t.Helper()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if _, err := device.dns.resolveWire(ctx, "udp", buildSimpleAQuery("example.com", 1), device.dial); err != nil {
			t.Fatal(err)
		}
	}
	ask()
	ask()
	if len(first.dials) != 1 {
		t.Fatalf("%d dials for two queries; the connection should have been reused", len(first.dials))
	}
	device.setUpstream(second)
	ask()
	if len(second.dials) != 1 {
		t.Fatal("DNS stayed on the connection opened through the old route")
	}
}

func TestAForwardListensOnOneAddressOnly(t *testing.T) {
	device := bareTun(t)
	port := freeTCPPort(t)
	for _, everywhere := range []string{"", "0.0.0.0", "::", "wlan0"} {
		if err := device.forwards.add(everywhere, port, "10.13.37.2", 80, "tcp"); err == nil {
			t.Fatalf("a forward was opened on %q", everywhere)
		}
	}
	if err := device.forwards.add("127.0.0.1", port, "10.13.37.2", 80, "tcp"); err != nil {
		t.Fatal(err)
	}
	c, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)), time.Second)
	if err != nil {
		t.Fatalf("the forward does not listen where it was told to: %v", err)
	}
	c.Close()
	if c, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.2", strconv.Itoa(port)), time.Second); err == nil {
		c.Close()
		t.Fatal("the forward also answers on an address it was not given")
	}

	device.forwards.closeAll()
	if err := device.forwards.add("127.0.0.1", port, "10.13.37.2", 80, "tcp"); err == nil {
		t.Fatal("a stopped endpoint opened a port")
	}
}

func TestRemovingAForwardCutsWhoeverIsConnected(t *testing.T) {
	serverPriv, serverPub := keyPair(t)
	clientPriv, clientPub := keyPair(t)
	port := freeUDPPort(t)
	endpoint, err := Start(fmt.Sprintf(
		"private_key=%s\nlisten_port=%d\npublic_key=%s\nallowed_ip=10.13.37.2/32\n", serverPriv, port, clientPub))
	if err != nil {
		t.Fatal(err)
	}
	defer endpoint.Stop()
	_, clientNet := wireguardClient(t, clientPriv, serverPub, port)
	ln, err := clientNet.ListenTCP(&net.TCPAddr{IP: net.ParseIP("10.13.37.2"), Port: 18080})
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() { _, _ = io.Copy(c, c); c.Close() }()
		}
	}()
	if err := exchangeThrough(clientNet, echoServer(t), 15*time.Second); err != nil {
		t.Fatalf("warmup: %v", err)
	}

	listen := freeTCPPort(t)
	if err := endpoint.AddInboundForward("127.0.0.1", listen, "10.13.37.2", 18080, "tcp"); err != nil {
		t.Fatal(err)
	}
	c, err := net.Dial("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(listen)))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(5 * time.Second))
	one := make([]byte, 1)
	if _, err := c.Write([]byte("x")); err != nil {
		t.Fatal(err)
	}
	if _, err := io.ReadFull(c, one); err != nil {
		t.Fatalf("the forward never worked: %v", err)
	}
	if err := endpoint.RemoveInboundForward(listen, "tcp"); err != nil {
		t.Fatal(err)
	}
	_ = c.SetReadDeadline(time.Now().Add(3 * time.Second))
	_, err = c.Read(one)
	var timeout net.Error
	if err == nil || (errors.As(err, &timeout) && timeout.Timeout()) {
		t.Fatalf("the connection outlived the forward it came through (%v)", err)
	}
}

func TestAUDPForwardServesABoundedNumberOfSenders(t *testing.T) {
	device := bareTun(t)
	port := freeUDPPort(t)
	if err := device.forwards.add("127.0.0.1", port, "10.13.37.2", 9999, "udp"); err != nil {
		t.Fatal(err)
	}
	senders := make([]net.Conn, maxForwardUDPPeers+40)
	for i := range senders {
		c, err := net.Dial("udp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)))
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		senders[i] = c
	}
	served := func() int {
		device.flows.mu.Lock()
		defer device.flows.mu.Unlock()
		return len(device.flows.active) // the snapshot stops at a hundred
	}
	// In small groups: one burst of them all overflows the socket's buffer, and
	// a busy machine then loses the same last senders every time.
	everyoneSends := func() {
		for i, c := range senders {
			_, _ = c.Write([]byte("x"))
			if i%32 == 31 {
				time.Sleep(5 * time.Millisecond)
			}
		}
	}
	for deadline := time.Now().Add(10 * time.Second); served() < maxForwardUDPPeers && time.Now().Before(deadline); {
		everyoneSends()
	}
	for round := 0; round < 3; round++ { // full now: the rest must stay out
		everyoneSends()
	}
	time.Sleep(100 * time.Millisecond)
	n := served()
	if n != maxForwardUDPPeers {
		t.Fatalf("%d senders are being served, want %d", n, maxForwardUDPPeers)
	}
}

func TestASlowProxyDoesNotHoldUpOtherPackets(t *testing.T) {
	device := bareTun(t)
	release := make(chan struct{})
	defer close(release)
	slow := &dialRecorder{dials: make(chan string, 8), then: func(string, string) (net.Conn, error) {
		<-release
		return nil, errors.New("too late")
	}}
	device.setUpstream(slow)
	device.installForwarders()

	delivered := make(chan struct{})
	go func() {
		_, _ = device.Write([][]byte{udpDatagram("192.0.2.1", 443)}, 0)
		close(delivered)
	}()
	select {
	case <-slow.dials:
	case <-time.After(3 * time.Second):
		t.Fatal("the flow was never dialled")
	}
	select {
	case <-delivered:
	case <-time.After(3 * time.Second):
		t.Fatal("the tunnel stands still while one flow is being dialled")
	}
}

// What tells "the phone has no internet" from "the tunnel is broken" in a report.
func TestAConnectionThePhoneCannotOpenIsCounted(t *testing.T) {
	device := bareTun(t)
	device.setUpstream(&dialRecorder{dials: make(chan string, 8), then: func(string, string) (net.Conn, error) {
		return nil, errors.New("no route")
	}})
	device.installForwarders()
	if _, err := device.Write([][]byte{udpDatagram("192.0.2.1", 443)}, 0); err != nil {
		t.Fatal(err)
	}
	for deadline := time.Now().Add(3 * time.Second); device.failedDials.Load() != 1; time.Sleep(10 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatalf("counted %d, want 1", device.failedDials.Load())
		}
	}
}

func TestThePCCannotReachThePhonesOwnServices(t *testing.T) {
	device := bareTun(t)
	seen := &dialRecorder{dials: make(chan string, 8)}
	device.setUpstream(seen)
	device.installForwarders()

	if _, err := device.Write([][]byte{udpDatagram("0.0.0.0", 5555), udpDatagram("192.0.2.1", 5555)}, 0); err != nil {
		t.Fatal(err)
	}
	select {
	case got := <-seen.dials:
		if got != "192.0.2.1:5555" {
			t.Fatalf("the phone dialled %s for the PC", got)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("ordinary traffic was not dialled either")
	}
	select {
	case got := <-seen.dials:
		t.Fatalf("the phone also dialled %s", got)
	case <-time.After(300 * time.Millisecond):
	}

	for address, refused := range map[string]bool{
		"0.0.0.0": true, "127.0.0.1": true, "::": true, "::1": true, "::ffff:127.0.0.1": true,
		"192.168.1.5": false, "1.1.1.1": false, "2606:4700::1111": false,
	} {
		ip := net.ParseIP(address)
		raw := []byte(ip.To16())
		if v4 := ip.To4(); v4 != nil && address[0] != ':' {
			raw = v4
		}
		if got := isPhoneItself(tcpip.AddrFromSlice(raw)); got != refused {
			t.Errorf("isPhoneItself(%s) = %v", address, got)
		}
	}
}

// pingSocket is an ICMP socket whose answers the test decides.
type pingSocket struct {
	net.PacketConn
	sent chan []byte
	in   chan []byte
	once sync.Once
}

func (p *pingSocket) LocalAddr() net.Addr { return &net.UDPAddr{} }
func (p *pingSocket) Close() error        { p.once.Do(func() { close(p.in) }); return nil }
func (p *pingSocket) WriteTo(b []byte, _ net.Addr) (int, error) {
	p.sent <- append([]byte(nil), b...)
	return len(b), nil
}
func (p *pingSocket) ReadFrom(b []byte) (int, net.Addr, error) {
	msg, ok := <-p.in
	if !ok {
		time.Sleep(time.Millisecond)
		return 0, nil, net.ErrClosed
	}
	return copy(b, msg), &net.UDPAddr{IP: net.IPv4(1, 1, 1, 1)}, nil
}

func TestAPingAnswerReachesThePCThatAsked(t *testing.T) {
	device := bareTun(t)
	socket := &pingSocket{sent: make(chan []byte, 4), in: make(chan []byte, 4)}
	device.icmp.use(socket)
	device.icmp.wanted.Store(true)
	device.refreshICMP()

	// Two PCs, one address, and the same sequence number.
	for i, pc := range []string{"10.13.37.2", "10.13.37.3"} {
		if _, err := device.Write([][]byte{echoRequest(pc, "1.1.1.1", uint16(0x1000+i))}, 0); err != nil {
			t.Fatal(err)
		}
	}
	// Answered in the opposite order.
	requests := [][]byte{<-socket.sent, <-socket.sent}
	for _, i := range []int{1, 0} {
		request, err := icmp.ParseMessage(1, requests[i])
		if err != nil {
			t.Fatal(err)
		}
		request.Type = ipv4.ICMPTypeEchoReply
		wire, err := request.Marshal(nil)
		if err != nil {
			t.Fatal(err)
		}
		socket.in <- wire

		answer := waitForPacket(device, 2*time.Second)
		if answer == nil {
			t.Fatal("the answer never went back into the tunnel")
		}
		if ok, from := isEchoReply(answer); !ok || from != "1.1.1.1" {
			t.Fatalf("got % x", answer)
		}
		to, id := net.IP(answer[16:20]).String(), binary.BigEndian.Uint16(answer[24:26])
		if want := fmt.Sprintf("10.13.37.%d", 2+i); to != want || id != uint16(0x1000+i) {
			t.Fatalf("PC %s got the answer to ping %#x, want %s and %#x", to, id, want, 0x1000+i)
		}
		if seq := binary.BigEndian.Uint16(answer[26:28]); seq != 1 {
			t.Fatalf("the answer carries sequence %d, the PC sent 1", seq)
		}
	}
}

func TestPingsStopBehindAProxyAndComeBack(t *testing.T) {
	device := bareTun(t)
	device.icmp.use(&pingSocket{sent: make(chan []byte, 4), in: make(chan []byte)})
	device.setUpstream(direct{})
	if device.icmp.active() {
		t.Fatal("pings are relayed though nobody asked for it")
	}
	device.icmp.wanted.Store(true)
	device.refreshICMP()
	if !device.icmp.active() {
		t.Fatal("pings are not relayed on a direct route")
	}
	device.setUpstream(socks5{address: "127.0.0.1:1"})
	if device.icmp.active() {
		t.Fatal("pings go around the proxy")
	}
	device.setUpstream(direct{})
	if !device.icmp.active() {
		t.Fatal("pings did not come back with the direct route")
	}
}

// Anyone on the network can open connections to a forward, and each one holds
// buffers and a descriptor of the phone's.
func TestAForwardHoldsABoundedNumberOfConnections(t *testing.T) {
	device := bareTun(t)
	port := freeTCPPort(t)
	if err := device.forwards.add("127.0.0.1", port, "10.13.37.2", 80, "tcp"); err != nil {
		t.Fatal(err)
	}
	// Nothing answers at the target, so each of these stays while it is dialled.
	at := net.JoinHostPort("127.0.0.1", strconv.Itoa(port))
	held := make([]net.Conn, maxForwardTCPConns)
	for i := range held {
		c, err := net.DialTimeout("tcp", at, 5*time.Second)
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		held[i] = c
	}
	refused := func(c net.Conn) bool {
		_ = c.SetReadDeadline(time.Now().Add(2 * time.Second))
		_, err := c.Read(make([]byte, 1))
		var timeout net.Error
		return !errors.As(err, &timeout) || !timeout.Timeout()
	}
	extra, err := net.DialTimeout("tcp", at, 5*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer extra.Close()
	if !refused(extra) {
		t.Fatalf("connection %d was taken too", maxForwardTCPConns+1)
	}
	if refused(held[len(held)-1]) {
		t.Fatal("a connection inside the limit was closed")
	}
}

// The settings are handed over again every few seconds while one of them is refused.
func TestTheSameSettingsAgainChangeNothing(t *testing.T) {
	device := bareTun(t)
	device.limiter.setLimits(1000, 0, 0)
	device.limiter.up.tokens = 5
	device.limiter.setLimits(1000, 0, 0)
	if got := device.limiter.up.tokens; got > 1000 {
		t.Errorf("the cap was refilled to %.0f bytes by setting it to what it was", got)
	}

	if err := device.dns.configure("1.1.1.1", "https://dns.example/dns-query", device.dial); err != nil {
		t.Fatal(err)
	}
	before := device.dns.cfg
	if err := device.dns.configure("1.1.1.1", "https://dns.example/dns-query", device.dial); err != nil {
		t.Fatal(err)
	}
	if device.dns.cfg != before {
		t.Error("the DoH connection was thrown away by setting it to what it was")
	}
	if err := device.dns.configure("9.9.9.9", "https://dns.example/dns-query", device.dial); err != nil {
		t.Fatal(err)
	}
	if device.dns.cfg == before {
		t.Error("a new resolver was not taken")
	}
}

// DoH has no size limit and UDP does: past it the PC has to be told to ask over TCP.
func TestALongAnswerOverUDPSaysAskOverTCP(t *testing.T) {
	query := buildSimpleAQuery("example.com", 0xABCD)
	long := append(append([]byte{0xAB, 0xCD, 0x81, 0x80, 0, 1, 0, 40, 0, 0, 0, 0}, query[12:]...), make([]byte, 640)...)
	short := long[:400]

	if got := fitUDP(query, short); !bytes.Equal(got, short) {
		t.Error("an answer that fits was changed")
	}
	got := fitUDP(query, long)
	if len(got) != len(query) || got[2]&0x02 == 0 || got[7] != 0 || !bytes.Equal(got[12:], query[12:]) || got[0] != 0xAB {
		t.Errorf("got %x, want the question back with TC set and no answers", got)
	}

	// The same question with an EDNS record that allows 1232 bytes.
	edns := append(bytes.Clone(query), 0, 0, 41, 0x04, 0xD0, 0, 0, 0, 0, 0, 0)
	edns[11] = 1
	if got := fitUDP(edns, long); !bytes.Equal(got, long) {
		t.Error("an answer inside the size the PC asked for was cut")
	}
}

// Its first fragment alone would be answered as a shorter ping than was sent.
func TestAFragmentedPingIsNotRelayed(t *testing.T) {
	relay := newICMPRelay(bareTun(t))
	relay.conn = sentAnywhere{}
	relay.enabled.Store(true)
	defer func() { relay.conn = nil }()
	packet := []byte{
		0x45, 0, 0, 28, 0, 1, 0x20, 0, 64, 1, 0, 0, 10, 13, 37, 2, 127, 0, 0, 1,
		8, 0, 0, 0, 0, 7, 0, 1,
	}
	if relay.forwardEchoV4(packet) {
		t.Error("the first fragment went out as a whole ping")
	}
	packet[6] = 0
	if !relay.forwardEchoV4(packet) {
		t.Error("a whole ping was not relayed, so this proves nothing")
	}
}

// sentAnywhere is a socket that takes whatever is written to it.
type sentAnywhere struct{ net.PacketConn }

func (sentAnywhere) LocalAddr() net.Addr                       { return &net.UDPAddr{} }
func (sentAnywhere) WriteTo(p []byte, _ net.Addr) (int, error) { return len(p), nil }
