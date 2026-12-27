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
- A goodbye that is lost, or a phone whose battery runs out, is still found after three minutes.
- Connections open in a browser are cut when the phone changes network. Most of them were dead:
  Android closes the phone's side of them when a VPN comes up.
