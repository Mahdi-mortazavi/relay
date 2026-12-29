// Package localadb is an adb client for the phone it runs on, with two uses: pairing with
// Android's wireless debugging, and starting Relay's own helper through it (ADR-0018),
// also after the network it began on has gone (ADR-0020). It speaks to 127.0.0.1 only,
// and has no call that runs any other command.
//
// Written from AOSP's packages/modules/adb: pairing_connection, pairing_auth, protocol.txt.
package localadb

import (
	"crypto"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"regexp"
	"slices"
	"strings"
	"syscall"
	"time"
)

var (
	// ErrWrongCode means the port is a pairing port and the code is not its code.
	ErrWrongCode = errors.New("wrong code")
	// ErrNotPaired means the phone does not know this key, or no longer does.
	ErrNotPaired = errors.New("not paired")

	errPath = errors.New("not the path of an installed APK")
)

const (
	// KeyName is what Android calls this key in its list of paired devices.
	KeyName = "Relay@this-phone"

	pairPatience = 15 * time.Second
	// Relay's own process starts twice on the way, on a phone that may be slow.
	startPatience = 60 * time.Second
	keptPatience  = 30 * time.Second
	keepTries     = 3
	askPatience   = 10 * time.Second
	// How long a port has to refuse before it counts as closed.
	closedPatience = 3 * time.Second

	// KeptPort is where adb listens when it is told to with "adb tcpip", as by convention.
	KeptPort = 5555
)

// --- the key ------------------------------------------------------------------------

// NewKey makes the key a phone will know Relay by, as PKCS #8. 2048 is what adb has.
func NewKey() ([]byte, error) {
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		return nil, err
	}
	return x509.MarshalPKCS8PrivateKey(key)
}

func parseKey(der []byte) (*rsa.PrivateKey, error) {
	any, err := x509.ParsePKCS8PrivateKey(der)
	if err != nil {
		return nil, err
	}
	key, ok := any.(*rsa.PrivateKey)
	if !ok || key.Size() != 256 {
		return nil, errors.New("not a 2048-bit RSA key")
	}
	return key, nil
}

// androidKey is the public key as adb writes it: libcrypto_utils' struct, in base64.
func androidKey(key *rsa.PublicKey) string {
	word := new(big.Int).Lsh(big.NewInt(1), 32)
	inverse := new(big.Int).ModInverse(key.N, word)
	rr := new(big.Int).Lsh(big.NewInt(1), 2*2048)
	little := func(n *big.Int) []byte {
		b := n.FillBytes(make([]byte, 256))
		slices.Reverse(b)
		return b
	}
	b := binary.LittleEndian.AppendUint32(nil, 2048/32)
	b = binary.LittleEndian.AppendUint32(b, uint32(word.Sub(word, inverse).Uint64()))
	b = append(b, little(key.N)...)
	b = append(b, little(rr.Mod(rr, key.N))...)
	b = binary.LittleEndian.AppendUint32(b, uint32(key.E))
	return base64.StdEncoding.EncodeToString(b)
}

func certificate(key *rsa.PrivateKey) (tls.Certificate, error) {
	template := &x509.Certificate{
		SerialNumber: big.NewInt(1),
		Subject:      pkix.Name{CommonName: "Relay"},
		// The phone reads the key and not the dates, and its clock may be anywhere.
		NotBefore: time.Unix(0, 0),
		NotAfter:  time.Date(2100, 1, 1, 0, 0, 0, 0, time.UTC),
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, err
}

// --- connecting -----------------------------------------------------------------------

func dial(port int, patience time.Duration) (net.Conn, error) {
	c, err := net.DialTimeout("tcp4", fmt.Sprintf("127.0.0.1:%d", port), 5*time.Second)
	if err != nil {
		return nil, err
	}
	return c, c.SetDeadline(time.Now().Add(patience))
}

func secure(c net.Conn, key *rsa.PrivateKey) (*tls.Conn, error) {
	cert, err := certificate(key)
	if err != nil {
		return nil, err
	}
	s := tls.Client(c, &tls.Config{
		MinVersion: tls.VersionTLS13,
		// The phone's certificate is one it made up, and adb has nothing to check it
		// against. Pairing proves the phone by the code; ADR-0018 says what is left.
		InsecureSkipVerify: true,
		// Always, or Go would send nothing when the phone names only keys it knows.
		GetClientCertificate: func(*tls.CertificateRequestInfo) (*tls.Certificate, error) { return &cert, nil },
	})
	return s, s.Handshake()
}

// --- pairing --------------------------------------------------------------------------

const (
	packetSpake2   = 0
	packetPeerInfo = 1

	typeRSAPublicKey = 0
	typeDeviceGUID   = 1

	peerInfoSize = 8192
)

// Pair has the phone's pairing port accept the key, with the code the phone is showing.
func Pair(port int, code string, der []byte) error {
	key, err := parseKey(der)
	if err != nil {
		return err
	}
	c, err := dial(port, pairPatience)
	if err != nil {
		return err
	}
	defer c.Close()
	s, err := secure(c, key)
	if err != nil {
		return err
	}
	_, err = exchange(s, true, code, peerInfo(typeRSAPublicKey, androidKey(&key.PublicKey)+" "+KeyName))
	return err
}

func peerInfo(kind byte, text string) []byte {
	b := make([]byte, peerInfoSize)
	b[0] = kind
	copy(b[1:peerInfoSize-1], text)
	return b
}

// exchange proves the code to the other side, and swaps peer infos under the key that gives.
func exchange(c *tls.Conn, client bool, code string, mine []byte) ([]byte, error) {
	if err := c.Handshake(); err != nil {
		return nil, err
	}
	state := c.ConnectionState()
	// Ties the code to this very TLS session. The label's zero is part of it.
	bound, err := state.ExportKeyingMaterial("adb-label\x00", nil, 64)
	if err != nil {
		return nil, err
	}
	auth := newSpake2(client, append([]byte(code), bound...))
	if err := writePacket(c, packetSpake2, auth.message); err != nil {
		return nil, err
	}
	theirs, err := readPacket(c, packetSpake2)
	if err != nil {
		return nil, err
	}
	material, err := auth.key(theirs)
	if err != nil {
		return nil, err
	}
	secret, err := hkdf.Key(sha256.New, material, nil, "adb pairing_auth aes-128-gcm key", 16)
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(secret)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	// adb counts each direction from zero, under one key: the first message each way
	// shares a nonce. One message each way is all there is.
	nonce := make([]byte, gcm.NonceSize())
	if err := writePacket(c, packetPeerInfo, gcm.Seal(nil, nonce, mine, nil)); err != nil {
		return nil, err
	}
	sealed, err := readPacket(c, packetPeerInfo)
	if err != nil {
		return nil, err
	}
	info, err := gcm.Open(nil, nonce, sealed, nil)
	if err != nil {
		return nil, ErrWrongCode
	}
	if len(info) != peerInfoSize {
		return nil, errors.New("a peer info of the wrong size")
	}
	return info, nil
}

func writePacket(w io.Writer, kind byte, payload []byte) error {
	_, err := w.Write(append(binary.BigEndian.AppendUint32([]byte{1, kind}, uint32(len(payload))), payload...))
	return err
}

func readPacket(r io.Reader, kind byte) ([]byte, error) {
	header := make([]byte, 6)
	if _, err := io.ReadFull(r, header); err != nil {
		return nil, err
	}
	size := binary.BigEndian.Uint32(header[2:])
	if header[0] != 1 || header[1] != kind || size == 0 || size > 2*peerInfoSize {
		return nil, errors.New("not a pairing packet")
	}
	payload := make([]byte, size)
	_, err := io.ReadFull(r, payload)
	return payload, err
}

// --- the one command --------------------------------------------------------------------

const (
	cmdCNXN = 0x4e584e43
	cmdSTLS = 0x534c5453
	cmdAUTH = 0x48545541
	cmdOPEN = 0x4e45504f
	cmdOKAY = 0x59414b4f
	cmdWRTE = 0x45545257
	cmdCLSE = 0x45534c43

	adbVersion = 0x01000001
	tlsVersion = 0x01000000
	maxData    = 4096
	maxSaid    = 64 << 10
	stream     = 1
	askStream  = 2 // May follow the other on one connection.

	authToken     = 1
	authSignature = 2
)

type message struct {
	command, arg0, arg1 uint32
	data                []byte
}

func send(w io.Writer, m message) error {
	var sum uint32 // Read only by daemons from before TLS, and cheap.
	for _, b := range m.data {
		sum += uint32(b)
	}
	var b []byte
	for _, field := range []uint32{m.command, m.arg0, m.arg1, uint32(len(m.data)), sum, ^m.command} {
		b = binary.LittleEndian.AppendUint32(b, field)
	}
	_, err := w.Write(append(b, m.data...))
	return err
}

func receive(r io.Reader) (message, error) {
	b := make([]byte, 24)
	if _, err := io.ReadFull(r, b); err != nil {
		return message{}, err
	}
	field := func(i int) uint32 { return binary.LittleEndian.Uint32(b[4*i:]) }
	// Before the two have agreed on a size, a daemon may send its own banner in full.
	if field(5) != ^field(0) || field(3) > maxSaid {
		return message{}, errors.New("not an adb message")
	}
	m := message{field(0), field(1), field(2), make([]byte, field(3))}
	_, err := io.ReadFull(r, m.data)
	return m, err
}

// The same rule the Windows app has for the path it puts in a shell command.
var apkPath = regexp.MustCompile(`\A/[A-Za-z0-9_~=/.+-]+/base\.apk\z`)

// StartHelper starts Relay's own helper from its installed APK, as ADR-0017 has a PC do.
// With keep, the phone's debugging also stays reachable at [KeptPort] until it restarts,
// so that StartKeptHelper can start it again without Wi-Fi (ADR-0020).
func StartHelper(port int, der []byte, apk string, keep bool) error {
	if !apkPath.MatchString(apk) {
		return errPath
	}
	if !keep {
		return start(port, der, apk)
	}
	asked, err := askToKeep(port, der)
	if errors.Is(err, ErrNotPaired) {
		return err
	}
	if err != nil {
		time.Sleep(time.Second) // The last one may still be on its way out.
		return start(port, der, apk)
	}
	// The daemon restarts to do that. One that was listening there before may answer
	// once more on its way out.
	patience := 3 * time.Second
	if asked {
		patience = keptPatience
	}
	for until := time.Now().Add(patience); time.Now().Before(until); {
		if asked {
			time.Sleep(time.Second)
		}
		if err = start(KeptPort, der, apk); err == nil || errors.Is(err, ErrNotPaired) {
			return err
		}
		time.Sleep(time.Second)
	}
	// A phone that will not listen there still has its helper, as without keep. After a
	// restart of the daemon this port is another one, which is announced and tried next.
	return start(port, der, apk)
}

// StartKeptHelper starts it at [KeptPort], when an earlier StartHelper left that open.
func StartKeptHelper(der []byte, apk string) error {
	if !apkPath.MatchString(apk) {
		return errPath
	}
	return start(KeptPort, der, apk)
}

// StopKeeping closes [KeptPort] again. The daemon restarts, which ends the helper too.
func StopKeeping(der []byte) error {
	return stopKeeping(KeptPort, der, closedPatience)
}

// stopKeeping asks until the port is seen to be closed. A daemon can restart without having
// done what it was asked, and then it listens there again: seen on Android 14.
func stopKeeping(port int, der []byte, patience time.Duration) error {
	var err error
	for range 5 {
		if err = ask(port, der, "usb:"); errors.Is(err, ErrNotPaired) {
			return err
		}
		// A daemon that is only restarting refuses too, but not for this long.
		for until := time.Now().Add(patience); ; time.Sleep(patience / 10) {
			said, err := listening(port, der)
			if errors.Is(err, syscall.ECONNREFUSED) {
				if time.Now().After(until) {
					return nil
				}
				continue
			}
			if err == nil && said != fmt.Sprint(KeptPort) {
				return nil // It listens for a reason of its own, as an emulator does.
			}
			if err == nil || time.Now().After(until) {
				break
			}
		}
	}
	return errors.Join(errors.New("the debugging port is still open"), err)
}

// listening is the port the daemon was told to keep, by its own word.
func listening(port int, der []byte) (string, error) {
	c, err := connect(port, der)
	if err != nil {
		return "", err
	}
	defer c.Close()
	said, err := shell(c, keptPortCommand)
	return strings.TrimSpace(said), err
}

// askToKeep is keepListening, again when the connection fails: a daemon can drop one right
// after letting it in (seen on Android 11), and asking twice does no harm.
func askToKeep(port int, der []byte) (asked bool, err error) {
	for try := 1; ; try++ {
		asked, err = keepListening(port, der)
		if err == nil || errors.Is(err, ErrNotPaired) || try == keepTries {
			return asked, err
		}
		time.Sleep(time.Second)
	}
}

// keepListening reports whether the daemon had to be asked. Both questions go over one
// connection: adbd on Android 11 drops one that comes while it is still taking down the one
// before, so a second connection right after the first was lost every time it was tried.
func keepListening(port int, der []byte) (asked bool, err error) {
	c, err := connect(port, der)
	if err != nil {
		return false, err
	}
	defer c.Close()
	said, err := shell(c, keptPortCommand)
	if err != nil {
		return false, err
	}
	if strings.TrimSpace(said) == fmt.Sprint(KeptPort) {
		return false, nil
	}
	return true, askOn(c, fmt.Sprintf("tcpip:%d", KeptPort))
}

const keptPortCommand = "getprop service.adb.tcp.port"

// ask has the daemon do one of the things it does by restarting itself, which can end
// the connection before it has answered.
func ask(port int, der []byte, service string) error {
	c, err := connect(port, der)
	if err != nil {
		return err
	}
	defer c.Close()
	return askOn(c, service)
}

func askOn(c net.Conn, service string) error {
	if err := send(c, message{cmdOPEN, askStream, 0, []byte(service + "\x00")}); err != nil {
		return err
	}
	// It answers OKAY before it begins and speaks when it is done. To hang up in between can
	// end the daemon with nothing done, so this waits for that, or for the connection to go.
	_ = c.SetDeadline(time.Now().Add(askPatience))
	for {
		m, err := receive(c)
		if err != nil || m.arg1 == askStream && (m.command == cmdWRTE || m.command == cmdCLSE) {
			return nil
		}
	}
}

func start(port int, der []byte, apk string) error {
	c, err := connect(port, der)
	if err != nil {
		return err
	}
	defer c.Close()
	said, err := shell(c, "CLASSPATH="+apk+" app_process /system/bin io.relay.app.net.lan.HelperMain start; echo relay:$?")
	if err != nil {
		return err
	}
	if !slices.Contains(strings.Split(said, "\n"), "relay:0") {
		return fmt.Errorf("the starter did not start: %q", said)
	}
	return nil
}

// connect is let in with the key, over TLS where wireless debugging listens and by adb's
// older challenge at a plain port. A key the phone does not know is never offered to it:
// Android would ask the person about it.
func connect(port int, der []byte) (net.Conn, error) {
	key, err := parseKey(der)
	if err != nil {
		return nil, err
	}
	c, err := dial(port, startPatience)
	if err != nil {
		return nil, err
	}
	in, err := enter(c, key)
	if err != nil {
		c.Close()
		return nil, err
	}
	return in, nil
}

func enter(c net.Conn, key *rsa.PrivateKey) (net.Conn, error) {
	if err := send(c, message{cmdCNXN, adbVersion, maxData, []byte("host::\x00")}); err != nil {
		return nil, err
	}
	m, err := receive(c)
	if err != nil {
		return nil, err
	}
	switch {
	case m.command == cmdSTLS:
		if err := send(c, message{command: cmdSTLS, arg0: tlsVersion}); err != nil {
			return nil, err
		}
		s, err := secure(c, key)
		if err != nil {
			return nil, err
		}
		// In TLS 1.3 this side is done before the phone has looked at the key, so its
		// refusal arrives here.
		if m, err := receive(s); err != nil {
			if refused := new(net.OpError); errors.As(err, &refused) && refused.Op == "remote error" {
				return nil, ErrNotPaired
			}
			return nil, err
		} else if m.command != cmdCNXN {
			return nil, errors.New("the phone did not connect")
		}
		return s, nil
	case m.command == cmdAUTH && m.arg0 == authToken && len(m.data) == sha1.Size:
		// adb signs the token as if it were a SHA-1 digest.
		signature, err := rsa.SignPKCS1v15(nil, key, crypto.SHA1, m.data)
		if err != nil {
			return nil, err
		}
		if err := send(c, message{cmdAUTH, authSignature, 0, signature}); err != nil {
			return nil, err
		}
		m, err := receive(c)
		switch {
		case err != nil:
			return nil, err
		case m.command == cmdAUTH:
			return nil, ErrNotPaired
		case m.command != cmdCNXN:
			return nil, errors.New("the phone did not connect")
		}
		return c, nil
	}
	return nil, errors.New("not a debugging port that checks a key")
}

func shell(c io.ReadWriter, command string) (string, error) {
	if err := send(c, message{cmdOPEN, stream, 0, []byte("shell:" + command + "\x00")}); err != nil {
		return "", err
	}
	var said []byte
	for {
		m, err := receive(c)
		switch {
		case err != nil:
			return "", err
		case m.arg1 != stream: // Not about this one.
		case m.command == cmdCLSE:
			return string(said), nil
		case m.command == cmdWRTE:
			if said = append(said, m.data...); len(said) > maxSaid {
				return "", errors.New("the phone said too much")
			}
			if err := send(c, message{command: cmdOKAY, arg0: stream, arg1: m.arg0}); err != nil {
				return "", err
			}
		}
	}
}
