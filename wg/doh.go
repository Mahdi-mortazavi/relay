package relaywg

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

const dnsInterceptTimeout = 8 * time.Second

type dnsConfig struct {
	customDNS string
	dohURL    string
	client    *http.Client
	newClient func() *http.Client
}

// tunnelDNS intercepts DNS queries addressed to Relay's tunnel resolver (port 53)
// and resolves them via either an in-tunnel DoH endpoint or a custom DNS IP,
// dialing outbound exclusively through the netTun's active upstream.
type tunnelDNS struct {
	mu  sync.RWMutex
	cfg *dnsConfig
}

func newTunnelDNS() *tunnelDNS {
	return &tunnelDNS{}
}

func (t *tunnelDNS) configure(customDNS, dohURL string, dial func(network, address string) (net.Conn, error)) error {
	customDNS = strings.TrimSpace(customDNS)
	dohURL = strings.TrimSpace(dohURL)

	if customDNS == "" && dohURL == "" {
		t.replace(nil)
		return nil
	}

	var normalizedDNS string
	if customDNS != "" {
		var err error
		normalizedDNS, err = normalizeDNSAddr(customDNS)
		if err != nil {
			return err
		}
	}

	t.mu.RLock()
	same := t.cfg != nil && t.cfg.customDNS == normalizedDNS && t.cfg.dohURL == dohURL
	t.mu.RUnlock()
	if same {
		return nil // Keeps the DoH connection, which costs a handshake to replace.
	}

	cfg := &dnsConfig{customDNS: normalizedDNS, dohURL: dohURL}
	if dohURL != "" {
		u, err := url.Parse(dohURL)
		if err != nil || u.Scheme != "https" || u.Host == "" {
			return fmt.Errorf("relaywg: invalid DoH URL %q (must be https://...)", dohURL)
		}
		dialContext := func(ctx context.Context, network, addr string) (net.Conn, error) {
			host, port, err := net.SplitHostPort(addr)
			if err != nil {
				return nil, err
			}
			if ip := net.ParseIP(host); ip != nil {
				return dial(network, net.JoinHostPort(ip.String(), port))
			}
			// Bootstrap hostname via customDNS (or standard DNS through upstream)
			bootstrapDNS := normalizedDNS
			if bootstrapDNS == "" {
				bootstrapDNS = "1.1.1.1:53"
			}
			resolved, err := lookupHostAOrAAAA(ctx, dial, bootstrapDNS, host)
			if err != nil {
				return nil, err
			}
			return dial(network, net.JoinHostPort(resolved, port))
		}
		cfg.newClient = func() *http.Client {
			return &http.Client{
				Transport: &http.Transport{
					DialContext:         dialContext,
					ForceAttemptHTTP2:   true,
					IdleConnTimeout:     30 * time.Second,
					TLSHandshakeTimeout: 8 * time.Second,
				},
				Timeout: dnsInterceptTimeout,
			}
		}
		cfg.client = cfg.newClient()
	}

	t.replace(cfg)
	return nil
}

// replace swaps the configuration and lets go of the old one's connections.
func (t *tunnelDNS) replace(cfg *dnsConfig) {
	t.mu.Lock()
	old := t.cfg
	t.cfg = cfg
	t.mu.Unlock()
	if old != nil && old.client != nil {
		old.client.CloseIdleConnections()
	}
}

// reroute makes the next DoH query dial again. A busy HTTP/2 connection never
// goes idle, so without this DNS would stay on the route it was opened on
// while everything else moved to the new one.
func (t *tunnelDNS) reroute() {
	if t == nil {
		return
	}
	t.mu.RLock()
	cfg := t.cfg
	t.mu.RUnlock()
	if cfg == nil || cfg.newClient == nil {
		return
	}
	next := *cfg
	next.client = cfg.newClient()
	t.replace(&next)
}

func (t *tunnelDNS) active() bool {
	if t == nil {
		return false
	}
	t.mu.RLock()
	has := t.cfg != nil
	t.mu.RUnlock()
	return has
}

func (t *tunnelDNS) hasDoH() bool {
	if t == nil {
		return false
	}
	t.mu.RLock()
	has := t.cfg != nil && t.cfg.dohURL != ""
	t.mu.RUnlock()
	return has
}

// resolveWire answers one query. network is what the PC asked over: a TCP
// question is a retry of a truncated UDP answer, so it has to go out over TCP.
func (t *tunnelDNS) resolveWire(ctx context.Context, network string, query []byte, dial func(network, address string) (net.Conn, error)) ([]byte, error) {
	t.mu.RLock()
	cfg := t.cfg
	t.mu.RUnlock()
	if cfg == nil {
		return nil, errors.New("relaywg: tunnel DNS override not configured")
	}
	if len(query) < 12 || len(query) > 4096 {
		return nil, errors.New("relaywg: malformed DNS query size")
	}

	if cfg.dohURL != "" && cfg.client != nil {
		// No fallback to customDNS: someone who chose encrypted DNS must not get
		// plain DNS because the encrypted one was blocked. With DoH on, customDNS
		// only finds the DoH server.
		return queryDoH(ctx, cfg.client, cfg.dohURL, query)
	}
	if cfg.customDNS != "" {
		if network == "tcp" {
			return queryTCPWire(ctx, dial, cfg.customDNS, query)
		}
		return queryUDPWire(ctx, dial, cfg.customDNS, query)
	}
	return nil, errors.New("relaywg: no DNS resolver configured")
}

func (t *tunnelDNS) serveUDP(tun *netTun, clientConn net.Conn, entry *flowEntry) {
	var wg sync.WaitGroup
	defer tun.flows.finish(entry)
	defer wg.Wait()
	defer clientConn.Close()

	buf := make([]byte, 4096)
	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(udpIdleTimeout))
		n, err := clientConn.Read(buf)
		if err != nil {
			return
		}
		if n == 0 {
			continue
		}
		tun.flows.addUp(entry, int64(n))
		if err := tun.limiter.consume(tun.ctx, dirUp, n); err != nil {
			return
		}

		q := make([]byte, n)
		copy(q, buf[:n])
		wg.Add(1)
		go func(payload []byte) {
			defer wg.Done()
			ctx, cancel := context.WithTimeout(tun.ctx, dnsInterceptTimeout)
			defer cancel()
			ans, err := t.resolveWire(ctx, "udp", payload, tun.dial)
			if err != nil || len(ans) == 0 {
				return
			}
			ans = fitUDP(payload, ans)
			if err := tun.limiter.consume(tun.ctx, dirDown, len(ans)); err != nil {
				return
			}
			tun.flows.addDown(entry, int64(len(ans)))
			_, _ = clientConn.Write(ans)
		}(q)
	}
}

// fitUDP is answer, or the question with the truncated bit when answer is longer
// than the PC said it takes over UDP. A DoH server has no such limit, and a PC that
// is not told to ask again over TCP is left with an answer it cannot use.
func fitUDP(query, answer []byte) []byte {
	if len(answer) <= 512 {
		return answer
	}
	limit := 512
	var p dnsmessage.Parser
	if _, err := p.Start(query); err != nil {
		return answer
	}
	question, err := p.Question()
	if err != nil {
		return answer
	}
	if p.SkipAllQuestions() == nil && p.SkipAllAnswers() == nil && p.SkipAllAuthorities() == nil {
		for {
			h, err := p.AdditionalHeader()
			if err != nil {
				break
			}
			if h.Type == dnsmessage.TypeOPT {
				limit = max(limit, int(h.Class))
			}
			if p.SkipAdditional() != nil {
				break
			}
		}
	}
	if len(answer) <= limit {
		return answer
	}
	var said dnsmessage.Parser
	header, err := said.Start(answer)
	if err != nil {
		return answer
	}
	header.Truncated = true
	cut, err := (&dnsmessage.Message{Header: header, Questions: []dnsmessage.Question{question}}).Pack()
	if err != nil {
		return answer
	}
	return cut
}

func (t *tunnelDNS) serveTCP(tun *netTun, clientConn net.Conn, entry *flowEntry) {
	defer clientConn.Close()
	defer tun.flows.finish(entry)

	var lenBuf [2]byte
	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(tcpIdleTimeout))
		if _, err := io.ReadFull(clientConn, lenBuf[:]); err != nil {
			return
		}
		qLen := int(binary.BigEndian.Uint16(lenBuf[:]))
		if qLen < 12 || qLen > 8192 {
			return
		}
		query := make([]byte, qLen)
		if _, err := io.ReadFull(clientConn, query); err != nil {
			return
		}
		tun.flows.addUp(entry, int64(qLen+2))
		if err := tun.limiter.consume(tun.ctx, dirUp, qLen+2); err != nil {
			return
		}

		ctx, cancel := context.WithTimeout(tun.ctx, dnsInterceptTimeout)
		ans, err := t.resolveWire(ctx, "tcp", query, tun.dial)
		cancel()
		if err != nil || len(ans) == 0 || len(ans) > 65535 {
			return
		}
		if err := tun.limiter.consume(tun.ctx, dirDown, len(ans)+2); err != nil {
			return
		}
		tun.flows.addDown(entry, int64(len(ans)+2))

		var outLen [2]byte
		binary.BigEndian.PutUint16(outLen[:], uint16(len(ans)))
		if _, err := clientConn.Write(outLen[:]); err != nil {
			return
		}
		if _, err := clientConn.Write(ans); err != nil {
			return
		}
	}
}

func queryDoH(ctx context.Context, client *http.Client, endpoint string, wireQuery []byte) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(wireQuery))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Accept", "application/dns-message")

	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("relaywg: DoH HTTP status %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 65535))
	if err != nil {
		return nil, err
	}
	if len(body) < 12 {
		return nil, errors.New("relaywg: truncated DoH DNS response")
	}
	return body, nil
}

func queryUDPWire(ctx context.Context, dial func(network, address string) (net.Conn, error), server string, query []byte) ([]byte, error) {
	conn, err := dial("udp", server)
	if err != nil {
		return nil, err
	}
	defer conn.Close()

	if deadline, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(deadline)
	} else {
		_ = conn.SetDeadline(time.Now().Add(dnsInterceptTimeout))
	}
	if _, err := conn.Write(query); err != nil {
		return nil, err
	}
	buf := make([]byte, 4096)
	n, err := conn.Read(buf)
	if err != nil {
		return nil, err
	}
	if n < 12 {
		return nil, errors.New("relaywg: truncated UDP DNS response")
	}
	return buf[:n], nil
}

func queryTCPWire(ctx context.Context, dial func(network, address string) (net.Conn, error), server string, query []byte) ([]byte, error) {
	conn, err := dial("tcp", server)
	if err != nil {
		return nil, err
	}
	defer conn.Close()

	deadline, ok := ctx.Deadline()
	if !ok {
		deadline = time.Now().Add(dnsInterceptTimeout)
	}
	_ = conn.SetDeadline(deadline)
	if _, err := conn.Write(append(binary.BigEndian.AppendUint16(nil, uint16(len(query))), query...)); err != nil {
		return nil, err
	}
	var size [2]byte
	if _, err := io.ReadFull(conn, size[:]); err != nil {
		return nil, err
	}
	answer := make([]byte, binary.BigEndian.Uint16(size[:]))
	if _, err := io.ReadFull(conn, answer); err != nil {
		return nil, err
	}
	if len(answer) < 12 {
		return nil, errors.New("relaywg: truncated TCP DNS response")
	}
	return answer, nil
}

func normalizeDNSAddr(raw string) (string, error) {
	if ip := net.ParseIP(raw); ip != nil {
		return net.JoinHostPort(ip.String(), "53"), nil
	}
	host, port, err := net.SplitHostPort(raw)
	if err != nil {
		return "", fmt.Errorf("relaywg: invalid DNS server %q: %w", raw, err)
	}
	if net.ParseIP(host) == nil {
		return "", fmt.Errorf("relaywg: DNS server host %q must be an IP address", host)
	}
	return net.JoinHostPort(host, port), nil
}

// lookupHostAOrAAAA performs a minimal RFC 1035 A lookup using the upstream tunnel
// so DoH server hostnames like dns.google resolve inside the phone's own VPN.
func lookupHostAOrAAAA(ctx context.Context, dial func(network, address string) (net.Conn, error), dnsServer, host string) (string, error) {
	q := buildSimpleAQuery(host, 0x4242)
	ans, err := queryUDPWire(ctx, dial, dnsServer, q)
	if err != nil {
		return "", err
	}
	ip := extractFirstA(ans)
	if ip == nil {
		return "", fmt.Errorf("relaywg: could not resolve DoH host %q via %s", host, dnsServer)
	}
	return ip.String(), nil
}

func buildSimpleAQuery(name string, id uint16) []byte {
	var b bytes.Buffer
	var hdr [12]byte
	binary.BigEndian.PutUint16(hdr[0:2], id)
	binary.BigEndian.PutUint16(hdr[2:4], 0x0100) // RD=1
	binary.BigEndian.PutUint16(hdr[4:6], 1)      // QDCOUNT=1
	b.Write(hdr[:])
	for _, label := range strings.Split(strings.TrimSuffix(name, "."), ".") {
		if len(label) == 0 || len(label) > 63 {
			continue
		}
		b.WriteByte(byte(len(label)))
		b.WriteString(label)
	}
	b.WriteByte(0)
	b.Write([]byte{0x00, 0x01, 0x00, 0x01}) // TYPE=A, CLASS=IN
	return b.Bytes()
}

func extractFirstA(msg []byte) net.IP {
	if len(msg) < 12 {
		return nil
	}
	qdCount := int(binary.BigEndian.Uint16(msg[4:6]))
	anCount := int(binary.BigEndian.Uint16(msg[6:8]))
	off := 12
	for i := 0; i < qdCount; i++ {
		off = skipDNSName(msg, off)
		if off < 0 || off+4 > len(msg) {
			return nil
		}
		off += 4
	}
	for i := 0; i < anCount; i++ {
		off = skipDNSName(msg, off)
		if off < 0 || off+10 > len(msg) {
			return nil
		}
		typ := binary.BigEndian.Uint16(msg[off : off+2])
		rdlen := int(binary.BigEndian.Uint16(msg[off+8 : off+10]))
		off += 10
		if off+rdlen > len(msg) {
			return nil
		}
		if typ == 1 && rdlen == 4 {
			return net.IPv4(msg[off], msg[off+1], msg[off+2], msg[off+3])
		}
		off += rdlen
	}
	return nil
}

func skipDNSName(msg []byte, off int) int {
	for i := 0; i < len(msg); i++ {
		if off >= len(msg) {
			return -1
		}
		l := int(msg[off])
		if l == 0 {
			return off + 1
		}
		if l&0xC0 == 0xC0 {
			if off+2 > len(msg) {
				return -1
			}
			return off + 2
		}
		off += 1 + l
	}
	return -1
}
