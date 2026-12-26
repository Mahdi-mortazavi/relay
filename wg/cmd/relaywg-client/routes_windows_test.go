//go:build amd64 || arm64 || 386 || arm

package main

import (
	"net/netip"
	"slices"
	"testing"
)

func TestPlanBypassRoutesForExcludedCidrs(t *testing.T) {
	const tunLUID uint64 = 999
	const wifiLUID uint64 = 10

	rows := []routeRowSnapshot{
		{
			InterfaceLUID: wifiLUID,
			Destination:   netip.MustParsePrefix("0.0.0.0/0"),
			NextHop:       netip.MustParseAddr("192.168.1.1"),
			Metric:        25,
		},
		{
			InterfaceLUID: wifiLUID,
			Destination:   netip.MustParsePrefix("192.168.1.0/24"),
			NextHop:       netip.IPv4Unspecified(),
			Metric:        25,
		},
		{
			InterfaceLUID: wifiLUID,
			Destination:   netip.MustParsePrefix("::/0"),
			NextHop:       netip.MustParseAddr("fe80::1"),
			Metric:        25,
		},
		{
			InterfaceLUID: wifiLUID,
			Destination:   netip.MustParsePrefix("10.20.0.0/16"),
			NextHop:       netip.MustParseAddr("192.168.1.254"),
			Metric:        35,
		},
	}

	excludes := []netip.Prefix{
		netip.MustParsePrefix("192.168.1.50/32"), // covered by on-link 192.168.1.0/24
		netip.MustParsePrefix("203.0.113.0/24"),  // remote excluded CIDR -> needs physical gw
		netip.MustParsePrefix("2001:db8::/32"),   // IPv6 excluded CIDR -> needs physical v6 gw
	}

	specs := planBypassRoutes(rows, tunLUID, excludes, true)
	if len(specs) != 3 {
		t.Fatalf("planned %d routes, want 3: %+v", len(specs), specs)
	}

	want := map[string]string{
		"203.0.113.0/24": "192.168.1.1",
		"2001:db8::/32":  "fe80::1",
		"10.20.0.0/16":   "192.168.1.254",
	}
	for _, s := range specs {
		if s.Metric != 1 {
			t.Errorf("route %s metric = %d, want 1", s.Destination, s.Metric)
		}
		if w, ok := want[s.Destination.String()]; !ok || s.NextHop.String() != w {
			t.Errorf("unexpected planned route %+v", s)
		}
		delete(want, s.Destination.String())
	}
	if len(want) != 0 {
		t.Fatalf("missing planned routes: %v", want)
	}
}

func TestBypassRoutesUseTheGatewayWindowsWouldUse(t *testing.T) {
	const ethernet, wifi uint64 = 10, 20
	row := func(luid uint64, dest, hop string, metric, ifMetric uint32) routeRowSnapshot {
		return routeRowSnapshot{InterfaceLUID: luid, Destination: netip.MustParsePrefix(dest),
			NextHop: netip.MustParseAddr(hop), Metric: metric, InterfaceMetric: ifMetric}
	}
	// Two default routes with the same offset, which is what DHCP gives both.
	rows := []routeRowSnapshot{
		row(wifi, "0.0.0.0/0", "192.168.1.1", 0, 45),
		row(ethernet, "0.0.0.0/0", "10.0.0.1", 0, 25),
	}
	excluded := []netip.Prefix{netip.MustParsePrefix("203.0.113.0/24")}

	specs := planBypassRoutes(rows, 999, excluded, false)
	if len(specs) != 1 || specs[0].InterfaceLUID != ethernet {
		t.Fatalf("planned %+v, want one route via Ethernet", specs)
	}
}

func TestARouteLeftOnAnotherNetworkIsReplaced(t *testing.T) {
	const wifi uint64 = 10
	excluded := netip.MustParsePrefix("203.0.113.0/24")
	onLink := routeRowSnapshot{InterfaceLUID: wifi, Destination: netip.MustParsePrefix("192.168.1.0/24"), NextHop: netip.IPv4Unspecified()}
	gateway := routeRowSnapshot{InterfaceLUID: wifi, Destination: netip.MustParsePrefix("0.0.0.0/0"), NextHop: netip.MustParseAddr("192.168.1.1")}
	left := func(hop string) routeRowSnapshot {
		return routeRowSnapshot{InterfaceLUID: wifi, Destination: excluded, NextHop: netip.MustParseAddr(hop), Metric: 1}
	}
	excludes := []netip.Prefix{excluded}

	old := []routeRowSnapshot{onLink, gateway, left("10.20.30.1")}
	if stale := staleBypassRoutes(old, 999, excludes); len(stale) != 1 {
		t.Errorf("found %d stale routes, want the one via an unreachable gateway", len(stale))
	}
	if specs := planBypassRoutes(old, 999, excludes, false); len(specs) != 1 || specs[0].NextHop != gateway.NextHop {
		t.Errorf("planned %+v, want a route via %s", specs, gateway.NextHop)
	}

	current := []routeRowSnapshot{onLink, gateway, left("192.168.1.1")}
	if stale := staleBypassRoutes(current, 999, excludes); len(stale) != 0 {
		t.Errorf("a route that still works was called stale: %+v", stale)
	}
	if specs := planBypassRoutes(current, 999, excludes, false); len(specs) != 0 {
		t.Errorf("planned %+v for a route that is already there", specs)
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
