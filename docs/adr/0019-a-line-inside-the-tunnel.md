# ADR-0019: The phone and the PC talk inside the tunnel

Status: accepted, 2026-12-28

## Context

A tester turned a VPN on while his PC was connected. YouTube opened, and another site gave
`ERR_SSL_VERSION_OR_CIPHER_MISMATCH` until he stopped and started. That is what a browser
says when it reaches the wrong server: the PC still had the address the name had before the
VPN, and a provider that blocks a site answers with one of its own. Android tells the phone
that its network changed. Nothing told the PC.

He also pressed Stop on one side and the other went on showing a connection. WireGuard has no
goodbye, so each end waited three minutes for a handshake that would not come.

## Decision

UDP port 47657 on the phone's tunnel address, `10.13.37.1`, answered by Relay's endpoint.

| From | Message | Meaning |
|---|---|---|
| PC | `relay1 hi` | I am here. At first every 3 s, five times at most; once answered, every 20 s |
| PC | `relay1 bye` | I am disconnecting |
| phone | `relay1 net N` | The answer to `hi`, and sent when it happens: my network has changed N times |
| phone | `relay1 bye` | I have stopped sharing |

- **Inside the tunnel, not in the beacon.** Anyone on the network can send a beacon. If one
  could end a session, or make a PC forget names, anyone there could do it. WireGuard has
  already proved who sent these.
- **The PC opens the line**, because the Windows firewall lets answers in and nothing else.
- When N changes the PC empties Windows' name cache, and an address comes and goes on Relay's
  adapter. Chrome and Edge drop their own names and sockets when that happens.
- After the phone's `bye` the tunnel is taken down at once. With the kill switch on, traffic is
  held at once, as when a phone goes quiet.

## Consequences

- An older Relay on either end does not answer, and then all is as it was.
- A goodbye that is lost, or a phone whose battery runs out, was still found only after three
  minutes. See below.
- Connections open in a browser are cut when the phone changes network. Most of them were dead:
  Android closes the phone's side of them when a VPN comes up.

## Added 2026-12-29: one that is gone without a word

The same tester changed to a VPN that lets no PC in. The phone was cut off, could not say goodbye,
and the PC went on showing a connection. Three minutes was the age of a handshake at which
WireGuard itself gives a session up, and nothing looked at anything sooner.

Whatever WireGuard lets in from the other end now counts as a sign of life, and its absence too:

| Who | Silent for | Then |
|---|---|---|
| PC | 3 s after it sent something, or 23 s without anything | it says `hi`, and again every 2 s |
| PC | 12 s | "Reconnecting". The tunnel stays, so nothing goes around it, and the same session goes on when the phone is back |
| PC | 90 s | the phone is gone. With the kill switch on it goes on waiting |
| phone | 45 s without anything from a PC that speaks | it no longer counts as connected, until it is back |

- **Only for an end that has answered on the line.** With an older Relay it is three minutes as before,
  and so it is with a phone that is cut off in the first seconds, before its first answer.
- **A minute and a half, not twelve seconds**, before a session ends: a phone that is not sure its new VPN is
  in the way waits 35 s before it calls its helper, and ending sooner would cost the person a new pairing.
  Read from the constants, not measured on a phone.
- **Beats are counted, not the clock**, so a laptop or a phone that slept does not wake up to a
  session it takes for dead.
