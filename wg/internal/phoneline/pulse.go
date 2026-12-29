package phoneline

import "time"

// Beat is how often a [Pulse] is to be taken.
const Beat = time.Second

const (
	// Something was sent and nothing at all has come back for this long: ask.
	askAfter = 3 * time.Second
	askAgain = 2 * time.Second

	// QuietAfter is when the phone counts as not answering. It has been asked a few times
	// by then, so that a lossy link is not taken for a phone that is gone.
	QuietAfter = 12 * time.Second
	// GoneAfter is when it counts as gone. A phone whose VPN has just changed can wait 35 s
	// before it calls its helper, and that has to start and be found by the PC.
	GoneAfter = 90 * time.Second

	// The PC says hello every speakEvery, so an answer is due after this, whatever tx says:
	// a packet that could not be sent, with the PC's own Wi-Fi off, is not counted there.
	due = speakEvery + askAfter
)

// Pulse tells a phone that has stopped answering from one that has nothing to say, by
// what WireGuard has sent to it and let in from it. Whatever is let in counts, not only
// answers on the line. It counts beats and not the clock, so a PC that slept does not
// wake up to a phone it takes for gone.
type Pulse struct {
	rx, tx int64
	idle   time.Duration // since anything came
	silent time.Duration
}

// Take is called every [Beat]. It returns how long the phone has been silent since
// something was sent to it, and whether to ask it now.
func (p *Pulse) Take(rx, tx int64) (silent time.Duration, ask bool) {
	switch {
	case rx != p.rx:
		p.rx, p.tx, p.idle, p.silent = rx, tx, 0, 0
		return 0, false
	case tx != p.tx || p.silent > 0 || p.idle >= due:
		p.tx = tx
		p.silent += Beat
	}
	p.idle += Beat
	return p.silent, p.silent >= askAfter && (p.silent-askAfter)%askAgain == 0
}
