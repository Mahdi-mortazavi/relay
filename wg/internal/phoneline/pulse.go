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
	// GoneAfter is when it counts as gone. A phone whose VPN has just changed can need most
	// of a minute to be back.
	GoneAfter = 60 * time.Second
)

// Pulse tells a phone that has stopped answering from one that has nothing to say, by
// what WireGuard has sent to it and let in from it. Whatever is let in counts, not only
// answers on the line. It counts beats and not the clock, so a PC that slept does not
// wake up to a phone it takes for gone.
type Pulse struct {
	rx, tx int64
	silent time.Duration
}

// Take is called every [Beat]. It returns how long the phone has been silent since
// something was sent to it, and whether to ask it now.
func (p *Pulse) Take(rx, tx int64) (silent time.Duration, ask bool) {
	switch {
	case rx != p.rx:
		p.rx, p.tx, p.silent = rx, tx, 0
	case tx != p.tx || p.silent > 0:
		p.tx = tx
		p.silent += Beat
	}
	return p.silent, p.silent >= askAfter && (p.silent-askAfter)%askAgain == 0
}
