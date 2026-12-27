# ADR-0013: A helper under the shell's UID stands on the LAN when a VPN will not let Relay

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

Under a VPN that takes the default route, or with "Block connections without
VPN" on, Android drops a PC's packets before Relay sees them
([vpn-compat.md](../vpn-compat.md), "What Android does with a PC's packet").
Nothing inside the app can change that: the filter is keyed on Relay's UID. The
same measurement showed that the shell's UID (2000) does receive them, and that
its answer reaches the PC when the socket names its interface.

[Shizuku](https://github.com/RikkaApps/Shizuku) lets a person start a server as
the shell's UID, with adb or wireless debugging and no root, and lets an app they
allow run a class of its own there.

## Decision

**Relay can run one small class, `LanHelper`, through Shizuku, and that class
only carries packets between the PC and Relay's loopback ports.**

- **Opt-in.** Off by default. Turning it on is what asks Shizuku for permission.
- **It decides nothing.** It holds no keys. WireGuard still ends in Relay's
  process, and the pairing prompt is still Relay's. What Relay sends out for the
  PC still comes from Relay's UID, so it still goes through the VPN.
- **It has four calls:** where Relay is, which addresses to stand on, what beacon
  to send there, and which PC is behind a port (for the peer list). Nothing
  changes a setting, the VPN or lockdown.
- **It ends with the session**, and with Relay or Shizuku if either dies.

### Who can use it

- Shizuku hands the helper's binder to Relay alone, and the helper checks the
  caller's UID again.
- To Relay, a pairing request from the helper comes from the phone itself, and any
  app can connect to loopback. So the helper uses a separate loopback port and
  starts with a random 32-byte token that Relay made for this session. Only then
  does Relay believe which PC is asking. Without it, another app could ask in the
  name of a computer already allowed.
- On the LAN it is as open as Relay's own ports are, and no more. It listens only
  on private addresses of links a PC can reach, opens a tunnel flow only for a
  WireGuard handshake, and limits how much one computer can hold.
- It is not started when Shizuku runs as root, because it needs no more than the
  shell's UID, nor when Android 17's local network permission was refused to Relay.

### Ports

The helper cannot take a port Relay already holds on every address.

| Port | Helper, on the LAN | Relay |
|---|---|---|
| Pairing, TCP 47655 | same port | moves to loopback |
| Tunnel, UDP | 51822, or the next free one | 51820, unchanged |
| Discovery, UDP 47654 | same port | not opened |

Pairing keeps its number because the PC dials it when it has only a code read off
the screen. The tunnel's port travels in the configuration, so it can differ.

## Shevery

[Shevery](https://github.com/HmnDev-Tech/shevery) is a fork of Shizuku whose server
still introduces itself to apps written for Shizuku and runs their user services
with the same code. Relay uses the Shizuku API only and does not ask which of the
two is there. Shevery's own permission is signature-level, so Relay does not ask
for it.

## Consequences

- A person has to install and start Shizuku, and start it again after a reboot.
- Every packet between PC and phone crosses one more process. The cost was not
  measured.
- Inbound port forwards still listen as Relay, so the VPN still blocks those.
- Two dependencies: `dev.rikka.shizuku:api` and `:provider` (MIT).

## Alternatives

- **Passing the shell's sockets to Relay over binder**, so nothing is copied. Not
  tried: SELinux decides whether an app may use a socket the shell opened, and
  that policy differs between phones.
- **Changing the VPN or lockdown through Shizuku.** Refused. A person who set
  those did it on purpose.
