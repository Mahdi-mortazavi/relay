package relaywg

// arrivalBind is wireguard-go's StdNetBind with one difference: on Android too,
// an answer leaves by the interface, and from the address, the PC's packet came
// in on (IP_PKTINFO). Without that, a VPN on the phone that lets the PC's packets
// in still takes the answers (docs/vpn-compat.md). It changes nothing for a VPN
// that drops them on the way in, and only WireGuard's own socket is affected:
// what Relay forwards for the PC is dialled elsewhere and stays with the VPN.
//
// wireguard-go has this for Linux and compiles it out for Android, where it cannot
// watch the routes to forget a source that has gone. Here every packet from the PC
// refreshes it, and a send the kernel refuses is repeated without it.
//
// The batching and offload code below is from golang.zx2c4.com/wireguard/conn,
// Copyright (C) 2017-2023 WireGuard LLC, SPDX-License-Identifier: MIT.

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"net"
	"net/netip"
	"strconv"
	"sync"
	"syscall"
	"unsafe"

	"golang.org/x/net/ipv4"
	"golang.org/x/net/ipv6"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/conn"
)

const (
	bindSocketBuffer = 7 << 20
	// The kernel's limits on one coalesced send.
	maxSegments  = 64
	maxCoalesced = 1<<16 - 1 - 20 - 8
)

var (
	segmentControl = unix.CmsgSpace(2)
	bindControl    = unix.CmsgSpace(unix.SizeofInet6Pktinfo) + unix.CmsgSpace(4)
)

// arrivalEndpoint is where a PC is, and the control message that sends an answer
// back the way its packet came. It is never changed once made.
type arrivalEndpoint struct {
	netip.AddrPort
	src []byte
}

func (e *arrivalEndpoint) ClearSrc()           {}
func (e *arrivalEndpoint) SrcToString() string { return "" }
func (e *arrivalEndpoint) SrcIP() netip.Addr   { return netip.Addr{} }
func (e *arrivalEndpoint) DstIP() netip.Addr   { return e.Addr() }
func (e *arrivalEndpoint) DstToString() string { return e.String() }
func (e *arrivalEndpoint) DstToBytes() []byte {
	b, _ := e.MarshalBinary()
	return b
}

type batchConn interface {
	ReadBatch([]ipv6.Message, int) (int, error)
	WriteBatch([]ipv6.Message, int) (int, error)
}

type arrivalSocket struct {
	udp     *net.UDPConn
	batch   batchConn
	segment bool // guarded by arrivalBind.mu
	gro     bool
}

type arrivalBind struct {
	mu       sync.Mutex
	v4, v6   *arrivalSocket
	messages sync.Pool
}

func newResilientBind() conn.Bind {
	return &arrivalBind{messages: sync.Pool{New: func() any {
		msgs := make([]ipv6.Message, conn.IdealBatchSize)
		for i := range msgs {
			msgs[i].Buffers = make([][]byte, 1)
			msgs[i].OOB = make([]byte, 0, bindControl)
		}
		return &msgs
	}}}
}

func (b *arrivalBind) putMessages(msgs *[]ipv6.Message) {
	for i := range *msgs {
		(*msgs)[i].Buffers[0] = nil
		(*msgs)[i] = ipv6.Message{Buffers: (*msgs)[i].Buffers, OOB: (*msgs)[i].OOB[:0]}
	}
	b.messages.Put(msgs)
}

func openArrivalSocket(network string, port int) (*arrivalSocket, int, error) {
	s := &arrivalSocket{}
	config := net.ListenConfig{Control: func(_, _ string, c syscall.RawConn) error {
		var err error
		cerr := c.Control(func(raw uintptr) {
			fd := int(raw)
			_ = unix.SetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_RCVBUF, bindSocketBuffer)
			_ = unix.SetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_SNDBUF, bindSocketBuffer)
			// Refused means answers go wherever the routes say, as they used to.
			if network == "udp4" {
				_ = unix.SetsockoptInt(fd, unix.IPPROTO_IP, unix.IP_PKTINFO, 1)
			} else {
				_ = unix.SetsockoptInt(fd, unix.IPPROTO_IPV6, unix.IPV6_RECVPKTINFO, 1)
				err = unix.SetsockoptInt(fd, unix.IPPROTO_IPV6, unix.IPV6_V6ONLY, 1)
			}
			_, segErr := unix.GetsockoptInt(fd, unix.IPPROTO_UDP, unix.UDP_SEGMENT)
			s.segment = segErr == nil
			// Early 5.4 and 5.10 kernels coalesce but cannot be asked whether they do;
			// they go without, as the receiver has to know.
			if _, groErr := unix.GetsockoptInt(fd, unix.IPPROTO_UDP, unix.UDP_GRO); groErr == nil {
				s.gro = unix.SetsockoptInt(fd, unix.IPPROTO_UDP, unix.UDP_GRO, 1) == nil
			}
		})
		return errors.Join(cerr, err)
	}}
	pc, err := config.ListenPacket(context.Background(), network, ":"+strconv.Itoa(port))
	if err != nil {
		return nil, 0, err
	}
	s.udp = pc.(*net.UDPConn)
	if network == "udp4" {
		s.batch = ipv4.NewPacketConn(s.udp)
	} else {
		s.batch = ipv6.NewPacketConn(s.udp)
	}
	return s, s.udp.LocalAddr().(*net.UDPAddr).Port, nil
}

func (b *arrivalBind) Open(uport uint16) ([]conn.ReceiveFunc, uint16, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.v4 != nil || b.v6 != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}
	for try := 0; ; try++ {
		port := int(uport)
		v4, got, err := openArrivalSocket("udp4", port)
		if err != nil && !errors.Is(err, syscall.EAFNOSUPPORT) {
			return nil, 0, err
		}
		if v4 != nil {
			port = got
		}
		v6, got, err := openArrivalSocket("udp6", port)
		if err != nil && !errors.Is(err, syscall.EAFNOSUPPORT) {
			if v4 != nil {
				v4.udp.Close()
			}
			if uport == 0 && errors.Is(err, syscall.EADDRINUSE) && try < 100 {
				continue
			}
			return nil, 0, err
		}
		if v6 != nil {
			port = got
		}
		var fns []conn.ReceiveFunc
		for _, s := range []*arrivalSocket{v4, v6} {
			if s != nil {
				fns = append(fns, b.receiver(s))
			}
		}
		if len(fns) == 0 {
			return nil, 0, syscall.EAFNOSUPPORT
		}
		b.v4, b.v6 = v4, v6
		return fns, uint16(port), nil
	}
}

func (b *arrivalBind) Close() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	var errs []error
	for _, s := range []*arrivalSocket{b.v4, b.v6} {
		if s != nil {
			errs = append(errs, s.udp.Close())
		}
	}
	b.v4, b.v6 = nil, nil
	return errors.Join(errs...)
}

// SetMark is for a device that sets fwmark, which Relay's never does.
func (b *arrivalBind) SetMark(uint32) error { return nil }

func (b *arrivalBind) BatchSize() int { return conn.IdealBatchSize }

func (b *arrivalBind) ParseEndpoint(s string) (conn.Endpoint, error) {
	at, err := netip.ParseAddrPort(s)
	if err != nil {
		return nil, err
	}
	return &arrivalEndpoint{AddrPort: at}, nil
}

func (b *arrivalBind) receiver(s *arrivalSocket) conn.ReceiveFunc {
	// Nearly every packet comes the same way as the last, so they share one copy.
	var lastSrc []byte
	return func(bufs [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
		held := b.messages.Get().(*[]ipv6.Message)
		defer b.putMessages(held)
		msgs := *held
		for i := range bufs {
			msgs[i].Buffers[0] = bufs[i]
			msgs[i].OOB = msgs[i].OOB[:cap(msgs[i].OOB)]
		}
		// A coalesced read is split over the buffers before it, so leave them room.
		readAt := 0
		if s.gro {
			readAt = len(msgs) - conn.IdealBatchSize/maxSegments
		}
		n, err := s.batch.ReadBatch(msgs[readAt:], 0)
		if err != nil {
			return 0, err
		}
		filled := 0
		for i := readAt; i < readAt+n; i++ {
			msg := &msgs[i]
			from := msg.Addr.(*net.UDPAddr).AddrPort()
			segment, src := readControl(msg.OOB[:msg.NN])
			if !bytes.Equal(src, lastSrc) {
				lastSrc = bytes.Clone(src)
			}
			if segment <= 0 {
				segment = max(msg.N, 1)
			}
			data := msg.Buffers[0][:msg.N]
			for first := true; first || len(data) > 0; first = false {
				if filled > i {
					return filled, errors.New("splitting a coalesced packet overflowed")
				}
				part := data[:min(segment, len(data))]
				data = data[len(part):]
				sizes[filled] = copy(bufs[filled], part)
				eps[filled] = &arrivalEndpoint{AddrPort: from, src: lastSrc}
				filled++
			}
		}
		return filled, nil
	}
}

// readControl finds how a packet was coalesced and which way it came. The second
// is the kernel's own control message, whole, because it is also what a send takes.
func readControl(control []byte) (segment int, src []byte) {
	for len(control) > unix.SizeofCmsghdr {
		hdr, data, rest, err := unix.ParseOneSocketControlMessage(control)
		if err != nil {
			return segment, src
		}
		switch {
		case hdr.Level == unix.SOL_UDP && hdr.Type == unix.UDP_GRO && len(data) >= 2:
			segment = int(binary.NativeEndian.Uint16(data))
		case hdr.Level == unix.IPPROTO_IP && hdr.Type == unix.IP_PKTINFO,
			hdr.Level == unix.IPPROTO_IPV6 && hdr.Type == unix.IPV6_PKTINFO:
			src = control[:min(unix.CmsgSpace(len(data)), len(control))]
		}
		control = rest
	}
	return segment, src
}

func (b *arrivalBind) Send(bufs [][]byte, to conn.Endpoint) error {
	ep, ok := to.(*arrivalEndpoint)
	if !ok {
		return conn.ErrWrongEndpointType
	}
	b.mu.Lock()
	s := b.v4
	if ep.Addr().Is6() {
		s = b.v6
	}
	segment := s != nil && s.segment
	b.mu.Unlock()
	if s == nil {
		return syscall.EAFNOSUPPORT
	}

	err := b.send(s, bufs, ep, ep.src, segment)
	if segment && errors.Is(err, unix.EIO) {
		// The interface cannot checksum, which coalesced sends need.
		segment = false
		b.mu.Lock()
		s.segment = false
		b.mu.Unlock()
		err = b.send(s, bufs, ep, ep.src, false)
	} else if segment && (errors.Is(err, unix.EINVAL) || errors.Is(err, unix.EMSGSIZE)) {
		// The path is narrower than a packet. One packet is fragmented on the way
		// down; a coalesced send is refused whole. Only here: paths differ.
		segment = false
		err = b.send(s, bufs, ep, ep.src, false)
	}
	if err != nil && len(ep.src) > 0 && !errors.Is(err, net.ErrClosed) {
		// The interface or the address it came in on may be gone.
		err = b.send(s, bufs, ep, nil, segment)
	}
	return err
}

func (b *arrivalBind) send(s *arrivalSocket, bufs [][]byte, ep *arrivalEndpoint, src []byte, segment bool) error {
	held := b.messages.Get().(*[]ipv6.Message)
	defer b.putMessages(held)
	msgs := *held
	addr := net.UDPAddrFromAddrPort(ep.AddrPort)

	count := 0
	for i := 0; i < len(bufs); count++ {
		msg := &msgs[count]
		size, joined := len(bufs[i]), bufs[i]
		i++
		// Packets of one size, and a last smaller one, go down as a single send.
		// They are appended in place: wireguard-go's buffers have the room, and
		// each one's own bytes are left as they were for a second try.
		segments := 1
		for segment && i < len(bufs) && segments < maxSegments && len(bufs[i]) <= size &&
			len(joined)+len(bufs[i]) <= min(cap(joined), maxCoalesced) {
			joined = append(joined, bufs[i]...)
			segments++
			i++
			if len(bufs[i-1]) < size {
				break
			}
		}
		msg.Addr = addr
		msg.Buffers[0] = joined
		msg.OOB = append(msg.OOB[:0], src...)
		if segments > 1 {
			msg.OOB = appendSegmentSize(msg.OOB, size)
		}
	}

	for start := 0; start < count; {
		n, err := s.batch.WriteBatch(msgs[start:count], 0)
		if err != nil {
			return err
		}
		start += n
	}
	return nil
}

func appendSegmentSize(control []byte, size int) []byte {
	at := len(control)
	control = append(control, make([]byte, segmentControl)...)
	hdr := (*unix.Cmsghdr)(unsafe.Pointer(&control[at]))
	hdr.Level = unix.SOL_UDP
	hdr.Type = unix.UDP_SEGMENT
	hdr.SetLen(unix.CmsgLen(2))
	binary.NativeEndian.PutUint16(control[at+unix.CmsgLen(0):], uint16(size))
	return control
}
