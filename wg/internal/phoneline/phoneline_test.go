package phoneline

import (
	"net"
	"sync/atomic"
	"testing"
	"time"
)

// connect is a PC and a phone with a UDP socket between them.
func connect(t *testing.T, onNetwork func()) (*Phone, *PC) {
	t.Helper()
	at, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	mine, err := net.DialUDP("udp4", nil, at.LocalAddr().(*net.UDPAddr))
	if err != nil {
		t.Fatal(err)
	}
	local := at.LocalAddr().(*net.UDPAddr)
	at.Close()
	theirs, err := net.DialUDP("udp4", local, mine.LocalAddr().(*net.UDPAddr))
	if err != nil {
		t.Fatal(err)
	}
	phone := &Phone{}
	go phone.Serve("10.13.37.2", theirs)
	pc := Open(func() (net.Conn, error) { return mine, nil }, onNetwork)
	t.Cleanup(func() { pc.Leave(); theirs.Close() })
	eventually(t, "the line opens", func() bool {
		phone.mu.Lock()
		defer phone.mu.Unlock()
		return len(phone.lines) == 1
	})
	return phone, pc
}

func eventually(t *testing.T, what string, is func() bool) {
	t.Helper()
	for deadline := time.Now().Add(10 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		if is() {
			return
		}
	}
	t.Fatalf("not in time: %s", what)
}

func TestThePcHearsThatSharingStopped(t *testing.T) {
	phone, pc := connect(t, func() {})
	phone.Goodbye()
	select {
	case <-pc.Stopped():
	case <-time.After(2 * time.Second):
		t.Fatal("the PC was not told")
	}
}

func TestThePhoneHearsThatThePcLeft(t *testing.T) {
	phone, pc := connect(t, func() {})
	before := time.Now().Unix()
	if phone.HasLeft("10.13.37.2", before) {
		t.Fatal("it left before it said so")
	}
	pc.Leave()
	eventually(t, "the phone knows", func() bool { return phone.HasLeft("10.13.37.2", before) })
	if phone.HasLeft("10.13.37.3", before) {
		t.Fatal("another PC was taken for the one that left")
	}
	if phone.HasLeft("10.13.37.2", time.Now().Unix()+2) {
		t.Fatal("a PC that shook hands since is there")
	}
}

func TestAChangeOfNetworkIsToldOnceEach(t *testing.T) {
	var told atomic.Int32
	phone, _ := connect(t, func() { told.Add(1) })
	time.Sleep(200 * time.Millisecond) // The answer to its first hello.
	phone.NetworkChanged()
	eventually(t, "the PC is told", func() bool { return told.Load() == 1 })
	time.Sleep(2500 * time.Millisecond) // It is sent three times.
	if n := told.Load(); n != 1 {
		t.Fatalf("one change was taken for %d", n)
	}
	phone.NetworkChanged()
	eventually(t, "the PC is told again", func() bool { return told.Load() == 2 })
}

func TestAPhoneWithNobodyOnTheLineIsNotHeldUp(t *testing.T) {
	started := time.Now()
	(&Phone{}).Goodbye()
	if time.Since(started) > goodbyePause {
		t.Fatal("it waited for nobody")
	}
}

func TestAPhoneThatNeverAnswersIsLeftAlone(t *testing.T) {
	mine, theirs := net.Pipe()
	defer theirs.Close()
	var hellos atomic.Int32
	go func() {
		buf := make([]byte, maxMessage)
		for {
			if _, err := theirs.Read(buf); err != nil {
				return
			}
			hellos.Add(1)
		}
	}()
	pc := Open(func() (net.Conn, error) { return mine, nil }, func() {})
	defer pc.Leave()
	eventually(t, "it asks", func() bool { return hellos.Load() == 2 })
	time.Sleep((asks + 1) * askEvery)
	if n := hellos.Load(); n != asks {
		t.Fatalf("it asked %d times, want %d", n, asks)
	}
}
