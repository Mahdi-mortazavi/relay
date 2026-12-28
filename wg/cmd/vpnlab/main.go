//go:build linux

// Command vpnlab answers one question on a real Android image: when a VPN app
// full-tunnels Relay, which way out does a reply take, and what changes it?
//
//	vpnlab listen <port> <mode> <interface> <index>   on the device, as Relay's UID
//	vpnlab ask udp|tcp <address>                      on the host, playing the PC
//	vpnlab pc <host>                                  the same, as a whole Relay client
//	vpnlab follow <host> <command>...                 the same, with command run once connected
//	vpnlab cable <pairing address> <tunnel address>   the same, over two adb forwards
package main

import (
	"context"
	"encoding/binary"
	"fmt"
	"net"
	"os"
	"strconv"
	"syscall"
	"time"

	"golang.org/x/net/ipv4"
)

// Linux's IP_UNICAST_IF; the syscall package has no name for it.
const ipUnicastIf = 50

func main() {
	if len(os.Args) == 6 && os.Args[1] == "listen" {
		index, _ := strconv.Atoi(os.Args[5])
		listen(os.Args[2], os.Args[3], os.Args[4], index)
		return
	}
	if len(os.Args) == 3 && os.Args[1] == "pc" {
		pc(os.Args[2])
		return
	}
	if len(os.Args) >= 4 && os.Args[1] == "follow" {
		follow(os.Args[2], os.Args[3:])
		return
	}
	if len(os.Args) == 4 && os.Args[1] == "cable" {
		cable(os.Args[2], os.Args[3])
		return
	}
	if len(os.Args) == 4 && os.Args[1] == "ask" {
		ask(os.Args[2], os.Args[3])
		return
	}
	fmt.Fprintln(os.Stderr, "usage: vpnlab listen <port> <mode> <interface> <index> | vpnlab ask udp|tcp <address> | vpnlab pc <host> | vpnlab follow <host> <command>... | vpnlab cable <pairing address> <tunnel address>")
	os.Exit(2)
}

func ask(network, address string) {
	conn, err := net.DialTimeout(network, address, 4*time.Second)
	if err != nil {
		fmt.Println("NO REPLY:", err)
		return
	}
	defer conn.Close()
	buf := make([]byte, 256)
	for try := 0; try < 3; try++ {
		if _, err = conn.Write([]byte("ping")); err != nil {
			break
		}
		_ = conn.SetReadDeadline(time.Now().Add(1500 * time.Millisecond))
		var n int
		if n, err = conn.Read(buf); err == nil {
			fmt.Printf("REPLY: %s\n", buf[:n])
			return
		}
	}
	fmt.Println("NO REPLY:", err)
}

// index is passed in: Android refuses an app the netlink call that looks it up.
func listen(port, mode, name string, index int) {
	config := net.ListenConfig{Control: func(_, _ string, raw syscall.RawConn) error {
		return raw.Control(func(fd uintptr) {
			var err error
			switch mode {
			case "udp-bindtodevice", "tcp-bindtodevice":
				err = syscall.SetsockoptString(int(fd), syscall.SOL_SOCKET, syscall.SO_BINDTODEVICE, name)
			case "udp-unicastif":
				var be [4]byte
				binary.BigEndian.PutUint32(be[:], uint32(index))
				err = syscall.SetsockoptInt(int(fd), syscall.IPPROTO_IP, ipUnicastIf, int(int32(binary.NativeEndian.Uint32(be[:]))))
			default:
				return
			}
			fmt.Println("setsockopt:", err)
		})
	}}

	if mode[:3] == "tcp" {
		server, err := config.Listen(context.Background(), "tcp4", ":"+port)
		if err != nil {
			fmt.Println("listen:", err)
			return
		}
		fmt.Println("listening")
		for {
			conn, err := server.Accept()
			if err != nil {
				return
			}
			fmt.Println("accepted", conn.RemoteAddr())
			buf := make([]byte, 64)
			_, _ = conn.Read(buf)
			_, err = conn.Write([]byte(mode))
			fmt.Println("answered:", err)
			_ = conn.Close()
		}
	}

	socket, err := config.ListenPacket(context.Background(), "udp4", ":"+port)
	if err != nil {
		fmt.Println("listen:", err)
		return
	}
	fmt.Println("listening")
	packets := ipv4.NewPacketConn(socket)
	buf := make([]byte, 64)
	for {
		_, _, from, err := packets.ReadFrom(buf)
		if err != nil {
			return
		}
		var control *ipv4.ControlMessage
		if mode == "udp-pktinfo" {
			control = &ipv4.ControlMessage{IfIndex: index}
		}
		_, err = packets.WriteTo([]byte(mode), control, from)
		fmt.Println("got one from", from, "answered:", err)
	}
}
