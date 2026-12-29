// Package phoneline is what the two ends of a tunnel tell each other about the
// session itself (ADR-0019): that one of them is leaving, and that the phone's own
// internet now goes another way.
//
// It is UDP inside the tunnel, between the PC and the phone's tunnel address, so
// WireGuard has already said who is speaking. Neither end needs the other to have it:
// a PC that is not answered stops asking, and without it everything works as before,
// only later. The PC opens the line, because its firewall lets answers in and nothing else.
package phoneline

import (
	"fmt"
	"net"
	"strings"
	"sync"
	"time"
)

// Port is on the phone's tunnel address, where nothing else listens.
const Port = 47657

const (
	hello   = "relay1 hi"
	bye     = "relay1 bye"
	network = "relay1 net " // and how often the phone has changed network

	maxMessage = 64

	// A PC speaks this often once it has been answered, and a line is dropped after
	// several of them.
	speakEvery = 20 * time.Second
	quiet      = 90 * time.Second
	// Before that it asks a few times. A phone with an older Relay never answers.
	askEvery = 3 * time.Second
	asks     = 5

	// A PC sends something at least every speakEvery, so this is two in a row and more.
	silence    = 45 * time.Second
	lookedAway = 15 * time.Second

	// A goodbye is said more than once, since nothing answers it.
	goodbyes     = 3
	goodbyePause = 30 * time.Millisecond
)

// Phone is the phone's end. The zero value is ready.
type Phone struct {
	mu    sync.Mutex
	lines map[string]net.Conn
	left  map[string]time.Time
	signs map[string]*sign // of every PC that has spoken and not left
	seq   int
}

// sign is the last time anything came from a PC.
type sign struct {
	rx         int64
	at, looked time.Time
}

// Serve talks to the PC at client, its tunnel address, until the line goes quiet.
func (p *Phone) Serve(client string, conn net.Conn) {
	defer func() {
		p.mu.Lock()
		if p.lines[client] == conn {
			delete(p.lines, client)
		}
		p.mu.Unlock()
		conn.Close()
	}()
	buf := make([]byte, maxMessage)
	for {
		_ = conn.SetReadDeadline(time.Now().Add(quiet))
		n, err := conn.Read(buf)
		if err != nil {
			return
		}
		switch string(buf[:n]) {
		case hello:
			p.mu.Lock()
			if p.lines == nil {
				p.lines = map[string]net.Conn{}
			}
			p.lines[client] = conn
			delete(p.left, client)
			if p.signs == nil {
				p.signs = map[string]*sign{}
			}
			if p.signs[client] == nil {
				p.signs[client] = &sign{}
			}
			seq := p.seq
			p.mu.Unlock()
			_, _ = conn.Write([]byte(fmt.Sprint(network, seq)))
		case bye:
			p.mu.Lock()
			if p.left == nil {
				p.left = map[string]time.Time{}
			}
			p.left[client] = time.Now()
			delete(p.signs, client)
			p.mu.Unlock()
			return
		}
	}
}

// NetworkChanged tells every PC, a few times over. One that misses them all hears it
// with the answer to its next hello.
func (p *Phone) NetworkChanged() {
	p.mu.Lock()
	p.seq++
	seq := p.seq
	p.mu.Unlock()
	go func() {
		for range 3 {
			p.say(fmt.Sprint(network, seq))
			time.Sleep(time.Second)
		}
	}()
}

// Goodbye tells every PC that sharing has stopped, and returns once it has been sent.
func (p *Phone) Goodbye() {
	for range goodbyes {
		if !p.say(bye) {
			return
		}
		time.Sleep(goodbyePause)
	}
	p.mu.Lock()
	p.lines = nil
	p.mu.Unlock()
}

// HasLeft reports whether the PC at client said goodbye and has not been back since.
func (p *Phone) HasLeft(client string, lastHandshake int64) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	at, left := p.left[client]
	return left && lastHandshake <= at.Unix()
}

// IsSilent reports whether a PC that speaks has sent nothing at all for a while: its lid
// was closed, or it is out of reach, and it could not say goodbye. rx is what WireGuard
// has let in from it. It is meant to be asked every few seconds, and a gap between two
// questions, as when the phone slept, is not held against the PC.
func (p *Phone) IsSilent(client string, rx int64) bool { return p.isSilent(client, rx, time.Now()) }

func (p *Phone) isSilent(client string, rx int64, now time.Time) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	s := p.signs[client]
	if s == nil {
		return false
	}
	if rx != s.rx || s.at.IsZero() || (now.Sub(s.looked) > lookedAway && s.looked.Sub(s.at) <= silence) {
		s.rx, s.at = rx, now
	}
	s.looked = now
	return now.Sub(s.at) > silence
}

func (p *Phone) say(message string) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	for _, conn := range p.lines {
		_, _ = conn.Write([]byte(message))
	}
	return len(p.lines) > 0
}

// PC is the PC's end.
type PC struct {
	mu      sync.Mutex
	conn    net.Conn
	gone    bool
	known   bool // the phone has answered, so silence means something
	stopped chan struct{}
	once    sync.Once
	heard   chan struct{}
}

// Open starts talking over the socket dial opens. onNetwork runs each time the phone's
// internet has taken another way since the last time.
func Open(dial func() (net.Conn, error), onNetwork func()) *PC {
	pc := &PC{stopped: make(chan struct{}), heard: make(chan struct{}, 1)}
	go pc.run(dial, onNetwork)
	return pc
}

// Stopped is closed when the phone says that it has stopped sharing.
func (pc *PC) Stopped() <-chan struct{} { return pc.stopped }

// Speak says hello now, so that the phone knows where this PC is and answers.
func (pc *PC) Speak() { pc.say(hello) }

// Answers reports whether this phone answers on the line at all. An older Relay does not.
func (pc *PC) Answers() bool {
	pc.mu.Lock()
	defer pc.mu.Unlock()
	return pc.known
}

// Leave tells the phone that this PC is going, and returns once it has been sent.
func (pc *PC) Leave() {
	for range goodbyes {
		if !pc.say(bye) {
			break
		}
		time.Sleep(goodbyePause)
	}
	pc.mu.Lock()
	defer pc.mu.Unlock()
	pc.gone = true
	if pc.conn != nil {
		pc.conn.Close()
		pc.conn = nil
	}
}

func (pc *PC) say(message string) bool {
	pc.mu.Lock()
	defer pc.mu.Unlock()
	if pc.conn == nil {
		return false
	}
	_, _ = pc.conn.Write([]byte(message))
	return true
}

func (pc *PC) run(dial func() (net.Conn, error), onNetwork func()) {
	answered := false
	for try := 0; answered || try < asks; try++ {
		pc.mu.Lock()
		if pc.gone {
			pc.mu.Unlock()
			return
		}
		if pc.conn == nil {
			// The address of a new adapter can take a moment.
			if conn, err := dial(); err == nil {
				pc.conn = conn
				go pc.listen(conn, onNetwork)
			}
		}
		pc.mu.Unlock()
		pc.Speak()

		wait := askEvery
		if answered {
			wait = speakEvery
		}
		select {
		case <-pc.heard:
			if !answered {
				answered = true
				time.Sleep(askEvery)
			} else {
				time.Sleep(wait)
			}
		case <-pc.stopped:
			return
		case <-time.After(wait):
		}
	}
}

func (pc *PC) listen(conn net.Conn, onNetwork func()) {
	buf := make([]byte, maxMessage)
	last := ""
	for {
		n, err := conn.Read(buf)
		if err != nil {
			pc.mu.Lock()
			closed := pc.gone || pc.conn != conn
			pc.mu.Unlock()
			if closed {
				return
			}
			// Windows reports a refusal from the far end on the next read.
			time.Sleep(time.Second)
			continue
		}
		message := string(buf[:n])
		if message == bye {
			pc.once.Do(func() { close(pc.stopped) })
			return
		}
		seq, ok := strings.CutPrefix(message, network)
		if !ok {
			continue
		}
		pc.mu.Lock()
		pc.known = true
		pc.mu.Unlock()
		select {
		case pc.heard <- struct{}{}:
		default:
		}
		if last != "" && seq != last {
			onNetwork()
		}
		last = seq
	}
}
