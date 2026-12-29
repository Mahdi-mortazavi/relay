package phoneline

import (
	"testing"
	"time"
)

func TestAPhoneWithNothingToSayIsNotSilent(t *testing.T) {
	var p Pulse
	p.Take(100, 100)
	for beat := range 300 {
		// The PC's hello and its answer.
		sign := int64(100 + beat/int(speakEvery/Beat))
		if silent, ask := p.Take(sign, sign); silent != 0 || ask {
			t.Fatalf("it answers every hello, and it is %v silent, ask %v", silent, ask)
		}
	}
}

func TestAPcThatCannotEvenSendNoticesToo(t *testing.T) {
	var p Pulse
	p.Take(100, 100)
	for beat := 1; beat <= 40; beat++ { // Its Wi-Fi is off: nothing is counted as sent.
		if silent, _ := p.Take(100, 100); silent >= QuietAfter {
			if beat < 30 {
				t.Errorf("too soon, after %d s", beat)
			}
			return
		}
	}
	t.Fatal("it was never noticed")
}

func TestAPhoneThatDoesNotAnswerIsAskedAndThenQuiet(t *testing.T) {
	var p Pulse
	p.Take(100, 100)
	asked, quietAt := 0, 0
	tx := int64(101) // One packet, and then only what Relay asks.
	for beat := 1; beat <= int(GoneAfter/Beat); beat++ {
		silent, ask := p.Take(100, tx)
		if ask {
			asked++
			tx += 50
		}
		if quietAt == 0 && silent >= QuietAfter {
			quietAt = beat
			if asked < 4 {
				t.Errorf("it was asked only %d times before it counted as quiet", asked)
			}
		}
		if (silent >= GoneAfter) != (beat == int(GoneAfter/Beat)) {
			t.Errorf("after %d s: silent %v", beat, silent)
		}
	}
	if quietAt != int(QuietAfter/time.Second) {
		t.Errorf("quiet after %d s", quietAt)
	}
	if silent, _ := p.Take(101, tx); silent != 0 {
		t.Errorf("it is back, and %v silent", silent)
	}
}

func TestAnyAnswerCounts(t *testing.T) {
	var p Pulse
	rx := int64(0)
	for i := range int64(600) {
		if i%10 == 9 { // One packet of ten seconds' worth gets through.
			rx++
		}
		if silent, _ := p.Take(rx, i); silent >= QuietAfter {
			t.Fatalf("a phone that answers now and then counts as quiet, %d s in", i)
		}
	}
}

func TestAPcThatSendsNothingIsSilentForThePhone(t *testing.T) {
	const pc = "10.13.37.2"
	at := time.Now()
	look := func(p *Phone, rx int64, every, total time.Duration) (silent bool) {
		for end := at.Add(total); at.Before(end); at = at.Add(every) {
			silent = p.isSilent(pc, rx, at)
		}
		return silent
	}
	if look(&Phone{}, 5, time.Second, 10*time.Minute) {
		t.Fatal("an older PC, which never speaks, was taken for one that is gone")
	}
	p := &Phone{signs: map[string]*sign{pc: {}}}
	if look(p, 5, time.Second, 44*time.Second) {
		t.Fatal("too soon")
	}
	if !look(p, 5, time.Second, 5*time.Second) {
		t.Fatal("it was not noticed")
	}
	if look(p, 6, time.Second, time.Second) {
		t.Fatal("it is back")
	}
	at = at.Add(time.Hour) // The phone slept.
	if look(p, 6, time.Second, 10*time.Second) {
		t.Fatal("the phone's own sleep was held against the PC")
	}
}
