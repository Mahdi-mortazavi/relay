package localadb

import (
	"crypto/rand"
	"crypto/sha512"
	"encoding/binary"
	"encoding/hex"
	"errors"

	"filippo.io/edwards25519"
)

// SPAKE2 over edwards25519 the way BoringSSL's spake25519.cc does it, which is what
// adb pairs with. It is older than RFC 9382 and differs from it: other M and N, and
// another transcript.

const (
	maskM = "5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"
	maskN = "10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"

	// Their terminating zero is part of the transcript.
	clientName = "adb pair client\x00"
	serverName = "adb pair server\x00"
)

type spake2 struct {
	client       bool
	private      *edwards25519.Scalar
	theirMask    *edwards25519.Point
	passwordHash [sha512.Size]byte
	message      []byte
}

func newSpake2(client bool, password []byte) *spake2 {
	s := &spake2{client: client, passwordHash: sha512.Sum512(password)}
	seed := make([]byte, 64)
	rand.Read(seed) // never fails
	s.private, _ = edwards25519.NewScalar().SetUniformBytes(seed)
	w, _ := edwards25519.NewScalar().SetUniformBytes(s.passwordHash[:])

	mine, theirs := maskM, maskN
	if !client {
		mine, theirs = theirs, mine
	}
	s.theirMask = mask(theirs, w)

	// BoringSSL's private scalar is a multiple of eight, so ours is eight times private.
	public := new(edwards25519.Point).ScalarBaseMult(s.private)
	public.MultByCofactor(public)
	s.message = public.Add(public, mask(mine, w)).Bytes()
	return s
}

// mask is w times the point. BoringSSL first adds multiples of the group's order to w until
// eight divides it, which matters because the point has a part of small order. That
// equals (w/8 mod order) times (eight times the point), which needs no wider scalar.
func mask(point string, w *edwards25519.Scalar) *edwards25519.Point {
	b, _ := hex.DecodeString(point)
	p, err := new(edwards25519.Point).SetBytes(b)
	if err != nil {
		panic(err) // One of the two constants above.
	}
	eight, _ := edwards25519.NewScalar().SetCanonicalBytes(append([]byte{8}, make([]byte, 31)...))
	eighth := eight.Invert(eight)
	return p.ScalarMult(eighth.Multiply(eighth, w), p.MultByCofactor(p))
}

// key is what both sides hold once each has the other's message, if the passwords match.
// Nothing here says whether they did.
func (s *spake2) key(theirs []byte) ([]byte, error) {
	if len(theirs) != 32 {
		return nil, errors.New("a pairing message of the wrong size")
	}
	q, err := new(edwards25519.Point).SetBytes(theirs)
	if err != nil {
		return nil, err
	}
	q.Subtract(q, s.theirMask)
	shared := q.ScalarMult(s.private, q.MultByCofactor(q))

	first, second := s.message, theirs
	if !s.client {
		first, second = second, first
	}
	h := sha512.New()
	for _, part := range [][]byte{[]byte(clientName), []byte(serverName), first, second, shared.Bytes(), s.passwordHash[:]} {
		h.Write(binary.LittleEndian.AppendUint64(nil, uint64(len(part))))
		h.Write(part)
	}
	return h.Sum(nil), nil
}
