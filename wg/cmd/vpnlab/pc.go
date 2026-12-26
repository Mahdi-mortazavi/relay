//go:build linux

package main

import (
	"bufio"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"time"

	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"

	"github.com/Mahdi-mortazavi/relay/wg/internal/tcpbridge"
)

// Relay's fixed ports (shared/pairing-beacon.md), and the UDP port the test VPN
// answers on: an answer from there has been through the VPN and back.
const (
	discoveryPort = "47654"
	pairingPort   = "47655"
	behindTheVPN  = "203.0.113.7:7007"
)

// pc does what the Windows app does with a phone at host, over the real wire:
// probe, pair, handshake, and send something through the tunnel. Each step it
// completes is one line; the first that fails ends it.
func pc(host string) {
	beacon := probe(host)
	fmt.Println("beacon:", beacon)
	if strings.Contains(beacon, `"blocked"`) {
		fmt.Println("the phone says a PC will not be answered; the Windows app stops here")
		return
	}

	wg, port, err := pair(net.JoinHostPort(host, pairingPort))
	if err != nil {
		fmt.Println("NOT PAIRED:", err)
		return
	}
	fmt.Println("paired, the tunnel is at port", port)
	throughTheTunnel(wg, net.JoinHostPort(host, strconv.Itoa(port)))
}

// cable is pc over a USB cable: the two addresses are this machine's ends of
// `adb forward`, and the tunnel runs over the client's own TCP bridge.
func cable(pairing, tunnel string) {
	wg, _, err := pair(pairing)
	if err != nil {
		fmt.Println("NOT PAIRED:", err)
		return
	}
	bridge, err := tcpbridge.Dial(tunnel)
	if err != nil {
		fmt.Println("NO BRIDGE:", err)
		return
	}
	defer bridge.Close()
	fmt.Println("paired, the tunnel goes over the cable")
	throughTheTunnel(wg, bridge.LocalEndpoint())
}

// throughTheTunnel handshakes with the phone at endpoint and asks the address
// behind the VPN for an answer.
func throughTheTunnel(wg *wireguard, endpoint string) {
	address, _, _ := strings.Cut(wg.ClientAddress, "/")
	tun, stack, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr(address)}, nil, 1420)
	if err != nil {
		fmt.Println("no local stack:", err)
		return
	}
	dev := device.NewDevice(tun, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "pc: "))
	defer dev.Close()
	err = dev.IpcSet(fmt.Sprintf("private_key=%s\npublic_key=%s\nendpoint=%s\nallowed_ip=0.0.0.0/0\npersistent_keepalive_interval=1\n",
		hexKey(wg.ClientPrivateKey), hexKey(wg.ServerPublicKey), endpoint))
	if err == nil {
		err = dev.Up()
	}
	if err != nil {
		fmt.Println("the tunnel would not start:", err)
		return
	}
	for deadline := time.Now().Add(12 * time.Second); ; time.Sleep(200 * time.Millisecond) {
		status, _ := dev.IpcGet()
		if strings.Contains(status, "last_handshake_time_sec=") && !strings.Contains(status, "last_handshake_time_sec=0\n") {
			break
		}
		if time.Now().After(deadline) {
			fmt.Println("NO HANDSHAKE")
			return
		}
	}
	fmt.Println("handshake done")

	out, err := stack.DialUDPAddrPort(netip.AddrPort{}, netip.MustParseAddrPort(behindTheVPN))
	if err != nil {
		fmt.Println("no socket in the tunnel:", err)
		return
	}
	defer out.Close()
	buf := make([]byte, 64)
	for try := 0; try < 5; try++ {
		_, _ = out.Write([]byte("through the VPN"))
		_ = out.SetReadDeadline(time.Now().Add(2 * time.Second))
		if n, err := out.Read(buf); err == nil && string(buf[:n]) == "through the VPN" {
			fmt.Println("ANSWERED THROUGH THE VPN")
			return
		}
	}
	fmt.Println("NOTHING CAME BACK THROUGH THE TUNNEL")
}

func probe(host string) string {
	socket, err := net.Dial("udp4", net.JoinHostPort(host, discoveryPort))
	if err != nil {
		return "none: " + err.Error()
	}
	defer socket.Close()
	buf := make([]byte, 1024)
	for try := 0; try < 3; try++ {
		_, _ = socket.Write([]byte(`{"v":1,"probe":1}`))
		_ = socket.SetReadDeadline(time.Now().Add(1500 * time.Millisecond))
		if n, err := socket.Read(buf); err == nil {
			return string(buf[:n])
		}
	}
	return "none"
}

type wireguard struct {
	ServerPublicKey  string `json:"serverPublicKey"`
	ClientPrivateKey string `json:"clientPrivateKey"`
	ClientAddress    string `json:"clientAddress"`
}

func pair(address string) (*wireguard, int, error) {
	socket, err := net.DialTimeout("tcp4", address, 5*time.Second)
	if err != nil {
		return nil, 0, err
	}
	defer socket.Close()
	_ = socket.SetDeadline(time.Now().Add(15 * time.Second))
	fmt.Fprintln(socket, `{"v":1,"pair":1,"addr":1,"name":"VPN-LAB"}`)
	line, err := bufio.NewReader(socket).ReadString('\n')
	if err != nil {
		return nil, 0, err
	}
	var answer struct {
		Ok   int        `json:"ok"`
		Port int        `json:"port"`
		Wg   *wireguard `json:"wg"`
	}
	if err := json.Unmarshal([]byte(line), &answer); err != nil || answer.Ok != 1 || answer.Wg == nil {
		return nil, 0, fmt.Errorf("the phone said %s", strings.TrimSpace(line))
	}
	return answer.Wg, answer.Port, nil
}

func hexKey(key string) string {
	raw, _ := base64.StdEncoding.DecodeString(key)
	return hex.EncodeToString(raw)
}
