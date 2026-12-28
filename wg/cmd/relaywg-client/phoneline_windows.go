package main

import (
	"net"
	"net/netip"
	"time"

	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"

	"github.com/Mahdi-mortazavi/relay/wg/internal/phoneline"
)

// The phone's end of the tunnel, and an address in its network that no PC is given.
var (
	phoneInTunnel = netip.MustParseAddr("10.13.37.1")
	passingBy     = netip.MustParseAddr("10.13.37.254")
)

var dnsFlushResolverCache = windows.NewLazySystemDLL("dnsapi.dll").NewProc("DnsFlushResolverCache")

// openPhoneLine talks to the phone from this end of the tunnel (ADR-0019).
func openPhoneLine(local netip.Addr, onNetwork func()) *phoneline.PC {
	return phoneline.Open(func() (net.Conn, error) {
		return net.DialUDP("udp4",
			net.UDPAddrFromAddrPort(netip.AddrPortFrom(local, 0)),
			net.UDPAddrFromAddrPort(netip.AddrPortFrom(phoneInTunnel, phoneline.Port)))
	}, onNetwork)
}

// forgetNames has this machine look every name up again. The phone's internet goes
// another way now, and what the last one said about a name may be wrong on this one: a
// provider that answers with an address of its own is why a VPN was turned on.
//
// Windows keeps names, and so do browsers. A browser lets go of its own when it hears
// that an address of the machine has changed, so one comes and goes on the tunnel.
func forgetNames(luid winipcfg.LUID) error {
	if err := dnsFlushResolverCache.Find(); err == nil {
		_, _, _ = dnsFlushResolverCache.Call()
	}
	row := &winipcfg.MibUnicastIPAddressRow{}
	row.Init()
	row.InterfaceLUID = luid
	row.DadState = winipcfg.DadStatePreferred
	row.ValidLifetime = 0xffffffff
	row.PreferredLifetime = 0xffffffff
	row.OnLinkPrefixLength = 32
	row.SkipAsSource = true // Nothing may leave from it.
	if err := row.Address.SetAddrPort(netip.AddrPortFrom(passingBy, 0)); err != nil {
		return err
	}
	if err := row.Create(); err != nil {
		return err
	}
	time.Sleep(200 * time.Millisecond)
	return row.Delete()
}
