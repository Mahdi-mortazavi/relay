//go:build windows

// Command labphone is the phone for the Windows app's own test
// (windows/Relay.E2E.Tests/WindowsAppTests.cs), on the machine the app runs on.
//
// It is another machine as far as Windows can tell: an adapter with a network of
// its own and a userspace stack behind it, so what the app sends really leaves by
// an adapter and really meets the leak filters, which treat this machine's own
// addresses as loopback. Behind that address is the endpoint the phone ships, set
// up as SharingService sets it up.
//
// What the endpoint forwards goes to an internet made here, through the same
// SOCKS5 route a phone's VPN proxy uses. An ordinary socket would follow this
// machine's default route, which by then is the tunnel. It answers for every
// address: TCP says which one was asked for and then echoes, UDP echoes, and DNS
// gives every name the same address.
//
// One command a line on stdin, one line back. It ends with stdin.
package main

import (
	"bufio"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/netip"
	"os"
	"sync"
	"sync/atomic"

	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/tun"
	"golang.zx2c4.com/wireguard/tun/netstack"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"

	relaywg "github.com/Mahdi-mortazavi/relay/wg"
)

const (
	thisMachine  = "192.168.213.1/24"
	phoneAddress = "192.168.213.2"
	tunnelPort   = 51820
	helperPort   = 51822
	pairingPort  = 47655 // shared/pairing-beacon.md
	wifiMTU      = 1500
	// Every name resolves to this. WindowsAppTests.cs knows it too.
	everyName = "203.0.113.80"
	// And to this once the phone is on its other network.
	everyNameThere = "203.0.113.81"
)

// elsewhere is whether the phone is on its other network.
var elsewhere atomic.Bool

type phone struct {
	internet string       // the SOCKS5 address of the internet made here
	port     atomic.Int32 // the endpoint's, on this machine
	mute     atomic.Bool
	helped   atomic.Bool
	mu       sync.Mutex
	answer   []byte // what a pairing request gets; nil when not sharing
}

func main() {
	log.SetFlags(0)
	// The endpoint logs to stdout, which is where the test reads its answers.
	answers := os.Stdout
	os.Stdout = os.Stderr
	stack, err := joinNetwork()
	if err != nil {
		log.Fatal(err)
	}
	socks, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		log.Fatal(err)
	}
	go serve(socks, internet)

	p := &phone{internet: socks.Addr().String()}
	pairing, err := stack.ListenTCPAddrPort(at(pairingPort))
	if err != nil {
		log.Fatal(err)
	}
	go serve(pairing, p.pair)
	// Something else on the same network, which stays open unless it is blocked.
	printer, err := stack.ListenTCPAddrPort(at(80))
	if err != nil {
		log.Fatal(err)
	}
	go serve(printer, func(conn net.Conn) { echo(conn, "printer") })
	radio, err := stack.ListenUDPAddrPort(at(tunnelPort))
	if err != nil {
		log.Fatal(err)
	}
	go p.carry(radio, false)
	// Where its helper would stand (ADR-0017).
	helper, err := stack.ListenUDPAddrPort(at(helperPort))
	if err != nil {
		log.Fatal(err)
	}
	go p.carry(helper, true)

	fmt.Fprintln(answers, "OK")
	for commands := bufio.NewScanner(os.Stdin); commands.Scan(); {
		switch commands.Text() {
		case "share": // new keys each time, as on the phone
			if err := p.share(); err != nil {
				fmt.Fprintln(answers, "FAILED:", err)
				continue
			}
		case "unshare":
			p.mu.Lock()
			p.answer = nil
			p.mu.Unlock()
			relaywg.StopEndpoint()
		case "network": // a VPN comes up on the phone, say
			elsewhere.Store(true)
			relaywg.EndpointNetworkChanged()
		case "mute": // still sharing, and out of reach
			p.mute.Store(true)
		case "unmute":
			p.mute.Store(false)
		case "helper": // its VPN keeps this PC out, and only the helper hears it
			p.helped.Store(true)
		case "home":
			p.helped.Store(false)
		default:
			fmt.Fprintln(answers, "FAILED: unknown command")
			continue
		}
		fmt.Fprintln(answers, "OK")
	}
}

func at(port uint16) netip.AddrPort {
	return netip.AddrPortFrom(netip.MustParseAddr(phoneAddress), port)
}

func joinNetwork() (*netstack.Net, error) {
	adapter, err := tun.CreateTUN("LabWifi", wifiMTU)
	if err != nil {
		return nil, fmt.Errorf("an adapter (Administrator required): %w", err)
	}
	host, stack, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr(phoneAddress)}, nil, wifiMTU)
	if err != nil {
		return nil, err
	}
	luid := winipcfg.LUID(adapter.(*tun.NativeTun).LUID())
	if err := luid.SetIPAddressesForFamily(windows.AF_INET, []netip.Prefix{netip.MustParsePrefix(thisMachine)}); err != nil {
		return nil, err
	}
	iface, err := luid.IPInterface(windows.AF_INET)
	if err != nil {
		return nil, err
	}
	iface.NLMTU = wifiMTU
	if err := iface.Set(); err != nil {
		return nil, err
	}
	pump := func(from, to tun.Device) {
		packet, size := [][]byte{make([]byte, 1<<16)}, []int{0}
		for {
			n, err := from.Read(packet, size, 0)
			if err != nil {
				return
			}
			if n == 1 {
				_, _ = to.Write([][]byte{packet[0][:size[0]]}, 0)
			}
		}
	}
	go pump(adapter, host)
	go pump(host, adapter)
	return stack, nil
}

// share is startEndpoint in SharingService.kt with every setting at its default.
func (p *phone) share() error {
	server, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return err
	}
	client, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return err
	}
	clientPublic := hex.EncodeToString(client.PublicKey().Bytes())
	// Any free port: Windows keeps ranges for itself that can hold the phone's, and
	// they differ from one start to the next.
	free, err := net.ListenUDP("udp4", nil)
	if err != nil {
		return err
	}
	port := free.LocalAddr().(*net.UDPAddr).Port
	free.Close()
	p.port.Store(int32(port))
	if err := relaywg.StartEndpointVia(fmt.Sprintf(
		"private_key=%x\nlisten_port=%d\npublic_key=%s\nallowed_ip=10.13.37.2/32\n",
		server.Bytes(), port, clientPublic), p.internet); err != nil {
		return err
	}
	if err := relaywg.AddPeer(clientPublic, "10.13.37.2/32,fd13:37::2/128"); err != nil {
		return err
	}
	if err := relaywg.SetTunnelDNS("1.1.1.1", ""); err != nil {
		return err
	}
	answer, err := json.Marshal(map[string]any{
		"v": 1, "ok": 1, "host": phoneAddress, "port": tunnelPort,
		"wg": map[string]any{
			"serverPublicKey":  base64.StdEncoding.EncodeToString(server.PublicKey().Bytes()),
			"clientPrivateKey": base64.StdEncoding.EncodeToString(client.Bytes()),
			"allowedIps":       "0.0.0.0/0,::/0",
			"endpointPort":     tunnelPort,
			"dns":              "1.1.1.1",
			"clientAddress":    "10.13.37.2/32",
			"clientIpv6":       "fd13:37::2/128",
			"dnsIpv6":          "fd13:37::1",
		},
	})
	p.mu.Lock()
	p.answer = answer
	p.mu.Unlock()
	return err
}

func (p *phone) pair(conn net.Conn) {
	defer conn.Close()
	if _, err := bufio.NewReader(conn).ReadString('\n'); err != nil {
		return
	}
	p.mu.Lock()
	answer := p.answer
	p.mu.Unlock()
	if answer != nil {
		_, _ = conn.Write(append(answer, '\n'))
	}
}

// carry takes the tunnel's datagrams between the phone's address and the endpoint,
// which listens on this machine's own sockets.
func (p *phone) carry(radio net.PacketConn, helper bool) {
	lines := map[string]net.Conn{}
	packet := make([]byte, 1<<16)
	for {
		n, from, err := radio.ReadFrom(packet)
		if err != nil {
			return
		}
		if p.mute.Load() || p.helped.Load() != helper {
			continue
		}
		port := int(p.port.Load())
		key := fmt.Sprint(from, port)
		line := lines[key]
		if line == nil {
			if line, err = net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: port}); err != nil {
				log.Println(err)
				continue
			}
			lines[key] = line
			go func() {
				reply := make([]byte, 1<<16)
				for {
					// An error here is the endpoint not listening just now.
					if n, err := line.Read(reply); err == nil && !p.mute.Load() && p.helped.Load() == helper {
						_, _ = radio.WriteTo(reply[:n], from)
					}
				}
			}()
		}
		_, _ = line.Write(packet[:n])
	}
}

func serve(listener net.Listener, handle func(net.Conn)) {
	for {
		conn, err := listener.Accept()
		if err != nil {
			return
		}
		go handle(conn)
	}
}

func echo(conn net.Conn, who string) {
	defer conn.Close()
	fmt.Fprintln(conn, who)
	_, _ = io.Copy(conn, conn)
}

// internet is a SOCKS5 server (RFC 1928) that reaches nothing and answers for all.
func internet(conn net.Conn) {
	head := make([]byte, 2)
	if _, err := io.ReadFull(conn, head); err != nil {
		conn.Close()
		return
	}
	request := make([]byte, 4)
	if _, err := io.CopyN(io.Discard, conn, int64(head[1])); err != nil {
		conn.Close()
		return
	}
	_, _ = conn.Write([]byte{5, 0})
	if _, err := io.ReadFull(conn, request); err != nil {
		conn.Close()
		return
	}
	address := make([]byte, map[byte]int{1: 4, 4: 16}[request[3]]+2)
	if _, err := io.ReadFull(conn, address); err != nil {
		conn.Close()
		return
	}
	ip, _ := netip.AddrFromSlice(address[:len(address)-2])
	destination := netip.AddrPortFrom(ip, binary.BigEndian.Uint16(address[len(address)-2:]))

	granted := func(port int) {
		_, _ = conn.Write(binary.BigEndian.AppendUint16([]byte{5, 0, 0, 1, 127, 0, 0, 1}, uint16(port)))
	}
	if request[1] == 1 {
		granted(0)
		echo(conn, destination.String())
		return
	}
	defer conn.Close()
	socket, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return
	}
	defer socket.Close()
	granted(socket.LocalAddr().(*net.UDPAddr).Port)
	go func() {
		packet := make([]byte, 1<<16)
		for {
			n, from, err := socket.ReadFromUDP(packet)
			if err != nil {
				return
			}
			header := 10 // RSV RSV FRAG ATYP, an IPv4 address, a port
			if n > 3 && packet[3] == 4 {
				header = 22
			}
			if n < header {
				continue
			}
			reply := append([]byte{}, packet[:n]...)
			if binary.BigEndian.Uint16(packet[header-2:]) == 53 {
				reply = append(reply[:header], resolve(packet[header:n])...)
			}
			_, _ = socket.WriteToUDP(reply, from)
		}
	}()
	_, _ = io.Copy(io.Discard, conn) // the association lasts as long as this does
}

// resolve answers an A question with one address for every name, to be kept for ten
// minutes, and any other with nothing.
func resolve(query []byte) []byte {
	if len(query) < 12 {
		return nil
	}
	end := 12
	for end < len(query) && query[end] != 0 {
		end += int(query[end]) + 1
	}
	end += 5 // the root label, the type and the class
	if end > len(query) {
		return nil
	}
	answer := append([]byte{}, query[:end]...)
	copy(answer[2:12], []byte{0x81, 0x80, 0, 1, 0, 0, 0, 0, 0, 0})
	if binary.BigEndian.Uint16(query[end-4:]) != 1 {
		return answer
	}
	answer[7] = 1
	answer = append(answer, 0xc0, 12, 0, 1, 0, 1, 0, 0, 2, 0x58, 0, 4)
	name := everyName
	if elsewhere.Load() {
		name = everyNameThere
	}
	return append(answer, netip.MustParseAddr(name).AsSlice()...)
}
