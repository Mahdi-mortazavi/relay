package tcpbridge

import (
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"testing"
	"time"
)

func TestUdpToTcpBridgeRoundTrip(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer ln.Close()

	// Echo framed packets back over TCP.
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		var hdr [2]byte
		buf := make([]byte, 2048)
		for {
			if _, err := io.ReadFull(c, hdr[:]); err != nil {
				return
			}
			n := int(binary.BigEndian.Uint16(hdr[:]))
			if _, err := io.ReadFull(c, buf[:n]); err != nil {
				return
			}
			frame := append([]byte{hdr[0], hdr[1]}, buf[:n]...)
			_, _ = c.Write(frame)
		}
	}()

	bridge, err := Dial(ln.Addr().String())
	if err != nil {
		t.Fatalf("Dial: %v", err)
	}
	defer bridge.Close()

	client, err := net.Dial("udp4", bridge.LocalEndpoint())
	if err != nil {
		t.Fatalf("dial local bridge udp: %v", err)
	}
	defer client.Close()

	payload := []byte("wg-handshake-sim")
	_ = client.SetDeadline(time.Now().Add(3 * time.Second))
	if _, err := client.Write(payload); err != nil {
		t.Fatalf("udp write: %v", err)
	}
	got := make([]byte, len(payload)+16)
	n, err := client.Read(got)
	if err != nil {
		t.Fatalf("udp read: %v", err)
	}
	if !bytes.Equal(got[:n], payload) {
		t.Fatalf("roundtrip = %q, want %q", got[:n], payload)
	}
}

func TestValidateWgTcpBridgeAddr(t *testing.T) {
	for _, good := range []string{
		"127.0.0.1:51821",
		"127.0.1.1:51821",
		"localhost:51821",
		"[::1]:51821",
		" 127.0.0.1:51821 ",
	} {
		if _, err := ValidateAddr(good); err != nil {
			t.Errorf("ValidateAddr(%q) unexpected error: %v", good, err)
		}
	}

	for _, bad := range []string{
		"",
		"127.0.0.1",
		"127.0.0.1:0",
		"127.0.0.1:70000",
		"192.168.1.50:51821",
		"10.0.0.1:51821",
		"0.0.0.0:51821",
		"[::]:51821",
		"example.com:51821",
	} {
		if _, err := ValidateAddr(bad); err == nil {
			t.Errorf("ValidateAddr(%q) succeeded, expected error", bad)
		}
	}

	if _, err := Dial("192.168.1.50:51821"); err == nil {
		t.Fatal("Dial accepted non-loopback address")
	}
}
