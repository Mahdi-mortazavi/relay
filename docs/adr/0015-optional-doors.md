# ADR-0015: DNS over HTTPS, port forwards and Wi-Fi Direct are doors a person opens

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

An outside contribution (#190) added three things that touch the rule "nothing
leaves the device": DNS over HTTPS, which makes the phone contact a DNS provider by
itself; port forwards, which let machines on the network reach the PC; and Wi-Fi
Direct, which makes a network of the phone's own. The rule asks for a reason in
writing, and none was given at the time.

## Decision

They stay, each closed until a person opens it.

- **DNS over HTTPS** is off by default. The PC's questions already go to a public
  resolver (`1.1.1.1` unless changed) in the clear, so this changes who can read them
  on the way, not whether they leave. It goes out by the same route as the rest of the
  PC's traffic. When it fails, DNS fails: a person who chose encryption is not given
  plain DNS instead. The provider's own name is looked up over plain DNS each time it connects.
- **Port forwards** do not exist until one is added. Each listens only on the address
  Relay is sharing on, never on mobile data or the VPN, on a port of 1024 or higher,
  and holds at most 256 connections.
- **Wi-Fi Direct** needs a permission that is asked for when its button is pressed.
  Once it has been given, sharing with no network at all starts a group by itself.
  The group has its own passphrase, and pairing is approved as on any network.

## Consequences

- Relay sends no DNS question of its own unless DNS over HTTPS is on.
- None of the three has been used on real hardware (`docs/testing.md`).
