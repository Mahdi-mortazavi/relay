# ADR-0022: Administrator permission once, for who asks for it

Status: accepted, 2026-12-29

## Context

Every connection asks Windows for administrator permission, because making a network adapter needs
it (ADR-0005, ADR-0008). Of ten open "Connection problem" reports, two are that question refused or
missed. An account without administrator rights needs someone else's password each time.

## Decision

A switch in Settings, Connection, **off by default**: "Ask for permission only once".

The next connection asks as always, and with that one yes the tunnel program also leaves a copy of
itself and `wintun.dll` in `Program Files\Relay Tunnel`, and a Windows service that runs the copy.
From then on the app starts that service, and nobody is asked. An update that changes the tunnel
program asks once more, because the copy has to be replaced. Turning the switch off removes both.

A service and not a scheduled task: it also works for an account without administrator rights, who
may start it is a list that Windows itself enforces, and it needs nothing that is not in Go already.

## What keeps it from being a way to become administrator

- **The copy is what runs.** Relay is installed where the person can write, so anything they run can
  change it. The copy is in `Program Files`, writable by administrators only, whatever it inherits.
- **Only that account may start it,** and stop it. It may not change it. The account is named by its
  SID, and only a person's: never a group.
- **What it is asked comes over the app's pipe,** as its configuration always has, and never from its
  own command line. The service checks that the process at the other end of the pipe belongs to that
  account, and lets nobody act in its name.
- **It takes only what a tunnel to a phone needs.** The peer has to be on a private, link-local or
  loopback address, both at the start and when the phone moves. The adapter's name is fixed.
- It runs only while there is a connection, and is started by hand, never with Windows.

## What it does open

A program running as that person can now make a Relay tunnel without anybody being asked: send this
PC's traffic to a machine on the local network, or cut its internet off. Before, Windows asked first.
That is why it is off until someone chooses it, and the switch says so.

If the person refuses the question when Relay is uninstalled, the service stays, and does nothing
until something of that account starts it.

## Alternatives

- **On by default, or installing for everyone as administrator.** Refused: it takes the question away
  from people who never asked for that, and ADR-0005 is a promise.
- **A scheduled task with highest privileges.** For an account without administrator rights it runs
  without them, so it would fail exactly those who need it most.
