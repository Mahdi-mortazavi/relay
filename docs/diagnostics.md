# Reading a diagnostic report

Relay's log never leaves the phone unless its owner sends it. When one arrives,
this is how to read it — and, for anyone adding a log line, what the format is
promising.

## The line

```
    0.00  INFO  service Starting sharing
    0.01  INFO  link    Reply path checked before any PC asked  probe=192.168.1.1 advertised=192.168.1.5 verdict=leaves-by-the-link
    8.01  ERROR link    No usable Wi-Fi, hotspot or USB link  waited_ms=8000 looks=8 vpn=true links="rndis0(no-ipv4) wlan0(192.168.1.5 wifi score-3) tun0(10.8.0.2 vpn)"
```

| Column | Meaning |
|---|---|
| time | Seconds **since the app's process started** — not since sharing started, whatever an older build's header claimed |
| level | `INFO` · `WARN` · `ERROR` |
| area | `service` · `link` · `pairing` · `tunnel` · `update` |
| message | A sentence, with no values in it |
| fields | `key=value`, quoted when the value contains a space |

The report's header carries `Lockdown: on / off / unknown` — Android's *"Block
connections without VPN"*. `unknown` means the platform would not answer, **not**
that it is off; see [`vpn-compat.md`](vpn-compat.md).

The last line of the report counts the errors and warnings, because a report is
usually read by somebody scrolling a chat on a phone.

`Internet:` is the network Relay's own traffic takes, and whether Android's own check
got through it. `not reached` is a hint, not a verdict: the check asks a Google
address, which some networks block while everything else works.

## The Windows report's header

| Line | Meaning |
|---|---|
| `Account` | `standard user` means the elevation prompt asks for an administrator's password, not just Yes |
| `Guards` | Leak protection, kill switch and **Block local network**, as they are set now |
| `Tunnel` | Bytes in and out over this session |
| `Phone` | Whether the phone's end of the tunnel answered a ping just now. The phone answers it itself, without its internet |
| `Internet` | What Windows itself decided about the connection |

The last three are only there while a tunnel is up. `Connected` means the phone
answered a handshake and nothing more, so they are what tells these apart:

| `Phone` | `Internet` | Look at |
|---|---|---|
| does not answer | — | The tunnel: another VPN or filter on the PC, or the phone's app stuck |
| answers | not `InternetAccess` | The phone's own internet. Its report has `Internet:` and, if the PC's connections fail there, `This phone could not open some of the PC's connections` |
| answers | `InternetAccess` | One program or one site, not Relay |

In the log, `Tunnel did not start: … after 30.1 s (Windows error 1223)` is Windows
saying the prompt was cancelled. Relay cannot see whether a person pressed No, missed
the prompt, or had no password for it; the time and `Account` are the clues.
`Asking the phone at …` and the line after it say how pairing went and where it stopped.
`Log cleared` means someone emptied the log, so what is missing was there.

`Connection check: …` follows someone who pressed **Check now**: what was found, and each part with
`Good`, `Warn`, `Bad` or `NotAsked`. The address and the country it showed are never in the log.
`The tunnel service did not start, so Windows asks for permission` is "Ask for permission only once"
falling back to the ordinary way; the reason follows.

## Why values live in fields

A value in a sentence has to be reworded every time it appears, so it cannot be
searched for. `advertised=192.168.1.5` is the same string in every line that
mentions it; "the address we advertised was 192.168.1.5" is not.

## The `links` field

The single most useful thing in a report about a connection that will not start.
It names **every** interface, including the ones Relay deliberately refuses, with
why:

| Verdict | Meaning | What to tell the user |
|---|---|---|
| `no-ipv4` | Up, no address yet | **Wait and retry** — USB tethering looks exactly like this for a few seconds after it is switched on |
| `down` | Present, not up | Plug the cable in / turn the hotspot on |
| `cellular` | The carrier's own link | No PC can route to it; join a Wi-Fi or turn the hotspot on |
| `vpn` | A tun interface | Ignored by design; a PC cannot reach the phone through it |
| `wifi` `hotspot` `usb` | Advertisable, with its `score-N` | The highest score is the one in the QR |

This exists because a report once said `No usable Wi-Fi or hotspot interface
found` seven times, and answering it took a message to the user in another
country. Their cable was plugged in with tethering just switched on — the
`no-ipv4` case — which one line would have said.

## Two lines that look like each other

`Reply path checked …` appears twice: once at start-up against a stand-in
address, once for the real PC once it asks. Both are **informational only**.

The probe asks the kernel which interface a datagram *would* leave by. It cannot
ask whether the packet arrives, and it has been observed saying
`verdict=would-leave-by-vpn` on a session that paired a PC and carried traffic
sixty seconds later. Triage with it; never conclude from it. What *does* mean the
replies are lost is the `PC_GOT_NO_REPLY` warning — see
[`vpn-compat.md`](vpn-compat.md).

## Which way the PC's traffic left the phone

Since 2.10.0 every Android log says it outright (ADR-0011):

```
Route chosen    via=127.0.0.1:1819  why=VPN_PROXY
Route switched  via=phone           why=NO_PROXY
```

`via=phone` is an ordinary socket on the phone's default route. `why` is the
reason: `RELAY_IN_VPN` (that route is the VPN), `VPN_PROXY` (Relay is outside
the VPN and went in through its proxy), `NO_PROXY` (outside, and nothing
answered — **the PC is on the phone's bare connection**), `MANUAL` (typed in
Settings → Expert) or `AUTOMATIC_OFF`. A report from someone whose PC "connects but does
not get the VPN" with `why=NO_PROXY` has its answer in that line: the VPN app
exposes no proxy Relay can find, so the port has to come from its settings.

On Windows, `Kill switch on — …` at connect and `The phone stopped answering —
kill switch holding traffic` mean the laptop's internet was deliberately held,
not broken.

## Whether a helper stood in

With **Use Shizuku when a VPN blocks the PC** on (ADR-0013), or once a PC has started
Relay's own helper (ADR-0017), one of these follows the endpoint coming up, or comes
later when the helper does:

| Line | Meaning |
|---|---|
| `LAN helper carries the PC's packets` | The PC talks to the helper. `started_by` is `relay` for Relay's own, or `shizuku`. `Reply path checked` is about Relay's own sockets and says nothing about this session |
| `LAN helper not running; Relay answers the PC itself` | `shizuku` says why: `NOT_RUNNING`, `ROOT`, `NEEDS_PERMISSION`. `READY` means Shizuku was there but the helper did not start, or could not take the ports |
| `LAN helper is gone; Relay answers the PC itself` | `why` says whether it ended, was turned off, or had no VPN left to get past. If it ended under a strict VPN, the PC is cut off until it is back |

No line at all means that neither was asked for, or that Relay's own is allowed and
nothing on the phone was there to start it: plug the phone into the PC once more, or start
it on the phone.

`Starting the helper on this phone` follows someone who does that (ADR-0018). `step` is
what they were being asked: `DEVELOPER`, `WIFI`, `SWITCHES`, `PAIR`, `CODE`, `WRONG_CODE`,
or `FAILED`. `ended` is `READY`, or `without it` when they stopped or ten minutes passed.
A long `SWITCHES` with both switches on means that Android announced no port.

In the Windows log, `The phone's helper was not started: …` gives the phone's answer
([pairing-beacon.md](../shared/pairing-beacon.md), "Relay's own helper"), and `The phone's
helper stands at …` the address the PC then uses.

## Checking whether anything crosses the tunnel

**Not with `ping`.** Relay forwards TCP and UDP. An option in Settings → Expert
(*Let the PC ping*), off by default, also carries IPv4 ping while the route is direct; a SOCKS5 upstream
(`upstream.go`) cannot carry it at all. So, unless that is on, a ping to a public address is not a
test of anything, and until 2.8.9 it was worse than that: the gVisor stack has
to be promiscuous for the forwarders to see packets addressed to the internet,
and that made it answer echo requests for **every address in the world** from
inside the phone. `ping 1.1.1.1` could not fail.

That cost a real user an evening. Their report read:

```
ping 1.1.1.1      ->  Reply ... time=49ms TTL=64
tracert 1.1.1.1   ->  1   315 ms  291 ms  55 ms  one.one.one.one [1.1.1.1]
nslookup google.com -> DNS request timed out
```

**`TTL=64` and a one-hop traceroute are the tell.** A real 1.1.1.1 is dozens of
hops away and answers with a TTL in the forties; a responder that is one hop
away and ignores TTL is a local stack. Since 2.8.9 those requests are dropped, so
a ping that fails means "Relay does not carry ping", not "the internet is down".

Ask the two questions separately instead, from the PC while connected:

| Question | Command | A working tunnel |
|---|---|---|
| Is the tunnel itself alive? | `ping 10.13.37.1` | replies — this is Relay's own end, and the only address it answers for |
| Does **TCP** cross? | `curl.exe -sS --max-time 15 -o NUL -w "%{http_code}\n" https://1.1.1.1/` | `200` |
| Does **UDP** cross? | `nslookup google.com 8.8.8.8` | an address |
| Whose internet is it? | `curl.exe -sS --max-time 20 https://www.cloudflare.com/cdn-cgi/trace` | `ip=` the phone's exit, and `warp=on` if the phone's VPN is being shared |

Read them in that order and stop at the first failure — TCP working while UDP
does not is a different fault from neither working, and the phone's VPN is the
usual reason for the first. Read `ip=` and the laptop's own `ip=` from the
**same** service or the comparison means nothing; two "what is my IP" endpoints
do not have to agree, and one that disagreed cost a published claim a correction.

## Adding a line

- Pick the **level** by what a reader should do: `ERROR` is "this is why it did
  not work", `WARN` is "working, but not the way it should be", `INFO` is the
  rest.
- Put every value in a **field**, not in the sentence.
- Where a failure has context worth capturing, capture it **at the moment of the
  failure** — `LinkSnapshot.take()` costs one enumeration and is the difference
  between a report that can be answered and one that needs a conversation.
- Do not log anything that is not already on the device. Nothing here is
  uploaded, and the report says so; keep that true.
