# ADR-0021: When the cable that started the helper comes out

Status: proposed, 2026-12-29. Nothing here is built, and no release may claim it.

## Context

A PC on the cable starts Relay's helper (ADR-0017). On a tester's Galaxy A73, pulling the cable
out restarts Android's adb daemon, and the helper ends with it. ADR-0020 brings it back, but only
on a phone that was paired with itself through wireless debugging, which needs Wi-Fi and a code.
Someone who has only ever used the cable has no such way back.

## Proposal

The PC already has a key that the phone allows. With "Keep the helper until the phone restarts" on:

1. The phone's answer `start` also says that keeping is wanted. An older PC ignores it.
2. The PC has the daemon listen on 5555 **before** it starts the helper, since that restarts the daemon.
3. When the helper is gone and the cable is out, the PC connects to the phone's address on 5555
   through its own adb server, checks the app as ADR-0017 says, and starts the helper again.

## What has to be known first

- **The way to turn it off.** The switch closes the port with the phone's own key. A phone that
  was never paired has none, and the PC may be gone. Until the phone can close the port by itself,
  this MUST NOT be built: ADR-0020 promises that turning the switch off closes it. To try: whether
  the helper, as the shell, may have the daemon stop listening on each Android version.
- **Whether the PC reaches 5555 under a strict VPN.** The daemon is not captured by UID, as the
  helper is not, so it should. An emulator has no cable and no real Wi-Fi, so only a phone can say.
- **Whether this is the tester's case at all.** If "Keep" was on and the phone was paired,
  ADR-0020 should have brought the helper back, and the fault is there instead.
- **The PC's address.** After the cable is out, both have to be on one network.

## Alternatives

- **Offer pairing right after the first start over the cable.** Opens nothing new and uses what is
  tested already. It needs Wi-Fi and the code once. Preferred if the first question has no good answer.
