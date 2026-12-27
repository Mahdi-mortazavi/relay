package relaywg

import (
	"errors"
	"sync"

	"github.com/Mahdi-mortazavi/relay/wg/internal/localadb"
)

// The gomobile-facing surface.
//
// gomobile only exports functions and methods whose parameters and returns are
// a narrow set of types — strings, numbers, booleans, errors, and pointers to
// exported structs from this package. Everything below is written to that rule,
// which is why the session is addressed by an opaque handle instead of by
// returning *Endpoint: a struct with unexported fields and a sync.Mutex does
// not survive the bridge.
//
// Keeping this in its own file also keeps the shape of the real code from being
// bent around the bridge's limitations.

var (
	activeMu     sync.Mutex
	active       *Endpoint
	activeBridge *TcpBridge
)

// StartEndpoint brings up Full Mode from a wireguard-go IPC configuration.
//
// One endpoint at a time, by design: the phone shares one connection, and a
// second endpoint would quietly fight the first for the UDP port. Starting
// while one is running stops the old one first, so a restart after a network
// change is a single call rather than a stop/start the caller has to sequence
// correctly.
func StartEndpoint(ipcConfig string) error {
	return StartEndpointVia(ipcConfig, "")
}

// StartEndpointVia is StartEndpoint with somewhere else to send the traffic it
// forwards: a SOCKS5 address, in practice a VPN client's own local port, or
// empty for the phone's default route.
//
// The reason it is worth a second entry point is in upstream.go. An Android VPN
// captures by UID, so leaving Relay inside the tunnel means the phone cannot
// answer the PC at all, and taking Relay out of it means the PC gets the
// phone's connection rather than the phone's VPN. Going through the VPN's own
// proxy is the only arrangement that gives both.
//
// A separate function rather than a parameter on StartEndpoint because gomobile
// generates the Kotlin binding from the signature, and the old one has callers.
func StartEndpointVia(ipcConfig, upstreamProxy string) error {
	activeMu.Lock()
	defer activeMu.Unlock()

	if active != nil {
		active.Stop()
		active = nil
	}

	endpoint, err := StartVia(ipcConfig, upstreamProxy)
	if err != nil {
		return err
	}
	active = endpoint
	return nil
}

// SetEndpointUpstream re-points the running endpoint's forwarders at a SOCKS5
// address, or at the phone's default route when empty, without restarting the
// tunnel. See Endpoint.SetUpstream.
//
// Its own entry point for the same reason StartEndpointVia is: the Kotlin side
// looks it up reflectively, so an app built against an older library keeps
// working and simply cannot switch routes mid-session.
func SetEndpointUpstream(upstreamProxy string) error {
	activeMu.Lock()
	defer activeMu.Unlock()
	if active == nil {
		return errors.New("relaywg: no endpoint is running")
	}
	return active.SetUpstream(upstreamProxy)
}

// EndpointNetworkChanged is Endpoint.NetworkChanged for the running endpoint, if any.
func EndpointNetworkChanged() {
	activeMu.Lock()
	defer activeMu.Unlock()
	active.NetworkChanged()
}

// EndpointSayGoodbye is Endpoint.SayGoodbye for the running endpoint, if any.
func EndpointSayGoodbye() {
	activeMu.Lock()
	defer activeMu.Unlock()
	active.SayGoodbye()
}

// StopEndpoint tears down whatever is running. Safe to call when nothing is:
// teardown is called from paths that are already unwinding from a failure.
func StopEndpoint() {
	activeMu.Lock()
	defer activeMu.Unlock()
	if activeBridge != nil {
		activeBridge.Stop()
		activeBridge = nil
	}
	if active != nil {
		active.Stop()
		active = nil
	}
}

// IsRunning reports whether an endpoint is up, so the Kotlin side can answer
// "is Full Mode actually on?" without keeping its own copy of that state and
// having the two disagree.
func IsRunning() bool {
	activeMu.Lock()
	defer activeMu.Unlock()
	return active != nil
}

// LastHandshakeUnix is when the laptop last completed a handshake, in seconds
// since the epoch; 0 when it never has, and 0 when nothing is running.
//
// The phone's screen is driven by this: it is the only honest signal that a PC
// is really there, since a UDP port answers the same whether or not anyone is
// listening on the far side.
func LastHandshakeUnix() int64 {
	activeMu.Lock()
	defer activeMu.Unlock()
	return active.LastHandshakeUnix()
}

// BytesReceived and BytesSent are the tunnel's counters, from the phone's point
// of view. Exposed as int64 because gomobile carries that across unchanged and
// a byte count on a long session does not fit in an int32.
func BytesReceived() int64 {
	activeMu.Lock()
	defer activeMu.Unlock()
	return active.BytesReceived()
}

func BytesSent() int64 {
	activeMu.Lock()
	defer activeMu.Unlock()
	return active.BytesSent()
}

// FailedDials is how many of the PC's connections this phone could not open. A PC
// asking for a host that is not there counts too, so it is a rate that means
// something and not a single one.
func FailedDials() int64 {
	activeMu.Lock()
	defer activeMu.Unlock()
	return active.FailedDials()
}

// AddPeer adds or updates a client peer on the running endpoint.
func AddPeer(publicKeyHex, allowedIPs string) error {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.AddPeer(publicKeyHex, allowedIPs)
}

// RemovePeer removes a client peer from the running endpoint.
func RemovePeer(publicKeyHex string) error {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.RemovePeer(publicKeyHex)
}

// PeerCount reports how many peers are currently configured.
func PeerCount() int {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.PeerCount()
}

// PeersStatsJSON returns a JSON array of per-peer WireGuard statistics.
func PeersStatsJSON() string {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.PeersStatsJSON()
}

// ActiveFlowsJSON returns a JSON array of live forwarded TCP/UDP flows.
func ActiveFlowsJSON() string {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.ActiveFlowsJSON()
}

// SetTunnelDNS configures custom DNS IP and/or DoH URL inside the tunnel.
func SetTunnelDNS(customDNS, dohURL string) error {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.SetTunnelDNS(customDNS, dohURL)
}

// SetTrafficLimits configures upload/download throttles (bytes/sec) and session byte quota.
func SetTrafficLimits(upBytesPerSec, downBytesPerSec, quotaBytes int64) {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	ep.SetTrafficLimits(upBytesPerSec, downBytesPerSec, quotaBytes)
}

func QuotaUsedBytes() int64 {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.QuotaUsedBytes()
}

func QuotaExceeded() bool {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.QuotaExceeded()
}

func EnableICMPRelay(on bool) bool {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.EnableICMPRelay(on)
}

func AddInboundForward(listenIP string, listenPort int, targetIP string, targetPort int, proto string) error {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.AddInboundForward(listenIP, listenPort, targetIP, targetPort, proto)
}

func RemoveInboundForward(listenPort int, proto string) error {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.RemoveInboundForward(listenPort, proto)
}

func InboundForwardsJSON() string {
	activeMu.Lock()
	ep := active
	activeMu.Unlock()
	return ep.InboundForwardsJSON()
}

// StartWgTcpBridge starts a length-framed TCP->UDP bridge on loopback for ADB USB forwarding.
func StartWgTcpBridge(listenPort, wgPort int) (int, error) {
	activeMu.Lock()
	defer activeMu.Unlock()
	if activeBridge != nil {
		activeBridge.Stop()
		activeBridge = nil
	}
	listenAddr := "127.0.0.1:0"
	if listenPort > 0 && listenPort <= 65535 {
		listenAddr = "127.0.0.1:" + itoa(listenPort)
	}
	b, err := StartTcpBridge(listenAddr, wgPort)
	if err != nil {
		return 0, err
	}
	activeBridge = b
	return b.Port(), nil
}

func StopWgTcpBridge() {
	activeMu.Lock()
	defer activeMu.Unlock()
	if activeBridge != nil {
		activeBridge.Stop()
		activeBridge = nil
	}
}

func itoa(v int) string {
	if v == 0 {
		return "0"
	}
	var buf [12]byte
	i := len(buf)
	for v > 0 {
		i--
		buf[i] = byte('0' + v%10)
		v /= 10
	}
	return string(buf[i:])
}

// NewLocalAdbKey makes the key this phone's wireless debugging will know Relay by
// (ADR-0018). The Kotlin side keeps it, encrypted.
func NewLocalAdbKey() ([]byte, error) {
	return localadb.NewKey()
}

// PairLocalAdb pairs key with this phone, by the code Android is showing. The error's
// text is "wrong code" when that is all that was wrong; an error is a string across the bridge.
func PairLocalAdb(port int, code string, key []byte) error {
	return localadb.Pair(port, code, key)
}

// StartLocalHelper starts Relay's helper from its installed APK. The error's text is
// "not paired" when the phone does not know key.
func StartLocalHelper(port int, key []byte, apk string) error {
	return localadb.StartHelper(port, key, apk, false)
}

// StartLocalHelperKept is StartLocalHelper, and leaves a way to start it again without
// Wi-Fi until the phone restarts (ADR-0020).
func StartLocalHelperKept(port int, key []byte, apk string) error {
	return localadb.StartHelper(port, key, apk, true)
}

// RestartLocalHelper starts it that way.
func RestartLocalHelper(key []byte, apk string) error {
	return localadb.StartKeptHelper(key, apk)
}

// CloseLocalAdb closes what StartLocalHelperKept left open.
func CloseLocalAdb(key []byte) error {
	return localadb.StopKeeping(key)
}
