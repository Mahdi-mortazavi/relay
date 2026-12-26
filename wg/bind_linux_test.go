package relaywg

import (
	"bytes"
	"net"
	"testing"
	"time"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/conn"
)

// heard opens the bind and passes on everything that reaches it over IPv4.
func heard(t *testing.T) (bind conn.Bind, port int, packets chan []byte, from chan conn.Endpoint) {
	t.Helper()
	bind = newResilientBind()
	receivers, got, err := bind.Open(0)
	if err != nil {
		t.Fatal(err)
	}
	packets, from = make(chan []byte, 256), make(chan conn.Endpoint, 256)
	done := make(chan struct{})
	go func() {
		defer close(done)
		bufs, sizes, eps := make([][]byte, bind.BatchSize()), make([]int, bind.BatchSize()), make([]conn.Endpoint, bind.BatchSize())
		for i := range bufs {
			bufs[i] = make([]byte, 1<<16)
		}
		for {
			n, err := receivers[0](bufs, sizes, eps)
			if err != nil {
				return
			}
			for i := range n {
				packets <- bytes.Clone(bufs[i][:sizes[i]])
				from <- eps[i]
			}
		}
	}()
	t.Cleanup(func() { bind.Close(); <-done })
	return bind, int(got), packets, from
}

func next[T any](t *testing.T, c chan T) T {
	t.Helper()
	select {
	case v := <-c:
		return v
	case <-time.After(5 * time.Second):
		t.Fatal("nothing arrived")
		panic("unreachable")
	}
}

// The route back to 127.0.0.1 would answer from 127.0.0.1. A connected socket
// hears only the address it asked, so an answer means it left from where it came in.
func TestAnAnswerLeavesFromWhereThePacketCameIn(t *testing.T) {
	bind, port, _, from := heard(t)
	pc, err := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 5), Port: port})
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	if _, err := pc.Write([]byte("hello")); err != nil {
		t.Fatal(err)
	}
	to := next(t, from).(*arrivalEndpoint)

	hears := func(want string) {
		t.Helper()
		if err := bind.Send([][]byte{[]byte(want)}, to); err != nil {
			t.Fatal(err)
		}
		_ = pc.SetReadDeadline(time.Now().Add(3 * time.Second))
		buf := make([]byte, 64)
		if n, err := pc.Read(buf); err != nil || string(buf[:n]) != want {
			t.Fatalf("got %q, %v; want %q", buf[:n], err, want)
		}
	}
	hears("back the way it came")
	if _, src := readControl(to.src); len(src) != unix.CmsgSpace(unix.SizeofInet4Pktinfo) {
		t.Fatalf("the endpoint kept %d bytes of where the packet came in", len(src))
	}
}

// A phone that leaves a network still owes the PC an answer by whatever is left.
func TestAnAnswerIsSentWhenTheInterfaceItCameInOnIsGone(t *testing.T) {
	bind, _, _, _ := heard(t)
	pc, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()

	gone := unix.PktInfo4(&unix.Inet4Pktinfo{Ifindex: 9999})
	to := &arrivalEndpoint{AddrPort: pc.LocalAddr().(*net.UDPAddr).AddrPort(), src: gone}
	if err := bind.(*arrivalBind).send(bind.(*arrivalBind).v4, [][]byte{[]byte("x")}, to, gone, false); err == nil {
		t.Fatal("the kernel took an interface that does not exist, so this proves nothing")
	}
	if err := bind.Send([][]byte{[]byte("still here")}, to); err != nil {
		t.Fatal(err)
	}
	_ = pc.SetReadDeadline(time.Now().Add(3 * time.Second))
	buf := make([]byte, 64)
	if n, err := pc.Read(buf); err != nil || string(buf[:n]) != "still here" {
		t.Fatalf("got %q, %v", buf[:n], err)
	}
}

// Batches of every shape have to come out as the packets that went in, in order,
// whether or not the kernel coalesced them on either side.
func TestBatchesArriveAsThePacketsThatWereSent(t *testing.T) {
	sender, _, _, _ := heard(t)
	_, port, packets, _ := heard(t)
	to, err := sender.ParseEndpoint((&net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: port}).String())
	if err != nil {
		t.Fatal(err)
	}
	for _, sizes := range [][]int{{1}, {1400, 1400, 1400, 700}, {700, 1400, 1400}, {1400, 700, 1400, 1400}, make([]int, conn.IdealBatchSize)} {
		var batch [][]byte
		for i, size := range sizes {
			if size == 0 {
				size = 1200
			}
			batch = append(batch, append(make([]byte, 0, 1<<16), bytes.Repeat([]byte{byte(i + 1)}, size)...))
		}
		if err := sender.Send(batch, to); err != nil {
			t.Fatal(err)
		}
		for i := range batch {
			if got := next(t, packets); !bytes.Equal(got, batch[i]) {
				t.Fatalf("%v: packet %d arrived as %d bytes, sent %d", sizes, i, len(got), len(batch[i]))
			}
		}
	}
}

// A coalesced send whose packets do not fit the link is refused whole, where one
// packet would have been fragmented. The answer still has to go out.
func TestABatchTooBigForTheLinkStillArrives(t *testing.T) {
	sender, _, _, _ := heard(t)
	pc, err := net.ListenUDP("udp6", &net.UDPAddr{IP: net.IPv6loopback})
	if err != nil {
		t.Skipf("no IPv6 loopback: %v", err)
	}
	defer pc.Close()
	s := sender.(*arrivalBind).v6
	if s == nil || !s.segment {
		t.Skip("this kernel does not coalesce sends")
	}
	raw, err := s.udp.SyscallConn()
	if err != nil {
		t.Fatal(err)
	}
	if cerr := raw.Control(func(fd uintptr) {
		err = unix.SetsockoptInt(int(fd), unix.IPPROTO_IPV6, unix.IPV6_MTU, 1280)
	}); cerr != nil || err != nil {
		t.Fatal(cerr, err)
	}

	to := &arrivalEndpoint{AddrPort: pc.LocalAddr().(*net.UDPAddr).AddrPort()}
	batch := func() (out [][]byte) {
		for i := range 4 {
			out = append(out, append(make([]byte, 0, 1<<16), bytes.Repeat([]byte{byte(i + 1)}, 1452)...))
		}
		return out
	}
	if err := sender.(*arrivalBind).send(s, batch(), to, nil, true); err == nil {
		t.Fatal("the kernel took the coalesced send, so this proves nothing")
	}
	want := batch()
	if err := sender.Send(batch(), to); err != nil {
		t.Fatal(err)
	}
	_ = pc.SetReadDeadline(time.Now().Add(3 * time.Second))
	buf := make([]byte, 1<<16)
	for i := range want {
		if n, err := pc.Read(buf); err != nil || !bytes.Equal(buf[:n], want[i]) {
			t.Fatalf("packet %d: %d bytes, %v", i, n, err)
		}
	}
}
