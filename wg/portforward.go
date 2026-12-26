package relaywg

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
)

// InboundForwardRule represents one active LAN/phone-to-PC port forward.
type InboundForwardRule struct {
	ListenIP   string `json:"listenIp"`
	ListenPort int    `json:"listenPort"`
	TargetIP   string `json:"targetIp"`
	TargetPort int    `json:"targetPort"`
	Proto      string `json:"proto"`
}

type activeForwardKey struct {
	port  int
	proto string
}

type activeForward struct {
	rule  InboundForwardRule
	close func()
}

type portForwardManager struct {
	tun    *netTun
	mu     sync.Mutex
	rules  map[activeForwardKey]*activeForward
	closed bool
}

// maxForwardUDPPeers bounds how many outside senders one UDP forward serves at
// once. Each holds a socket and a 64 KB buffer, and a source address is free to
// forge.
const maxForwardUDPPeers = 256

// maxForwardTCPConns is the same bound for one TCP forward. The rest are closed.
const maxForwardTCPConns = 256

func newPortForwardManager(tun *netTun) *portForwardManager {
	return &portForwardManager{
		tun:   tun,
		rules: make(map[activeForwardKey]*activeForward),
	}
}

func (m *portForwardManager) add(listenIP string, listenPort int, targetIP string, targetPort int, proto string) error {
	if m == nil || m.tun == nil || m.tun.stack == nil {
		return fmt.Errorf("relaywg: tunnel stack not ready")
	}
	if listenPort < 1 || listenPort > 65535 || targetPort < 1 || targetPort > 65535 {
		return fmt.Errorf("relaywg: port out of range (%d -> %d)", listenPort, targetPort)
	}
	// A single address, never all of them: the phone also has a mobile address
	// and often a VPN one, and a port opened for the LAN must not open there.
	listen := net.ParseIP(strings.TrimSpace(listenIP))
	if listen == nil || listen.IsUnspecified() {
		return fmt.Errorf("relaywg: a forward needs one address to listen on, not %q", listenIP)
	}
	ip := net.ParseIP(strings.TrimSpace(targetIP))
	if ip == nil {
		return fmt.Errorf("relaywg: invalid target IP %q", targetIP)
	}
	proto = strings.ToLower(strings.TrimSpace(proto))
	if proto == "" {
		proto = "tcp"
	}
	if proto == "both" {
		if err := m.add(listenIP, listenPort, targetIP, targetPort, "tcp"); err != nil {
			return err
		}
		if err := m.add(listenIP, listenPort, targetIP, targetPort, "udp"); err != nil {
			_ = m.remove(listenPort, "tcp")
			return err
		}
		return nil
	}
	if proto != "tcp" && proto != "udp" {
		return fmt.Errorf("relaywg: unsupported protocol %q (use tcp, udp, or both)", proto)
	}

	var netProto tcpip.NetworkProtocolNumber
	var targetAddr tcpip.Address
	if v4 := ip.To4(); v4 != nil {
		netProto = ipv4.ProtocolNumber
		targetAddr = tcpip.AddrFrom4Slice(v4)
	} else {
		netProto = ipv6.ProtocolNumber
		targetAddr = tcpip.AddrFrom16Slice(ip.To16())
	}

	fullAddr := tcpip.FullAddress{
		NIC:  nicID,
		Addr: targetAddr,
		Port: uint16(targetPort),
	}
	rule := InboundForwardRule{
		ListenIP:   listen.String(),
		ListenPort: listenPort,
		TargetIP:   ip.String(),
		TargetPort: targetPort,
		Proto:      proto,
	}

	key := activeForwardKey{port: listenPort, proto: proto}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.closed {
		return fmt.Errorf("relaywg: the endpoint has stopped")
	}
	if old, ok := m.rules[key]; ok {
		if old.rule == rule {
			return nil
		}
		old.close()
		delete(m.rules, key)
	}

	// Cancelling ends the rule and every connection it accepted: removing a
	// forward has to cut off whoever is already in.
	ctx, stopFn := context.WithCancel(m.tun.ctx)
	address := net.JoinHostPort(rule.ListenIP, strconv.Itoa(listenPort))
	if proto == "tcp" {
		ln, err := net.Listen("tcp", address)
		if err != nil {
			stopFn()
			return fmt.Errorf("relaywg: listen tcp:%d failed: %w", listenPort, err)
		}
		// Closed here, so the port is free for whichever rule is added next.
		cancel := stopFn
		stopFn = func() { _ = ln.Close(); cancel() }
		go m.serveTCP(ctx, ln, fullAddr, netProto, rule)
	} else {
		pc, err := net.ListenPacket("udp", address)
		if err != nil {
			stopFn()
			return fmt.Errorf("relaywg: listen udp:%d failed: %w", listenPort, err)
		}
		cancel := stopFn
		stopFn = func() { _ = pc.Close(); cancel() }
		go m.serveUDP(pc, fullAddr, netProto, rule)
	}

	m.rules[key] = &activeForward{rule: rule, close: stopFn}
	return nil
}

func (m *portForwardManager) remove(listenPort int, proto string) error {
	if m == nil {
		return nil
	}
	proto = strings.ToLower(strings.TrimSpace(proto))
	m.mu.Lock()
	defer m.mu.Unlock()
	if proto == "" || proto == "both" {
		for _, p := range []string{"tcp", "udp"} {
			if af, ok := m.rules[activeForwardKey{port: listenPort, proto: p}]; ok {
				af.close()
				delete(m.rules, activeForwardKey{port: listenPort, proto: p})
			}
		}
		return nil
	}
	if af, ok := m.rules[activeForwardKey{port: listenPort, proto: proto}]; ok {
		af.close()
		delete(m.rules, activeForwardKey{port: listenPort, proto: proto})
	}
	return nil
}

func (m *portForwardManager) closeAll() {
	if m == nil {
		return
	}
	m.mu.Lock()
	m.closed = true
	for k, af := range m.rules {
		af.close()
		delete(m.rules, k)
	}
	m.mu.Unlock()
}

func (m *portForwardManager) listJSON() string {
	if m == nil {
		return "[]"
	}
	m.mu.Lock()
	rules := make([]InboundForwardRule, 0, len(m.rules))
	for _, af := range m.rules {
		rules = append(rules, af.rule)
	}
	m.mu.Unlock()
	sort.Slice(rules, func(i, j int) bool {
		if rules[i].ListenPort != rules[j].ListenPort {
			return rules[i].ListenPort < rules[j].ListenPort
		}
		return rules[i].Proto < rules[j].Proto
	})
	raw, err := json.Marshal(rules)
	if err != nil {
		return "[]"
	}
	return string(raw)
}

func (m *portForwardManager) serveTCP(ctx context.Context, ln net.Listener, target tcpip.FullAddress, netProto tcpip.NetworkProtocolNumber, rule InboundForwardRule) {
	slots := make(chan struct{}, maxForwardTCPConns)
	for {
		external, err := ln.Accept()
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil {
			// Out of descriptors, most likely. The rule is still listed as open.
			time.Sleep(100 * time.Millisecond)
			continue
		}
		select {
		case slots <- struct{}{}:
		default:
			_ = external.Close()
			continue
		}
		go func(ext net.Conn) {
			defer func() { <-slots }()
			if err := m.tun.limiter.checkQuota(); err != nil {
				_ = ext.Close()
				return
			}
			dialCtx, cancel := context.WithTimeout(ctx, dialTimeout)
			tunConn, err := gonet.DialContextTCP(dialCtx, m.tun.stack, target, netProto)
			cancel()
			if err != nil {
				_ = ext.Close()
				return
			}
			defer context.AfterFunc(ctx, func() { _ = ext.Close(); _ = tunConn.Close() })()
			label := fmt.Sprintf("in:%s:%d->%s:%d", rule.Proto, rule.ListenPort, rule.TargetIP, rule.TargetPort)
			entry := m.tun.flows.start("tcp-in", connClientLabel(ext), label)
			defer m.tun.flows.finish(entry)
			forwardTracked(tunConn, ext, tcpIdleTimeout, ctx, m.tun.flows, m.tun.limiter, entry)
		}(external)
	}
}

func (m *portForwardManager) serveUDP(pc net.PacketConn, target tcpip.FullAddress, netProto tcpip.NetworkProtocolNumber, rule InboundForwardRule) {
	type udpPeer struct {
		conn  *gonet.UDPConn
		seen  activity
		entry *flowEntry
	}
	var (
		mu    sync.Mutex
		peers = make(map[string]*udpPeer)
	)
	defer func() {
		mu.Lock()
		for _, p := range peers {
			_ = p.conn.Close()
		}
		mu.Unlock()
	}()

	buf := make([]byte, 64*1024)
	for {
		n, remoteAddr, err := pc.ReadFrom(buf)
		if err != nil {
			return
		}
		if err := m.tun.limiter.consume(m.tun.ctx, dirDown, n); err != nil {
			continue
		}

		key := remoteAddr.String()
		mu.Lock()
		peer, ok := peers[key]
		if !ok {
			if len(peers) >= maxForwardUDPPeers {
				mu.Unlock()
				continue
			}
			tunUDP, dialErr := gonet.DialUDP(m.tun.stack, nil, &target, netProto)
			if dialErr != nil {
				mu.Unlock()
				continue
			}
			label := fmt.Sprintf("in:%s:%d->%s:%d", rule.Proto, rule.ListenPort, rule.TargetIP, rule.TargetPort)
			clientHost := key
			if host, _, splitErr := net.SplitHostPort(key); splitErr == nil {
				clientHost = host
			}
			entry := m.tun.flows.start("udp-in", clientHost, label)
			peer = &udpPeer{conn: tunUDP, entry: entry}
			peer.seen.mark()
			peers[key] = peer
			go func(k string, addr net.Addr, p *udpPeer) {
				c, ent := p.conn, p.entry
				defer m.tun.flows.finish(ent)
				replyBuf := make([]byte, 64*1024)
				for {
					_ = c.SetReadDeadline(p.seen.last().Add(udpIdleTimeout))
					rn, rerr := c.Read(replyBuf)
					if rerr != nil {
						// A one-way flow is alive as long as the sender is.
						if timeout, ok := rerr.(net.Error); ok && timeout.Timeout() && p.seen.idleFor() < udpIdleTimeout {
							continue
						}
						mu.Lock()
						delete(peers, k)
						mu.Unlock()
						_ = c.Close()
						return
					}
					p.seen.mark()
					if err := m.tun.limiter.consume(m.tun.ctx, dirUp, rn); err != nil {
						continue
					}
					m.tun.flows.addUp(ent, int64(rn))
					_, _ = pc.WriteTo(replyBuf[:rn], addr)
				}
			}(key, remoteAddr, peer)
		}
		peer.seen.mark()
		mu.Unlock()

		if wn, werr := peer.conn.Write(buf[:n]); werr == nil && wn > 0 {
			m.tun.flows.addDown(peer.entry, int64(wn))
		}
	}
}
