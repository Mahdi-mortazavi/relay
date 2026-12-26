# ADR-0014: A USB cable gets past a VPN, and Relay chooses the path by itself

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

Under a VPN that takes the default route, or with "Block connections without
VPN" on, Android drops a PC's packets on the LAN before Relay sees them
([vpn-compat.md](../vpn-compat.md), "What Android does with a PC's packet"). The
Shizuku helper ([ADR-0013](0013-shizuku-lan-helper.md)) gets past that, but a
person has to install another app and start it after every reboot.

`adb forward` does not use the LAN. The PC talks to its own adb server, which
talks to the phone over USB, and the phone's adb daemon connects to Relay on
loopback, which neither the VPN's filter nor lockdown covers. The phone already
had a TCP bridge for this and the Windows client a flag, but the person had to
type two adb commands first.

## Decision

**The Windows app sets up the cable itself, and both apps choose the path.**

### The cable

- The phone's side is in [`shared/pairing-beacon.md`](../../shared/pairing-beacon.md),
  "Over a USB cable". It is on by default, but serves loopback only while sharing is
  on, a cable is in and USB debugging is on.
- Every request over it is asked, unless the PC is a trusted computer. After three
  in a row that nobody allowed, the phone stops asking until sharing restarts. The
  prompt says that it may be the cable or an app on the phone, because the phone
  cannot tell.
- The app talks to the adb server on `127.0.0.1:5037` itself. It runs `adb.exe` only
  to start a server when there is none. An `adb.exe` of another version kills a
  server that is already running, and with it whatever Android Studio or scrcpy was
  doing.
- The app never downloads adb. When it is missing, the error says how to get it.
- It asks for free local ports, and removes exactly the forwards it made. It leaves
  the adb server running.
- Phones connected to adb over the network are ignored. An emulator is used only when
  no real phone is there.

### Choosing

| Order | Path | Who decides |
|---|---|---|
| 1 | The network. With the Shizuku helper on, the phone answers there through it, and the PC cannot tell the difference | phone |
| 2 | The USB cable | PC |

The PC turns to the cable by itself when the phone's beacon says `blocked`, when
the phone announces itself but does not answer, or when the tunnel gets no
handshake. It does so only if the phone on the cable has the same model name as the
one that was chosen. After a missing handshake it keeps the keys it has, so the
phone does not ask again, but Windows asks for permission a second time.

If nothing works, the error says that the phone was seen and not reached, and what
the cable still needs. The phone shows which path is ready while it waits for a PC.
Being inside a VPN is worded as "may block": Relay cannot read every option that
decides it.

## Consequences

- USB debugging is a developer setting, and turning it on lets a PC the person
  approves control the phone. The texts say it is needed, and never turn it on.
- Android reports some PC ports as a charger, so a wall charger with USB debugging on
  also opens the loopback ports. Only apps on the phone can reach them there, and they
  meet the same prompt.
- An app on the phone can use up the three prompts and shut out a PC on the cable until
  sharing restarts. A trusted computer is not affected.
- If Relay on the PC is killed, its two forwards stay until the cable is pulled or adb
  stops. They lead to the same prompt.
- The tunnel runs inside TCP on this path, which costs speed when packets are lost.
  Nothing was measured.

## Alternatives

- **Bundling or downloading adb.** Not without asking the person, and it would add a
  tool that controls phones to an app that does not need it otherwise.
- **USB tethering.** Works with some VPNs and stays the simpler cable. Under a strict
  VPN the packets arrive on another interface and are dropped the same way.
- **Preferring the cable whenever it is in.** Refused. The network needs no debugging,
  and changing a path that works gains nothing measured.
