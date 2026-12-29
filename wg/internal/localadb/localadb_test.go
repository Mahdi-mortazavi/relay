package localadb

import (
	"crypto"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"os"
	"os/exec"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func testKey(t *testing.T) *rsa.PrivateKey {
	t.Helper()
	key, err := parseKey(stored(t))
	if err != nil {
		t.Fatal(err)
	}
	return key
}

// stored is a new key in the form Relay keeps it.
func stored(t *testing.T) []byte {
	t.Helper()
	der, err := NewKey()
	if err != nil {
		t.Fatal(err)
	}
	return der
}

// listen serves one connection the way a phone's adbd would.
func listen(t *testing.T, serve func(net.Conn) error) (port int, done chan error) {
	t.Helper()
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	done = make(chan error, 1)
	go func() {
		c, err := l.Accept()
		if err != nil {
			done <- err
			return
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(20 * time.Second))
		done <- serve(c)
	}()
	return l.Addr().(*net.TCPAddr).Port, done
}

func phoneTLS(t *testing.T, allowed func(*rsa.PublicKey) bool) *tls.Config {
	cert, err := certificate(testKey(t))
	if err != nil {
		t.Fatal(err)
	}
	return &tls.Config{
		Certificates: []tls.Certificate{cert},
		MinVersion:   tls.VersionTLS13,
		ClientAuth:   tls.RequireAnyClientCert,
		// A phone names the keys it knows here, and none of them looks like this one.
		ClientCAs: x509.NewCertPool(),
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			leaf, err := x509.ParseCertificate(raw[0])
			if err != nil {
				return err
			}
			if !allowed(leaf.PublicKey.(*rsa.PublicKey)) {
				return errors.New("a key this phone does not know")
			}
			return nil
		},
	}
}

func anyKey(*rsa.PublicKey) bool { return true }

// pairingPhone is the phone's half of pairing, and returns the peer info it was sent.
func pairingPhone(t *testing.T, code string, got *[]byte) func(net.Conn) error {
	config := phoneTLS(t, anyKey)
	return func(raw net.Conn) error {
		c := tls.Server(raw, config)
		info, err := exchange(c, false, code, peerInfo(typeDeviceGUID, "a-phone"))
		*got = info
		return err
	}
}

func TestPairingGivesThePhoneThisKey(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	var info []byte
	port, done := listen(t, pairingPhone(t, "314159", &info))
	if err := Pair(port, "314159", der); err != nil {
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if len(info) != 8192 || info[0] != typeRSAPublicKey {
		t.Fatalf("the phone got %d bytes of type %d", len(info), info[0])
	}
	text, _, _ := strings.Cut(string(info[1:]), "\x00")
	encoded, name, _ := strings.Cut(text, " ")
	if name != KeyName {
		t.Errorf("the phone would list it as %q", name)
	}
	checkAndroidKey(t, encoded, key)
}

// Android's own layout, and the two numbers in it that it computes with.
func checkAndroidKey(t *testing.T, encoded string, key *rsa.PrivateKey) {
	t.Helper()
	b, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil || len(b) != 524 {
		t.Fatalf("%d bytes: %v", len(b), err)
	}
	little := func(b []byte) *big.Int {
		r := make([]byte, len(b))
		for i := range b {
			r[len(b)-1-i] = b[i]
		}
		return new(big.Int).SetBytes(r)
	}
	n, word := key.N, new(big.Int).Lsh(big.NewInt(1), 32)
	if words := binary.LittleEndian.Uint32(b); words != 64 {
		t.Errorf("%d words", words)
	}
	// n * n0inv = -1 (mod 2^32)
	product := new(big.Int).Mul(n, little(b[4:8]))
	if product.Add(product, big.NewInt(1)).Mod(product, word).Sign() != 0 {
		t.Error("n0inv is wrong")
	}
	if little(b[8:264]).Cmp(n) != 0 {
		t.Error("the modulus is wrong")
	}
	rr := new(big.Int).Lsh(big.NewInt(1), 4096)
	if little(b[264:520]).Cmp(rr.Mod(rr, n)) != 0 {
		t.Error("rr is wrong")
	}
	if e := binary.LittleEndian.Uint32(b[520:]); int(e) != key.E {
		t.Errorf("exponent %d", e)
	}
}

func TestAWrongCodeIsToldApartFromEverythingElse(t *testing.T) {
	var info []byte
	port, done := listen(t, pairingPhone(t, "111111", &info))
	if err := Pair(port, "222222", stored(t)); !errors.Is(err, ErrWrongCode) {
		t.Errorf("a wrong code gave %v", err)
	}
	if err := <-done; err == nil || info != nil {
		t.Error("the phone read this key without the code")
	}
	port, _ = listen(t, func(net.Conn) error { return nil })
	if err := Pair(port, "222222", stored(t)); err == nil || errors.Is(err, ErrWrongCode) {
		t.Errorf("a port that hangs up gave %v", err)
	}
}

// phone is adbd's half of a connection. It answers the command with said.
func phone(t *testing.T, allowed func(*rsa.PublicKey) bool, command *string, said string) func(net.Conn) error {
	config := phoneTLS(t, allowed)
	return func(raw net.Conn) error {
		if m, err := receive(raw); err != nil || m.command != cmdCNXN {
			return errors.Join(err, errors.New("no CNXN"))
		}
		if err := send(raw, message{command: cmdSTLS, arg0: tlsVersion}); err != nil {
			return err
		}
		if m, err := receive(raw); err != nil || m.command != cmdSTLS {
			return errors.Join(err, errors.New("no STLS"))
		}
		c := tls.Server(raw, config)
		if err := c.Handshake(); err != nil {
			return err
		}
		if err := send(c, message{cmdCNXN, adbVersion, 4096, []byte("device::ro.product.name=x;features=shell_v2")}); err != nil {
			return err
		}
		open, err := receive(c)
		if err != nil || open.command != cmdOPEN {
			return errors.Join(err, errors.New("no OPEN"))
		}
		*command = string(open.data)
		send(c, message{command: cmdOKAY, arg0: 7, arg1: open.arg0})
		for _, part := range strings.SplitAfter(said, "\n") {
			send(c, message{cmdWRTE, 7, open.arg0, []byte(part)})
			if m, err := receive(c); err != nil || m.command != cmdOKAY || m.arg0 != open.arg0 || m.arg1 != 7 {
				return errors.New("what was said was not acknowledged")
			}
		}
		return send(c, message{command: cmdCLSE, arg0: 7, arg1: open.arg0})
	}
}

const apk = "/data/app/~~Ab_c-1==/io.relay.app-Xy==/base.apk"

func TestStartingRunsTheHelpersStarterAndNothingElse(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	var command string
	known := func(k *rsa.PublicKey) bool { return k.Equal(&key.PublicKey) }
	port, done := listen(t, phone(t, known, &command, "a warning\nrelay:0\n"))
	if err := StartHelper(port, der, apk, false); err != nil {
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	want := "shell:CLASSPATH=" + apk + " app_process /system/bin io.relay.app.net.lan.HelperMain start; echo relay:$?\x00"
	if command != want {
		t.Errorf("ran %q", command)
	}
}

func TestAStarterThatDidNotStartIsNotReportedAsStarted(t *testing.T) {
	var command string
	for _, said := range []string{"relay:2\n", "", "not found\n", "relay:01\n"} {
		port, _ := listen(t, phone(t, anyKey, &command, said))
		if err := StartHelper(port, stored(t), apk, false); err == nil || errors.Is(err, ErrNotPaired) {
			t.Errorf("%q gave %v", said, err)
		}
	}
}

func TestAKeyThePhoneDoesNotKnowMeansPairAgain(t *testing.T) {
	var command string
	port, _ := listen(t, phone(t, func(*rsa.PublicKey) bool { return false }, &command, "relay:0\n"))
	if err := StartHelper(port, stored(t), apk, false); !errors.Is(err, ErrNotPaired) {
		t.Errorf("got %v", err)
	}
	// Anything can hold the port. None of this is a reason to throw the pairing away.
	for name, serve := range map[string]func(net.Conn) error{
		"hangs up": func(net.Conn) error { return nil },
		"noise":    func(c net.Conn) error { _, err := c.Write(make([]byte, 64)); return err },
		"too long": func(c net.Conn) error {
			h := make([]byte, 24)
			binary.LittleEndian.PutUint32(h, cmdSTLS)
			binary.LittleEndian.PutUint32(h[12:], 1<<31)
			binary.LittleEndian.PutUint32(h[20:], ^uint32(cmdSTLS))
			_, err := c.Write(h)
			return err
		},
	} {
		port, _ := listen(t, serve)
		if err := StartHelper(port, stored(t), apk, false); err == nil || errors.Is(err, ErrNotPaired) {
			t.Errorf("%s gave %v", name, err)
		}
	}
}

func TestAPathTheShellCouldReadAsMoreIsRefused(t *testing.T) {
	for _, bad := range []string{"", "/data/app/x/base.apk; id", "/data/app/$(id)/base.apk", "data/base.apk", "/data/app/x/other.apk", "/data/a b/base.apk", "/data/app/x/base.apk\n"} {
		// Port 1 refuses, so only the path can be what is complained of.
		if err := StartHelper(1, stored(t), bad, false); !errors.Is(err, errPath) {
			t.Errorf("%q gave %v", bad, err)
		}
	}
}

// oldPhone is adbd's half at a plain port, with adb's older challenge.
func oldPhone(known *rsa.PublicKey, command *string, said string) func(net.Conn) error {
	return func(c net.Conn) error {
		if m, err := receive(c); err != nil || m.command != cmdCNXN {
			return errors.Join(err, errors.New("no CNXN"))
		}
		token := []byte("twenty random bytes!")
		if err := send(c, message{cmdAUTH, authToken, 0, token}); err != nil {
			return err
		}
		m, err := receive(c)
		if err != nil || m.command != cmdAUTH || m.arg0 != authSignature {
			return errors.Join(err, errors.New("no signature"))
		}
		if rsa.VerifyPKCS1v15(known, crypto.SHA1, token, m.data) != nil {
			_ = send(c, message{cmdAUTH, authToken, 0, token})
			// Whatever comes now would be the key itself, and Android asks about one.
			if m, err := receive(c); err == nil {
				*command = fmt.Sprintf("offered %x", m.command)
			}
			return nil
		}
		if err := send(c, message{cmdCNXN, adbVersion, 4096, []byte("device::")}); err != nil {
			return err
		}
		open, err := receive(c)
		if err != nil || open.command != cmdOPEN {
			return errors.Join(err, errors.New("no OPEN"))
		}
		*command = string(open.data)
		send(c, message{cmdWRTE, 7, open.arg0, []byte(said)})
		if _, err := receive(c); err != nil {
			return err
		}
		return send(c, message{command: cmdCLSE, arg0: 7, arg1: open.arg0})
	}
}

func TestAPlainPortIsEnteredByAdbsOlderChallenge(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	var command string
	port, done := listen(t, oldPhone(&key.PublicKey, &command, "relay:0\n"))
	if err := start(port, der, apk); err != nil {
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(command, "HelperMain start") {
		t.Errorf("ran %q", command)
	}
}

func TestAnUnknownKeyIsNotOfferedAtAPlainPort(t *testing.T) {
	other, _ := parseKey(stored(t))
	var command string
	port, done := listen(t, oldPhone(&other.PublicKey, &command, ""))
	if err := start(port, stored(t), apk); !errors.Is(err, ErrNotPaired) {
		t.Errorf("got %v", err)
	}
	<-done
	if command != "" {
		t.Errorf("the phone was %s, and would have asked the person", command)
	}
}

func TestAPhoneThatLetsAnyoneInIsNotUsed(t *testing.T) {
	port, _ := listen(t, func(c net.Conn) error {
		_, _ = receive(c)
		return send(c, message{cmdCNXN, adbVersion, 4096, []byte("device::")})
	})
	if err := start(port, stored(t), apk); err == nil {
		t.Error("a port that checks nothing was given a command")
	}
}

// hastyPhone is adbd on Android 11: it serves everything asked on a connection, and drops one
// that comes within a moment of the last one ending.
func hastyPhone(t *testing.T, key *rsa.PublicKey, say func(command string) string) (port int, asked func() []string) {
	t.Helper()
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	var lock sync.Mutex
	var commands []string
	go func() {
		var ended time.Time
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			if time.Since(ended) < 300*time.Millisecond {
				c.Close()
				continue
			}
			_, _ = receive(c)
			token := []byte("twenty random bytes!")
			_ = send(c, message{cmdAUTH, authToken, 0, token})
			if m, err := receive(c); err != nil || rsa.VerifyPKCS1v15(key, crypto.SHA1, token, m.data) != nil {
				c.Close()
				continue
			}
			_ = send(c, message{cmdCNXN, adbVersion, 4096, []byte("device::")})
			for {
				open, err := receive(c)
				if err != nil {
					break
				}
				if open.command != cmdOPEN {
					continue // OKAY for what was said.
				}
				command := strings.TrimSuffix(string(open.data), "\x00")
				lock.Lock()
				commands = append(commands, command)
				lock.Unlock()
				_ = send(c, message{command: cmdOKAY, arg0: 7, arg1: open.arg0})
				_ = send(c, message{cmdWRTE, 7, open.arg0, []byte(say(command))})
				_ = send(c, message{command: cmdCLSE, arg0: 7, arg1: open.arg0})
			}
			c.Close()
			ended = time.Now()
		}
	}()
	return l.Addr().(*net.TCPAddr).Port, func() []string {
		lock.Lock()
		defer lock.Unlock()
		return slices.Clone(commands)
	}
}

func TestThePhoneIsToldOnceToKeepListening(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	const read, tell = "shell:getprop service.adb.tcp.port", "tcpip:5555"
	for said, want := range map[string][]string{"\n": {read, tell}, "0\n": {read, tell}, "5555\n": {read}} {
		port, asked := hastyPhone(t, &key.PublicKey, func(string) string { return said })
		did, err := keepListening(port, der)
		if err != nil || did != (len(want) == 2) {
			t.Fatalf("after %q: asked %v, %v", said, did, err)
		}
		if got := asked(); !slices.Equal(got, want) {
			t.Errorf("after %q the phone was asked %q", said, got)
		}
	}
}

// keptPhone listens at a kept port. It loses the first request that it is asked to close it,
// and closes nothing for one who hangs up before it has spoken.
func keptPhone(t *testing.T, key *rsa.PublicKey, losing int, after string) (port int, asked *atomic.Int32) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	asked = new(atomic.Int32)
	listens := "5555"
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			_, _ = receive(c)
			token := []byte("twenty random bytes!")
			_ = send(c, message{cmdAUTH, authToken, 0, token})
			if m, err := receive(c); err != nil || rsa.VerifyPKCS1v15(key, crypto.SHA1, token, m.data) != nil {
				c.Close()
				continue
			}
			_ = send(c, message{cmdCNXN, adbVersion, 4096, []byte("device::")})
			open, _ := receive(c)
			_ = send(c, message{command: cmdOKAY, arg0: 7, arg1: open.arg0})
			if string(open.data) != "usb:\x00" {
				_ = send(c, message{cmdWRTE, 7, open.arg0, []byte(listens + "\n")})
				_, _ = receive(c)
				_ = send(c, message{command: cmdCLSE, arg0: 7, arg1: open.arg0})
				c.Close()
				continue
			}
			_ = c.SetReadDeadline(time.Now().Add(100 * time.Millisecond))
			_, err = receive(c)
			waits := errors.Is(err, os.ErrDeadlineExceeded)
			if n := asked.Add(1); waits && int(n) > losing {
				_ = send(c, message{cmdWRTE, 7, open.arg0, []byte("restarting in USB mode\n")})
				if listens = after; after == "" {
					l.Close()
				}
			}
			c.Close()
		}
	}()
	return l.Addr().(*net.TCPAddr).Port, asked
}

func TestTheKeptPortIsClosedAlsoWhenThePhoneLosesTheFirstRequest(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	for _, after := range []string{"", "0"} { // A phone stops listening, an emulator goes on.
		for losing := range 3 {
			port, asked := keptPhone(t, &key.PublicKey, losing, after)
			if err := stopKeeping(port, der, 200*time.Millisecond); err != nil {
				t.Errorf("%d lost, then %q: %v", losing, after, err)
			}
			if n := int(asked.Load()); n != losing+1 {
				t.Errorf("%d lost, then %q: asked %d times", losing, after, n)
			}
		}
	}
	port, _ := keptPhone(t, &key.PublicKey, 99, "")
	if err := stopKeeping(port, der, 200*time.Millisecond); err == nil {
		t.Error("a port that stays open counts as closed")
	}
}

// Google's own adb against this code's half of the protocol: the same SPAKE2 the phone
// has, and not a second copy of this one. Needs adb, so it runs where RELAY_ADB says it is.
func TestGooglesAdbPairsWithThisCode(t *testing.T) {
	adb := os.Getenv("RELAY_ADB")
	if adb == "" {
		t.Skip("RELAY_ADB is not set")
	}
	run := func(args ...string) string {
		cmd := exec.Command(adb, append([]string{"-P", "5747"}, args...)...)
		out, _ := cmd.CombinedOutput()
		return string(out)
	}
	defer run("kill-server")
	run("start-server")
	var info []byte
	port, done := listen(t, pairingPhone(t, "271828", &info))
	said := run("pair", net.JoinHostPort("127.0.0.1", big.NewInt(int64(port)).String()), "271828")
	if err := <-done; err != nil && !errors.Is(err, io.EOF) {
		t.Fatalf("%v; adb said %s", err, said)
	}
	if !strings.Contains(said, "Successfully paired") || len(info) != 8192 || info[0] != typeRSAPublicKey {
		t.Fatalf("adb said %s", said)
	}
	encoded, _, _ := strings.Cut(string(info[1:]), " ")
	if b, err := base64.StdEncoding.DecodeString(encoded); err != nil || len(b) != 524 {
		t.Fatalf("adb's own key has another layout: %d bytes, %v", len(b), err)
	}
}

// dropping is a phone whose daemon hangs up on the first drops connections, as adbd on
// Android 11 was seen to do right after letting one in, and then serves each with next.
func dropping(t *testing.T, drops int, next ...func(net.Conn) error) (port int) {
	t.Helper()
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go func() {
		for i := 0; ; i++ {
			c, err := l.Accept()
			if err != nil {
				return
			}
			if i >= drops && i-drops < len(next) {
				_ = next[i-drops](c)
			}
			c.Close()
		}
	}()
	return l.Addr().(*net.TCPAddr).Port
}

func TestAConnectionThePhoneDropsIsAskedAgain(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	// The first connection is dropped, and the next is served to its end.
	port, asked := hastyPhone(t, &key.PublicKey, func(string) string { return "\n" })
	if first, err := net.Dial("tcp4", fmt.Sprintf("127.0.0.1:%d", port)); err == nil {
		first.Close()
	}
	said, err := askToKeep(port, der)
	if err != nil || !said || len(asked()) != 2 {
		t.Fatalf("asked %v, %q, %v", said, asked(), err)
	}
}

func TestAPhoneThatCannotBeAskedToKeepListeningStillGetsItsHelper(t *testing.T) {
	der := stored(t)
	key, _ := parseKey(der)
	var command string
	port := dropping(t, keepTries, oldPhone(&key.PublicKey, &command, "relay:0\n"))
	if err := StartHelper(port, der, apk, true); err != nil {
		t.Fatal(err)
	}
}
