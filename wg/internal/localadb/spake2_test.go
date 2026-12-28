package localadb

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"testing"

	"filippo.io/edwards25519"
)

// The two masks are the points BoringSSL derives from these seeds, so that nobody
// knows a discrete logarithm between them. A typo in either would still "work"
// between two copies of this code, and with no phone.
func TestTheMasksAreTheOnesBoringSSLDerives(t *testing.T) {
	for seed, want := range map[string]string{
		"edwards25519 point generation seed (M)": maskM,
		"edwards25519 point generation seed (N)": maskN,
	} {
		v := sha256.Sum256([]byte(seed))
		for {
			if _, err := new(edwards25519.Point).SetBytes(v[:]); err == nil {
				break
			}
			v = sha256.Sum256(v[:])
		}
		if got := hex.EncodeToString(v[:]); got != want {
			t.Errorf("%s: got %s, the code has %s", seed, got, want)
		}
	}
}

func TestBothSidesAgreeOnlyOnTheSamePassword(t *testing.T) {
	agree := func(a, b string) bool {
		client, server := newSpake2(true, []byte(a)), newSpake2(false, []byte(b))
		one, err := client.key(server.message)
		if err != nil {
			t.Fatal(err)
		}
		two, err := server.key(client.message)
		if err != nil {
			t.Fatal(err)
		}
		return bytes.Equal(one, two)
	}
	for i := 0; i < 20; i++ { // the low bits of the password's hash take different paths
		if !agree("12345"+string(rune('0'+i)), "12345"+string(rune('0'+i))) {
			t.Fatalf("password %d: the two keys differ", i)
		}
	}
	if agree("123456", "123457") {
		t.Fatal("two passwords gave one key")
	}
}

// Both masks have a part of small order, which would show three bits of the code's hash to
// whoever sees the message. The other side cancels it, so pairing works either way.
func TestTheMessageShowsNothingOfTheCode(t *testing.T) {
	one, _ := edwards25519.NewScalar().SetCanonicalBytes(append([]byte{1}, make([]byte, 31)...))
	minusOne := edwards25519.NewScalar().Negate(one) // the group's order, less one
	for i := range 40 {
		p, err := new(edwards25519.Point).SetBytes(newSpake2(i%2 == 0, []byte{byte(i)}).message)
		if err != nil {
			t.Fatal(err)
		}
		if new(edwards25519.Point).ScalarMult(minusOne, p).Equal(new(edwards25519.Point).Negate(p)) != 1 {
			t.Fatalf("password %d: the message is outside the prime-order group", i)
		}
	}
}

func TestAMessageThatIsNoPointIsRefused(t *testing.T) {
	for _, bad := range [][]byte{nil, make([]byte, 31), bytes.Repeat([]byte{0xee}, 33), notAPoint()} {
		if _, err := newSpake2(true, []byte("x")).key(bad); err == nil {
			t.Errorf("%x was accepted", bad)
		}
	}
}

func notAPoint() []byte {
	v := make([]byte, 32)
	for v[0] = 2; ; v[0]++ {
		if _, err := new(edwards25519.Point).SetBytes(v); err != nil {
			return v
		}
	}
}
