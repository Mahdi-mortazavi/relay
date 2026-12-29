# ADR-0020: Keeping the helper until the phone restarts

Status: accepted, 2026-12-28

## Context

Relay's helper ends whenever Android restarts its adb daemon (ADR-0017), and the shell has no
way out of that. On a tester's Galaxy A73 pulling out the cable did it every time. After that it
took Wi-Fi and the wireless debugging switch to start it again (ADR-0018), although nothing about
the phone had changed. His Shizuku, a maintained fork, comes back by itself until the phone
restarts. It does so with `adb tcpip`.

## Decision

A switch in VPN help, **off by default**: "Keep the helper until the phone restarts".

- Starting the helper through wireless debugging then also has the daemon listen on port 5555.
  The daemon remembers that in a property, which outlives its own restarts, the loss of Wi-Fi and
  the cable, and not a restart of the phone.
- When the helper is gone while sharing needs it, Relay connects to `127.0.0.1:5555` with the key
  it is paired by, and starts it. A PC that is connected is led back to it by the beacon.
- A restart of the phone closes the port and leaves the switch on. So a PC that starts the helper
  over the cable (ADR-0017) has the daemon listen again first, when the phone says that the switch
  is on and it holds the key that closes the port. *(Added 2026-12-29.)*
- Turning the switch off, turning the helper off, or forgetting the pairing closes the port.

## What it opens

The daemon listens on every network the phone is on, and nothing an app or the shell may set makes
it listen on loopback alone. It lets in only keys the person has allowed. Any other device on those
networks can make Android ask about it, and can try whatever faults the daemon has. That is why it
is off until someone chooses it, and why the switch says so in the place where it is chosen.

Relay never offers its key to a daemon that does not know it, so it never causes that question.
A port that asks for no key is not used.

## Alternatives

- **On by default.** Refused: a debugging port on somebody's Wi-Fi is theirs to decide.
- **`WRITE_SECURE_SETTINGS`**, to turn wireless debugging on again. Refused in ADR-0018, and it
  still needs Wi-Fi.
- **The cable's own adb telling the phone to keep listening.** Relay on the phone has no key that
  Android knows until it is paired, so it would not help those who only use the cable.
