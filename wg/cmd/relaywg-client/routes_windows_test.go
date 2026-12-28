package main

import (
	"net"
	"net/netip"
	"slices"
	"testing"

	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

func TestExcludedRangesAreLeftOutOfTheTunnelsRoutes(t *testing.T) {
	prefixes := func(list ...string) (out []netip.Prefix) {
		for _, p := range list {
			out = append(out, netip.MustParsePrefix(p))
		}
		return out
	}
	hop := netip.IPv4Unspecified()
	// What Windows would pick on this adapter: the longest match, then the metric.
	metricFor := func(routes []*winipcfg.RouteData, address string) (uint32, bool) {
		best, found := winipcfg.RouteData{}, false
		for _, r := range routes {
			if r.Destination.Contains(netip.MustParseAddr(address)) && (!found || r.Destination.Bits() > best.Destination.Bits()) {
				best, found = *r, true
			}
		}
		return best.Metric, found
	}

	if got := tunnelRoutesAround(prefixes("0.0.0.0/0"), nil, nil, hop); len(got) != 1 || got[0].Metric != 0 {
		t.Fatalf("with nothing excluded the tunnel got %+v, want its default route alone", got)
	}

	// Two that touch, one inside another, one of a single address, and the resolver
	// inside one of them.
	got := tunnelRoutesAround(prefixes("0.0.0.0/0", "10.13.37.1/32"),
		prefixes("10.0.0.0/8", "11.0.0.0/8", "10.20.0.0/16", "203.0.113.7/32"), nil, hop)
	for address, inside := range map[string]bool{
		"10.0.0.0": false, "10.20.1.1": false, "11.255.255.255": false, "203.0.113.7": false,
		"10.13.37.1": true, "9.255.255.255": true, "12.0.0.0": true, "0.0.0.0": true,
		"203.0.113.6": true, "203.0.113.8": true, "255.255.255.255": true,
	} {
		metric, found := metricFor(got, address)
		if !found || (metric == 0) != inside {
			t.Errorf("%s: metric %d (found %v), want it in the tunnel: %v", address, metric, found, inside)
		}
	}

	got = tunnelRoutesAround(prefixes("::/0"), prefixes("2001:db8::/32", "10.0.0.0/8"), nil, netip.IPv6Unspecified())
	for address, inside := range map[string]bool{"2001:db8::1": false, "2001:db7::1": true, "2001:db9::": true} {
		if metric, _ := metricFor(got, address); (metric == 0) != inside {
			t.Errorf("%s: metric %d, want it in the tunnel: %v", address, metric, inside)
		}
	}

	// A tunnel that was never given everything has no last resort to fall back to.
	got = tunnelRoutesAround(prefixes("198.51.100.0/24"), prefixes("198.51.100.128/25"), nil, hop)
	if len(got) != 1 || got[0].Destination != netip.MustParsePrefix("198.51.100.0/25") {
		t.Errorf("got %+v, want 198.51.100.0/25 alone", got)
	}
}

// The example the window itself gives is one address on the home network, beside the
// phone. Cut out alone, it leaves tunnel routes narrower than that network's own, and
// the tunnel's packets to the phone go into the tunnel.
func TestAnExclusionBesideThePhoneLeavesTheLocalNetworkAlone(t *testing.T) {
	everything := []netip.Prefix{netip.MustParsePrefix("0.0.0.0/0")}
	local := []netip.Prefix{netip.MustParsePrefix("192.168.1.0/24"), netip.MustParsePrefix("fe80::/64")}
	for _, excluded := range []string{"192.168.1.50/32", "192.168.0.0/24"} {
		got := tunnelRoutesAround(everything, []netip.Prefix{netip.MustParsePrefix(excluded)}, local, netip.IPv4Unspecified())
		for _, r := range got {
			if r.Metric == 0 && r.Destination.Overlaps(local[0]) {
				t.Errorf("with %s excluded, %s competes with the local network", excluded, r.Destination)
			}
		}
	}
	// Nothing excluded: one default route, which every local network beats already.
	if got := tunnelRoutesAround(everything, nil, local, netip.IPv4Unspecified()); len(got) != 1 {
		t.Errorf("got %+v, want the default route alone", got)
	}
}

func TestTheLocalNetworksAreRead(t *testing.T) {
	local, err := localNetworks(0)
	if err != nil {
		t.Fatal(err)
	}
	conn, err := net.Dial("udp4", "192.0.2.1:9") // sends nothing, and says which address would
	if err != nil {
		t.Skipf("no network here: %v", err)
	}
	defer conn.Close()
	mine := netip.MustParseAddrPort(conn.LocalAddr().String()).Addr()
	if !slices.ContainsFunc(local, func(p netip.Prefix) bool { return p.Contains(mine) }) {
		t.Errorf("%v does not have the network of %s", local, mine)
	}
}

func TestTheResolverStaysInTheTunnel(t *testing.T) {
	routes4, routes6 := withResolverRoutes(
		[]netip.Prefix{netip.MustParsePrefix("0.0.0.0/0")}, nil,
		[]netip.Addr{netip.MustParseAddr("192.168.1.1"), netip.MustParseAddr("fd13:37::1")})

	if want := netip.MustParsePrefix("192.168.1.1/32"); !slices.Contains(routes4, want) {
		t.Errorf("routes %v do not send the resolver through the tunnel", routes4)
	}
	if len(routes6) != 0 {
		t.Errorf("an IPv4 tunnel was given IPv6 routes: %v", routes6)
	}
}

func TestReplaceIpcEndpoint(t *testing.T) {
	in := "private_key=aaa\npublic_key=bbb\nendpoint=192.168.1.5:51820\nallowed_ip=0.0.0.0/0\n"
	got := replaceIpcEndpoint(in, "127.0.0.1:55555")
	want := "private_key=aaa\npublic_key=bbb\nendpoint=127.0.0.1:55555\nallowed_ip=0.0.0.0/0\n"
	if got != want {
		t.Fatalf("got:\n%s\nwant:\n%s", got, want)
	}
}
