package main

import (
	"net/netip"

	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

// lastResortMetric keeps the tunnel's default route below everyone else's. See
// [tunnelRoutesAround].
const lastResortMetric = 9999

// tunnelRoutesAround is the adapter's routes with the excluded ranges left out, so
// they go where they would go without Relay.
//
// Every route is on the tunnel's own adapter and ends with it. There used to be
// routes for the excluded ranges on the physical adapter instead, and nothing
// removed those when this process was killed.
//
// A default route that was cut up stays as well, as the last resort: Windows calls
// a network without one a network without internet, and so do programs that ask it.
func tunnelRoutesAround(routes, excluded []netip.Prefix, nextHop netip.Addr) []*winipcfg.RouteData {
	var out []*winipcfg.RouteData
	for _, route := range routes {
		pieces := []netip.Prefix{route.Masked()}
		for _, hole := range excluded {
			// A route as narrow as the exclusion is one that was asked for by
			// itself, like the resolver's.
			if route.Contains(hole.Addr()) && route.Bits() < hole.Bits() {
				pieces = cutOut(pieces, hole.Masked())
			}
		}
		for _, piece := range pieces {
			out = append(out, &winipcfg.RouteData{Destination: piece, NextHop: nextHop})
		}
		if route.Bits() == 0 && len(pieces) > 1 {
			out = append(out, &winipcfg.RouteData{Destination: route.Masked(), NextHop: nextHop, Metric: lastResortMetric})
		}
	}
	return out
}

// cutOut returns prefixes that cover what [pieces] do, except [hole].
func cutOut(pieces []netip.Prefix, hole netip.Prefix) []netip.Prefix {
	var out []netip.Prefix
	for _, piece := range pieces {
		if !piece.Overlaps(hole) {
			out = append(out, piece)
			continue
		}
		for piece.Bits() < hole.Bits() {
			low, high := halves(piece)
			if low.Contains(hole.Addr()) {
				piece, out = low, append(out, high)
			} else {
				piece, out = high, append(out, low)
			}
		}
	}
	return out
}

func halves(p netip.Prefix) (low, high netip.Prefix) {
	bytes := p.Addr().AsSlice()
	bytes[p.Bits()/8] |= 0x80 >> (p.Bits() % 8)
	upper, _ := netip.AddrFromSlice(bytes)
	return netip.PrefixFrom(p.Addr(), p.Bits()+1), netip.PrefixFrom(upper, p.Bits()+1)
}
