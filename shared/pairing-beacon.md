# Pairing beacon and short code — contract (v1)

The typed-code path in [`typed-code.md`](typed-code.md) makes the code carry the
address, which is why it needs eight characters. Reading eight characters off a
phone screen and typing them on a keyboard is the slowest part of setup, and the
one people get wrong.

This replaces it. The phone announces itself on the local network, so the code no
longer has to carry anything — it only has to pick one phone out of the few that
answered. Two digits is enough for that, and two digits is something a person
reads once and types without looking back.

## What the code is, and what it is not

The code is a **selector, not a secret**. Two digits is a hundred possibilities;
treating it as a password would be indefensible. Anything on the same network can
see the beacon and reach the phone's port whether or not it knows the code, which
was equally true of the eight-character code — it was never a secret either, only
an address in disguise.

What makes the pairing safe is the phone: the first time a computer tries to use
the proxy, sharing stops and waits for the person holding the phone to allow it,
with the computer's address shown. See "Approval" below. The code chooses; the
human consents.

## The beacon

While sharing is on, the phone sends a UDP datagram to the broadcast address of
each connected interface, port **47654**, every **1000 ms**, and one final
datagram when sharing stops (`state: "stopped"`), so a listener drops it
immediately rather than after a timeout.

**Each datagram carries the address of the interface it leaves by**, not one
address reused for all of them. A broadcast only reaches the link it is sent
on, so a client on the USB link that is told the phone's Wi-Fi address has been
told an address it cannot reach — which is exactly how USB tethering used to
fail: the beacon arrived, the phone appeared, and nothing could connect to it.

Payload is UTF-8 JSON, one object, no whitespace requirements:

```json
{
  "v": 1,
  "code": "42",
  "mode": "socks5",
  "host": "192.168.43.1",
  "port": 1080,
  "name": "Pixel 4a",
  "state": "sharing",
  "link": "hotspot"
}
```

| field   | type   | rule                                                             |
|---------|--------|------------------------------------------------------------------|
| `v`     | int    | `1`. A listener MUST ignore any object whose `v` it does not know. |
| `code`  | string | Exactly two digits, `"10"`–`"99"`. See below.                     |
| `mode`  | string | `socks5` or `wireguard`, matching the QR payload's `mode`.         |
| `host`  | string | The address a client should connect to — the phone's address on that interface. |
| `port`  | int    | 1–65535.                                                          |
| `name`  | string | Device name, ≤ 32 chars, for display. MAY be absent.               |
| `state` | string | `sharing` or `stopped`.                                           |
| `pairingPort` | int | 1–65535. Where to ask for a configuration. MAY be absent, and then this phone can only be paired by QR. |
| `link`  | string | `usb`, `wifi` or `hotspot` — how *this* datagram left the phone. MAY be absent; a listener that does not know it ignores it. |
| `blocked` | string | `replies` — this phone knows its replies are not leaving it, so a pairing is not expected to succeed. MAY be absent, and absent means only that nothing is *known* to be wrong. A listener that does not know the value ignores the field. See below. |

The keys a `mode: wireguard` phone needs are **not** in the beacon and never can
be: a beacon is broadcast, unauthenticated, and readable by anything on the
network. A listener that tried to build a tunnel out of the beacon's fields
alone would produce a configuration the other end refuses.

The code still works, because the beacon carries a `pairingPort` instead of
keys, and the configuration is fetched over a short TCP exchange that the person
holding the phone has to allow — see [The pairing exchange](#the-pairing-exchange)
below, and [ADR-0009](../docs/adr/0009-full-mode-only-and-code-pairing.md) for
why it is shaped this way. A beacon that omits `pairingPort` announces a phone
that can only be paired by QR; a listener MUST show it, MUST NOT offer it as
connectable by code, and MUST say the QR is the way in
(`ERR_FULL_MODE_NEEDS_QR`) rather than reporting the code as invalid. Reporting
a correct code as invalid is how a working pair of apps comes to look
incompatible.

A datagram that fails any rule is dropped in silence. Beacons are not
authenticated, so a listener MUST treat every field as untrusted display data:
`name` in particular is attacker-controlled and must never be interpolated
anywhere it could be executed.

## The code

- Two digits, `10`–`99`. Ninety values, and none of them start with a zero, so
  there is no "did I need to type the leading zero" moment.
- Drawn with a cryptographically-seeded RNG at the start of each sharing
  session, and kept for the life of that session.
- Drawn blind. The phone does not survey the network first: listening long
  enough to be useful blocks the thread that starts sharing, and a frozen app
  is a worse outcome than a rare collision. `PairingCode.draw` accepts a set of
  codes to avoid, for a caller that already has that knowledge cheaply, but the
  phone does not gather it on this path. When given such a set it chooses
  uniformly from the codes still free, so it cannot hand back a code it was
  told to avoid while free ones remain.
- Two phones can therefore land on the same code. That case has an answer
  already — see `ERR_CODE_AMBIGUOUS` below, where the PC shows both device
  names and asks which one.

## The probe

A listener MAY also ask, instead of only waiting to be told. It sends this
datagram to the broadcast address of each of its own interfaces, port **47654**:

```json
{"v":1,"probe":1}
```

A phone that is sharing MUST answer it with one ordinary beacon, sent
**unicast** back to the sender's address and port — not broadcast, or the answer
would reach every listener but the one that asked. A phone that is not sharing
answers nothing.

This is not an optimisation. Windows Firewall blocks *unsolicited* inbound UDP
to an unelevated app by default, and Relay's installer is per-user and cannot
add a firewall rule. Passive listening therefore fails on many PCs with no
symptom the user can act on: the phone shows a code, the PC says no phone has
it. A datagram the PC sent first creates the outbound state entry that lets the
answer back in, so this is the path that works on a machine nobody configured.

Rules on both sides:

- A probe has no `code`, so a beacon parser rejects it. A responder MUST
  identify a probe by `probe` being present and truthy, and MUST ignore
  everything else it receives — including its own broadcasts, which the host
  loops back.
- A probe carries nothing about the sender beyond its source address, and the
  answer goes only there. Nothing in it is trusted.
- A listener SHOULD probe about once a second while it is actually looking, and
  MUST NOT rely on probing alone: on a network where broadcast reaches the phone
  but not back, the passive path is the one that works.

### The answer cannot always be sent

A responder MUST send the answer out of the interface that owns the address it
is advertising in `host`. **On Android it cannot do so while the phone's own VPN
captures the app** — and that is Relay's normal case, not an edge case.

Android routes an app's traffic by UID. A full-tunnel VPN claims every UID but
its own, so the responder's *unicast* answer is routed to the VPN's exit and
never reaches the PC, while its *broadcast* beacon, being link-scoped, bypasses
the tunnel and arrives normally. `send()` reports success either way, and
nothing is logged: the datagram simply goes the wrong way.

Nothing the app does with its own LAN sockets escapes it. Three things were tried:

| Attempt | Result |
|---|---|
| `Network.bindSocket` to the Wi-Fi network | `EPERM` — an app inside a VPN may not bind outside it |
| Binding the source address to the LAN address | routing unchanged; the UID rule still wins |
| `SO_BINDTODEVICE` | needs `CAP_NET_RAW` before Linux 5.7. After it, the answer leaves by the right interface, but see below |

Under a VPN that takes the default route, Android 11 and 14 drop the *probe*
before the app sees it, so no way of sending the answer helps. Measured in the
device lab; `docs/vpn-compat.md` → "What Android does with a PC's packet".

Escaping on the LAN requires `CONNECTIVITY_USE_RESTRICTED_NETWORKS`, which is
signature-level and not available to a normal app. The shell has it, and that is
how two other ways in work without touching the VPN: a helper under the shell's
UID ([ADR-0013](../docs/adr/0013-shizuku-lan-helper.md)), and a
[USB cable](#over-a-usb-cable), which does not use the LAN at all.

### `blocked`: the one thing the phone can still say

The paragraph above describes a phone that cannot answer. It can still
**broadcast** — that is the asymmetry: a link-scoped broadcast bypasses the
tunnel and arrives, while a unicast answer is routed into it and does not.

So the broadcast is the only channel that survives this failure, and `blocked`
is what rides it. A phone sets `blocked: "replies"` when it knows a pairing will
not complete:

- Android's **"Block connections without VPN"** reads as on. That setting drops
  every non-tunnel packet by definition, LAN replies included, so this is not an
  inference — it is what the switch does.
- Or the VPN **isolates the apps inside it**: Relay is inside a VPN app's tunnel (not
  one of Android's own VPN types), the VPN takes the IPv4 default route and takes or
  shuts off IPv6, it leaves nothing out, it refuses Relay a socket on any other
  network (so it did not call `allowBypass`), and the platform is one that filters by
  app. Android then drops what the PC sends before Relay sees it, as measured in
  `docs/vpn-compat.md`. If any one of these cannot be read, this is not a ground.
- Or a PC took a configuration and **no handshake came back** within the client's
  own timeout, which is direct evidence rather than a forecast.

**It must not be set on a guess.** When the phone cannot read the setting — the
key is `@hide` and some builds refuse — the field is absent, because absent means
"nothing known to be wrong" and that is the truthful answer.

This closes the case that was otherwise structurally unreachable: a capture
severe enough to stop the TCP handshake means `accept()` never returns, so the
phone shows no prompt **and** no warning, and the PC sees a phone it cannot pair
with and cannot explain. With this, the PC — the screen the person is actually
looking at — can tell them what to do on the phone.

#### Why the value is `replies` and not `lockdown`

The beacon is unauthenticated and broadcast to the whole link. Anything on that
network reads it.

`lockdown`, or `vpn`, would tell every device on a café or office Wi-Fi that this
phone's owner runs a VPN — which, for the people Relay is built for, is not a
neutral fact about a network setting. `replies` says only *"do not expect a
pairing to succeed"*, which is the entire amount the listener needs to act on.
**The explanation lives on the PC**, in its own local strings, where it is shown
to one person and broadcast to nobody.

A listener MUST treat an unrecognised value the same as an absent field, so a
later cause can be added without any client needing to change.

A phone whose LAN side is carried by a helper the VPN does not capture
([ADR-0013](../docs/adr/0013-shizuku-lan-helper.md)) MUST NOT send `replies` for
lockdown or isolation: its answers do reach the PC, and a listener that believed the field
would refuse a pairing that works.

This is a real conflict between two of Relay's own requirements rather than an
oversight. The proxy has to be *inside* the VPN or the shared traffic would not
use the VPN at all — which is the entire product — and anything inside the VPN
cannot answer a probe.

Consequences a listener has to be built around:

- Passive discovery is unaffected, so a PC that can receive unsolicited inbound
  UDP finds the phone normally. This is why the fault is invisible on any PC
  that has ever been told to allow the listener through.
- A PC that depends on the probe — the default Windows Firewall case, which is
  every fresh install — will **not** find a phone whose VPN captures it, however
  long it waits.
- The QR and the eight-character code carry the address and need no discovery,
  so they work where only discovery fails. Under a VPN that drops the PC's packets
  they do not help either; the helper and the cable do.

A responder that knows it is in this state SHOULD say so rather than present two
digits that cannot be resolved; how the apps should surface it is not yet
decided and is tracked in `docs/testing.md`.

## Discovery, on the listener

1. Bind UDP `47654` with address reuse, and join in on every interface.
2. Probe (above) while the pairing screen is open.
3. Keep the most recent beacon per `(host, port)`. Drop an entry when its last
   beacon is older than **5 s**, or immediately on `state: "stopped"`.
4. When the user enters two digits, connect to the entry whose `code` matches.
   - No match → `ERR_CODE_NOT_FOUND`: the phone is not sharing, or is on another
     network.
   - More than one match → `ERR_CODE_AMBIGUOUS`: show the device names and let
     the user pick. Ninety codes and two phones collide about one time in
     forty-five, so this is uncommon but not rare enough to leave unhandled.

## Following a phone that changes address

A phone's address is a DHCP lease. It changes on renewal, on rejoining the
network, on the router rebooting — and when it does, a client that dialled the
old one goes on dialling it. Full Mode's tunnel is the case that hurts: the PC
is the WireGuard initiator and the phone is the responder, and WireGuard's own
roaming only works the other way round. A responder learns an initiator's new
address from the packets it receives; an initiator is never told anything. So
the handshakes go to an address nobody is listening on, and the tunnel dies
some minutes later having reported nothing but success.

The beacon already carries the answer, because of what the code is:

> Drawn with a cryptographically-seeded RNG at the start of each sharing
> session, and kept for the life of that session.

and because keys are per pairing and discarded when sharing stops. Together
those give a client one inference:

**A beacon with the same `code` and `state: "sharing"` from a different `host`
is the same sharing session at a new address.** The keys it was given still
apply, so it MAY re-point an existing tunnel at the new `host`/`port` rather
than tearing it down and asking the person to pair again.

The same holds for the same `host` with a different `port`: a phone may move its
endpoint within a session. It says `stopped` for the old port first, so the two
are not taken for two phones. The **pairing** port is different. A phone listens
for pairing on 47655 whenever it can, because a code read off the screen
([typed-code.md](typed-code.md)) carries an address and no pairing port.

A client that does this MUST:

- Only follow while it holds a live configuration from *that* session. A code
  is two digits and gets redrawn every session, so the same digits from a phone
  that stopped and started sharing is a **different** session with different
  keys, and following it would point a tunnel at an endpoint that will refuse
  it. Holding a live tunnel is what distinguishes the two: sharing stopping
  kills the tunnel, so a client still connected cannot be looking at a new
  session.
- Keep discovery running for the life of the tunnel, not only while a pairing
  screen is open. On Windows this means continuing to probe: the firewall drops
  unsolicited inbound UDP to an unelevated app, so beacons announcing the new
  address do not arrive unless the PC has sent something first.
- Treat the new address as untrusted, exactly like every other beacon field.
  Re-pointing a tunnel is safe because it changes *where* packets are sent and
  nothing about *who* may answer — a peer that cannot complete a handshake with
  the existing keys gets nothing, so the worst a forged beacon achieves is the
  tunnel this client already had, broken.

A client that does not implement this is still correct; it just makes the
person pair again after every lease change.

### Two paths are not two addresses

A phone with a cable in and Wi-Fi on is on two links at once, and announces on
both — the same `code`, the same session, two different `host` values, arriving
a second apart forever. Read with the rule above and nothing else, that is a
phone moving house twice a second, and a client that followed it would re-point
its tunnel back and forth for as long as both links are up.

So the rule is narrower than "a different host":

> A different `host` is a **new address** only once the previous one has gone
> stale. While two hosts with the same `code` are both fresh — a beacon from
> each inside the 5 s window — they are **two paths to one phone**, and the
> client picks one rather than alternating.

Which to pick is what `link` is for.

`usb` first: nothing else shares the medium with a cable, it works with no Wi-Fi
in range at all, and it costs the phone no battery holding an access point up.
Note what is *not* claimed — that it is faster. That has not been measured, and
a good 5 GHz link can beat USB 2.0's RNDIS throughput.

Then `wifi`, then `hotspot`. Hearing both means the PC is on a shared LAN *and*
on the phone's own access point, which needs two adapters and is rare; when it
happens, the router's network is the better-provisioned of the two and the phone's
softAP is a low-power radio doing a second job. A beacon with no `link` sorts
last, because an older phone that does not send one is announcing the single
address it always did.

This ranking is the *listener's*. The phone's own choice of which single address
to print in a QR ranks `hotspot` above `wifi`, and deliberately: someone reading
a code off the phone's screen is almost certainly on the phone's hotspot, whereas
a PC that *heard* the station-Wi-Fi beacon has proven it is on that LAN. The two
answer different questions and are asserted separately on each side.

Having chosen, a client SHOULD stay on that path until it stops working, rather
than switching the moment a nominally better one appears: a tunnel that survives
is worth more than a tunnel on the theoretically fastest link.

### What an older client does with a second path

Measured, not reasoned about: Relay 2.7.1 — the released Windows client — keys a
phone by its address, so two addresses for one code are two phones to it. On a
laptop that is on the cable *and* Wi-Fi, which is the ordinary way to plug a
cable in, it lists the same phone twice and refuses to connect:

> Two phones are showing that code (SM-A307FN, SM-A307FN). Stop sharing on the
> one you don't want.

Advice nobody can act on, about a phone that is one phone. And it is not enough
to broadcast a single address instead: that client probes on *every* interface,
so a dual-homed laptop gets one unicast answer per link and collides just the
same.

So the version field does the job it exists for. A phone announces:

| | |
|---|---|
| `"v": 1` | on its **best** path — the one address it would have advertised before paths existed, chosen by the same ranking |
| `"v": 2` | on every **additional** path |

A v1 client requires `v == 1` and drops the rest, so it is left with exactly one
address: the best of the phone's links, rather than an arbitrary one. That is no
worse than it is today, and usually better. A v2 client accepts both and sees
every path.

The same rule governs a probe answer — v1 when the asker is on the phone's best
path, v2 otherwise. Answering every probe with v1 would put two v1 addresses in
front of a dual-homed old client, which is the whole case this rule exists to
prevent.

What an old client still cannot do is find a phone when it is on a link that is
*not* that phone's best path and hears nothing else. That is not new: a phone has
always advertised one best address, and a client on another link has always been
handed something it could not route to.

A client MUST reject a version it does not know rather than guessing. Accepting
`v: 3` on the strength of "2 worked" is how a field that changes meaning gets
read with the old meaning.

This bump is the **beacon's alone**. The probe (`{"v":1,"probe":1}`) and the
pairing request each carry their own `v`, neither of which has moved, and a
phone still answers only a v1 probe. They are separate messages that happen to
share a field name; widening the wrong one would let a stranger's datagram
through a door this one never opened.

The same goes for the **port**. A phone that goes over to its helper, or comes back from it, says
another `port` at the same `host`. At one `host` there is one phone with one tunnel, so a client MUST
drop an earlier entry with that `host` and `code` when another `port` arrives.

A phone MAY start sharing before its helper stands, so that its code can be shown at once. Until the
helper has come or failed it MUST NOT send `blocked`, and its pairing port may not answer yet: a
client SHOULD wait for that connection at least 9 seconds. It SHOULD also follow the phone **while it
waits for the first handshake**, and not only afterwards: at the old port that handshake never comes.

A phone MAY also send its beacon to single PCs that paired with it lately, from port 47654 and only
on a network it is on now. To a PC it is a beacon like any other.

### When the phone says that it is blocked in the middle of a session

A client whose phone has stopped answering, and which hears `blocked: "replies"` from it for some
seconds, SHOULD end the session and say why. It MUST NOT do so because of the beacon alone, which
anybody on the network can send, and not while a kill switch is on.

## The pairing exchange

Two digits select a phone. This is how the PC then gets a configuration it can
actually dial, without a key ever touching a broadcast.

The phone listens on TCP `pairingPort` while it is sharing. One request per
connection, UTF-8 JSON, one object per line, `\n`-terminated.

**The PC asks:**

```json
{"v":1,"pair":1,"addr":1,"name":"MAHDI-LAPTOP"}
```

`addr` is `1` when this PC uses the `clientAddress` it is given instead of always
being `10.13.37.2`. Every PC after 2.12 sends it; absent, or anything but the
number `1`, means it does not. What that decides is in
[Addresses inside the tunnel](#addresses-inside-the-tunnel).

`name` is optional, ≤ 32 chars, and is shown to the person being asked so the
prompt names a computer rather than only an address. It is attacker-controlled
display data like every other name here.

`key` is optional too: this PC's identity for [Trusted computers](#trusted-computers),
the base64 of a 65-byte uncompressed P-256 public key (`0x04 ‖ X ‖ Y`). A phone
that does not know the field ignores it, and a PC that sends none is served
exactly as before, so neither side needs the other to be new.

```json
{"v":1,"pair":1,"addr":1,"name":"MAHDI-LAPTOP","key":"BCTS…"}
```

**If the request carries a well-formed `key`, the phone answers with a challenge
before anything else**, on its own line:

```json
{"v":1,"challenge":"AAECAwQF…"}
```

`challenge` is 32 bytes from a cryptographic RNG, base64, fresh for this
connection and never reused. The PC replies, within the same 10 s the phone gives
any silent connection, with a proof — its signature over the challenge:

```json
{"v":1,"proof":"MEUCIQ…"}
```

`proof` is the base64 of 64 bytes: an ECDSA signature over SHA-256 of

    "relay-trust-v1" ‖ LF ‖ challenge ‖ key

as the IEEE P1363 pair `r ‖ s` (32 bytes each, big-endian), **not** DER. Then the
exchange carries on exactly as below — the phone holds the request, asks the
person, and answers once. What the proof changes is decided in
[Trusted computers](#trusted-computers). A PC that sent a `key` and gets a
`challenge` MUST answer it; a PC that gets no `challenge` is talking to a phone
that does not know about keys, and waits for the final reply as before.

**The phone answers, once, after the person decides.** On Allow:

```json
{"v":1,"ok":1,"host":"192.168.1.14","port":51820,
 "wg":{"serverPublicKey":"…","clientPrivateKey":"…",
       "allowedIps":"0.0.0.0/0,::/0","endpointPort":51820,"dns":"1.1.1.1",
       "clientAddress":"10.13.37.3/32","clientIpv6":"fd13:37::3/128",
       "dnsIpv6":"fd13:37::1"}}
```

The `wg` object is **exactly** the one in
[`qr-payload.schema.json`](qr-payload.schema.json), so both paths hand the
client the same structure and neither platform needs a second parser. On Deny,
or on the 60-second timeout:

```json
{"v":1,"error":"ERR_PAIRING_DENIED"}
```

Then the phone closes the connection, in both cases.

Rules:

- The phone MUST NOT send keys before the person has allowed it. A request that
  is denied or times out learns nothing beyond the fact that something is
  listening, which the beacon already said. It leaves nothing behind either: no
  key is minted and no peer is added for it.
- **One peer per computer.** A PC that sent `addr` gets a WireGuard peer of its
  own: its own key and its own address. Several can be connected at once. Pairing
  again replaces that computer's peer, so the key it had before stops working. If
  the endpoint will not take the peer, or there is no address left, the phone
  refuses rather than sending a configuration that can never handshake.
- **The QR is one peer.** Two computers that scan the same QR share a key, and the
  second takes the tunnel over from the first. So does a PC that did not send
  `addr`, because it is given the QR's peer.
- The phone MUST answer a `v` it does not know with
  `{"v":1,"error":"ERR_PAIRING_VERSION"}` rather than silence, so a newer PC
  learns it is talking to an older phone instead of waiting out a timeout.
- A connection that sends nothing within **10 s** is closed. This port is
  reachable by anything on the network, so an idle socket is not held open for
  it.
- The PC MUST treat everything it receives as untrusted until the tunnel
  handshakes. A configuration that cannot be parsed, or whose `wg` block is
  incomplete, is `ERR_QR_INVALID` — the same code the QR path uses, because it
  is the same failure: the phone described a tunnel this client cannot build.
- Keys are per pairing. Stopping sharing discards them, so a configuration
  fetched in a previous session is dead — which surfaces as
  `ERR_WG_NO_HANDSHAKE`, not as a successful connection.

### Addresses inside the tunnel

| | |
|---|---|
| `10.13.37.1`, `fd13:37::1` | the phone |
| `10.13.37.2`, `fd13:37::2` | the QR's peer, and any PC that did not send `addr` |
| `10.13.37.3`–`.253`, `fd13:37::3`–`::fd` | one per computer that paired by code |

A computer that asks again within a minute gets another address and key, and the one it
was given before goes on working for a while. The first request may be one it gave up on.

The phone drops a packet whose source is not the address of the peer that sent
it. So a PC using a different address from the one its key was issued for has a
tunnel that handshakes and then carries nothing. PCs up to 2.12 do not read
`clientAddress` and always use `10.13.37.2`; that is the whole reason `addr`
exists, and why a phone MUST NOT give such a PC any other peer.

`allowedIps` is what the client routes into the tunnel, comma-separated:

- It MUST contain at least one IPv4 prefix.
- IPv6 is in the tunnel when `allowedIps` has an IPv6 prefix **and** `clientIpv6`
  is present. With only one of the two, the client builds an IPv4 tunnel. A phone
  sends both or neither.
- A client whose tunnel has no IPv6 treats IPv6 as traffic that would leak, not as
  traffic it may send some other way.
- `clientAddress` absent means `10.13.37.2/32`.

Every address, prefix and resolver MUST be written in full (`192.168.0.0/16`,
never `192.168/16`), and a client MUST check each one before using it. They come
from another device and they end up as arguments of an elevated process.

Vectors: `test-vectors.json` → `pairingExchange.tunnelAddress` and `wgAddressing`.

**What this is worth, and what it is not.** Anything on the LAN can open this
port, exactly as anything on the LAN could open Fast Mode's SOCKS port. The code
is a selector, not a secret, and the exchange is not encrypted. What stands
between a stranger and your connection is the person holding the phone —
unchanged from the design this replaces, and the reason the prompt shows the
address and the code that was used.

## Over a USB cable

`adb forward` gives a PC a port of its own that ends at a loopback port on the
phone. Nothing crosses the LAN, so a VPN or lockdown on the phone does not stop it
([ADR-0014](../docs/adr/0014-usb-cable-and-choosing-a-path.md)).

| On the phone, `127.0.0.1` only | |
|---|---|
| TCP `47655` | the pairing exchange, unchanged |
| TCP `51821` | the tunnel: each WireGuard datagram as a 2-byte big-endian length and then its bytes, both ways |

- The phone serves loopback only while sharing is on, a cable is plugged in, USB
  debugging is on, and the person has not turned the cable off in Settings, or
  started this session with the "USB cable" button, which asks for it outright. At
  any other time it closes a loopback connection without a word.
- The PC picks its own local ports and removes them when it is done.
- The PC ignores `host`, `port` and `endpointPort` in the answer. They describe the
  LAN; the tunnel goes to the PC's end of the `51821` forward.
- The PC MUST NOT follow beacons to a new address while it is on the cable. They are
  the same session on a path it left on purpose.
- Two phones can be involved, one on the network and one on the cable. The PC tries
  the cable by itself only if both give the same model name. The long typed code gives
  no name, but it holds the phone's `host` and `port`, and the answer over the cable has
  them too: the PC MUST drop an answer whose pair is not the code's
  (`ERR_USB_OTHER_PHONE`). A tunnel whose keys the PC already has needs neither check,
  because only the phone that gave them can complete the handshake.

The PC tries the network first. It turns to the cable by itself when the beacon says
`blocked`, when the phone announces itself but the pairing port does not answer, when
nothing answers at the long code's address, or when the tunnel gets no handshake.

## Relay's own helper, started over the cable

A cable can also be what lets the network work. When a VPN captures Relay, the PC has
the phone start a helper that the VPN does not capture, and pairs over the network
again ([ADR-0017](../docs/adr/0017-own-helper-over-the-cable.md)). Once per restart of
the phone is enough.

The PC runs these on the phone through the adb server, in this order, and stops at the
first that does not go as written. The exact commands and answers are in
[`test-vectors.json`](test-vectors.json) under `ownHelper`.

1. `pm path io.relay.app`, and then the end of that APK is read. The PC MUST NOT go on
   unless the APK has a v2 signature block, and every signature block in it (v2, v3,
   v3.1) names Relay's release certificate as each signer's own.
2. `dumpsys package io.relay.app` has to list the provider `io.relay.app.helper` as
   Relay's. An older Relay has none, and another app could then answer in its place.
3. `ask`, with the PC's name and, when the PC knows it, the address the phone announced.
   Relay answers when the person has: up to a minute.
4. `start`, only after the answer `start`. When that answer also has `keep=yes`, the PC first
   has the phone's debugging listen on 5555 (`tcpip:5555`), unless `getprop` says that it
   does. That restarts it and ends what it had started, so it comes before `start`, and the PC
   waits for the phone to be back and makes its forwards again.
5. `await`, which answers when the helper stands on the network, or after 15 s.

| Answer | Means | The PC |
|---|---|---|
| `running <host> <port>` | The helper carries the network now. `port` is the tunnel's | pairs at `host`, port 47655 |
| `start` | The person allows it, and it is not running | does step 4 |
| `denied` | The person said no, now or before | uses the cable |
| `no` | Not sharing, no VPN in the way, Android older than 10, another phone, no network, or nobody answered | uses the cable |

Anything else, an older Relay included, means `no`.

- The commands reach a provider that only the shell and the system may call. Relay MUST
  check that the caller's UID is the shell's.
- Relay MUST NOT answer `start` before the person has allowed it on the phone.
- Relay MUST NOT say `keep=yes` unless the person has turned on "Keep the helper until the
  phone restarts" and Relay holds the key that closes the port again
  ([ADR-0020](../docs/adr/0020-keeping-the-helper.md)). The PC MUST NOT open it without that.
- The PC still goes through the pairing exchange, and the phone still asks about it.
- On the phone, `127.0.0.1:47656` belongs to the script that starts the helper. A
  connection to it means "look now" and carries nothing.
- `host` is untrusted like every other address. The PC tries it for a few seconds, and
  uses the cable when nothing answers.

## A browser on the pairing port

A first line of the form `GET <path> HTTP/1.1` (or `HEAD`, or `HTTP/1.0`) is a browser that came
for Relay for Windows ([ADR-0024](../docs/adr/0024-windows-installer-from-the-phone.md)). While the
person offers it, the phone answers `/` with a page and `/Relay-Setup-x64.exe` with the installer,
and anything else with 404. While they do not, it closes the connection and says nothing. No key,
code or configuration is ever in such an answer.

## Approval

A pairing request is held, and the phone asks the person: *"Allow this computer
to share your connection?"* with the requesting address, the name it gave if it
gave one, and the code that was used.

- Allowed → the phone mints this pairing's keys and sends the configuration.
- Denied → `ERR_PAIRING_DENIED`, and further requests from that address are
  refused without asking again for this session.
- No answer within **60 s** → treated as denied, so a phone in a pocket fails
  closed.

What the phone decides about an **address** is per sharing session and never
persisted: stopping and starting sharing asks again. This is deliberate — a
remembered decision on a network you have since left is a decision made on the
wrong network, and an address is something anyone can hold for a moment.

A **loopback** address (`127.0.0.0/8`, `::1`) is not remembered at all, not even
for the session. A PC on a [USB cable](#over-a-usb-cable) arrives from it, and so
does every app on the phone, so each request from there asks again. So that an app
cannot keep a person tapping, after **3** loopback prompts in a row that nobody
allowed, the phone refuses further ones without asking until sharing restarts. An
Allow starts the count again, and a trusted computer is never counted.

The one thing that *is* persisted is a [trusted computer](#trusted-computers)'s
key, which a person put there on purpose and which, unlike an address or a name,
cannot be presented by someone who merely copied it: it takes the private key.

**This gates the code path, not the tunnel.** A client that already holds a
configuration — from a QR, or from an earlier allowed exchange in this session —
authenticates with a 32-byte private key that existed nowhere but in that one
delivery, so a peer completing a WireGuard handshake *is* the device that was
given it. There is nothing left for a prompt to establish there, and one would
only teach people to tap Allow without reading it. The prompt belongs where a
key is about to be **handed out**, which is exactly and only this exchange.

## Trusted computers

Tapping Allow on every pairing is the right default and a poor way to use a
laptop you own. A person can instead choose **Always allow** for a computer, and
the phone then stops asking *that computer* — while still asking everything else.
The design is [ADR-0012](../docs/adr/0012-trusted-computers.md); this section is
the contract.

**Identity.** A PC is identified by a P-256 key pair it makes once, on first use,
and keeps. The private key never leaves it and is never sent. The public key is
the `key` in the request. A name and an address are not identity: either can be
typed by anyone on the network, which is why neither can be what is remembered.
Reinstalling makes a new identity, and the phone asks about it afresh.

**What the phone does with a request that carries a `key`:**

1. It always sends a `challenge` — whether or not it has seen the key. A phone
   that answered only for keys it trusted would let anything on the network ask
   which computers are on its list.
2. It verifies the `proof` against that `key` and that `challenge`. A missing,
   late, malformed or wrong proof is **not an error** and gets no special reply:
   the key is simply treated as unproven, and the request carries on as an
   ordinary one.
3. **Proven and on the list** → no prompt. The phone serves the configuration,
   records the use, and treats the address as allowed for this sharing session.
4. **Proven and not on the list** → the ordinary prompt, with an extra choice,
   *Always allow*. Choosing it adds the key. An unproven key is never offered
   this choice, so a key cannot be enrolled by someone who does not hold it.
5. **Unproven** → the ordinary prompt, with Allow and Deny only.

**What a trusted key buys, and nothing more.** It skips the prompt for the
pairing exchange. Everything else is unchanged: one peer per computer, keys per
pairing and discarded when sharing stops, the QR path, and an address
decided as allowed or denied for the session only.

**Where trust comes from.** Only a person, by tapping Always allow, on a prompt
for a proven key. Not a notification button, not a setting, not a request. The
notification's Allow stays a one-time Allow.

**The list.** The phone keeps, per computer: the key, the name it last gave
(display data, never trusted), when it was added and when it last paired. It
shows a short fingerprint — the first 8 hex digits of SHA-256 of the 65 key
bytes, in groups of four, upper case, for example `E0EB-C2E6` — so two
computers with the same name can be told apart. The person can remove one
computer, or all of them; removal takes effect at the next request. A removal
while that computer is connected does not cut its tunnel (the configuration is
already in its hands); stopping sharing does. The list holds at most **16**
computers; adding a seventeenth replaces the one that paired longest ago, which
costs that computer one prompt and nothing else.

**What this does not do.** It proves the PC to the phone, not the phone to the
PC: a PC will still accept a configuration from whatever answered at the address
the beacon named. And a trusted key is as safe as the file that holds its private
half; a lost laptop is removed from the phone's list.

Shared vectors: `test-vectors.json` → `trustedComputers`.

## Compatibility

The eight-character typed code ([`typed-code.md`](typed-code.md)) still works,
but it is no longer what either app leads with. The phone shows it only when it
could not announce itself at all — which means the phone MUST actually check:
it draws a short code, and shows it only if it has at least one interface with a
broadcast address or has bound the probe port. Showing two digits that no PC can
resolve is worse than showing eight that any PC can decode offline, and for
several releases the phone showed them unconditionally, so the "could not
announce" path documented here did not exist in either app. The PC's code box
asks for two digits and
keeps the long code behind a link that names the thing the user would be looking
at: *"my phone shows a longer code"*.

That asymmetry is the whole point. A box captioned "the 8-character code" in
front of a phone showing `42` is not a fallback, it is a contradiction — the
user reads it as *these two apps do not go together* and stops. Whatever the
code box asks for has to be the thing the phone is currently showing.
