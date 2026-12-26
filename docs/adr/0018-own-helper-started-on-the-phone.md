# ADR-0018: Relay's own helper, started on the phone itself

- **Status:** Accepted
- **Date:** 2026-12-27

## Context

[ADR-0017](0017-own-helper-over-the-cable.md) starts Relay's helper with one USB cable
plug per restart of the phone. Someone without a cable, or whose PC has no adb, still has
only Shizuku. Android 11 added wireless debugging: a phone's adb daemon also listens on
the network, over TLS, for a key that was paired with a six-digit code. An app on the
same phone can be that client. Shizuku starts itself this way.

## Decision

**On Android 11 and later Relay can pair with the phone's own wireless debugging and
start the same helper.** Nothing about the helper, the starter or who may use them
changes; only who runs `HelperMain start` does.

### The flow

1. The person taps "Start on this phone" in Advanced. That is the consent of ADR-0017.
2. Relay says that Wi-Fi is needed, and opens Android's developer options.
3. In a notification, because Android's pairing code disappears when its screen is left,
   the person types the code. Relay finds the port by mDNS.
4. Relay connects, runs the one command, and says what happened.

After a restart Android turns wireless debugging off. Relay is still paired, so the
person taps the same button and turns that one switch on; Relay sees it and does the rest
without a code. If the switch is already on, the button is the only tap. Android drops a
paired key that was not used for a week, unless the person has turned that off, and then
the code is asked for once more.

Turning wireless debugging off again, or losing Wi-Fi, does not end the helper as long as
**USB debugging is on**: the adb daemon runs while either is. With USB debugging off the
daemon stops and takes the starter with it. So Relay asks for both switches.

### The key

- An RSA key made on the phone. It is stored encrypted by an AES key that lives in the
  Android Keystore and cannot leave it, in the directory Android never backs up or
  transfers. A copy of the file is useless on another phone.
- It is used for one thing. The library has no call that runs a command of the caller's
  choice: only "pair" and "start the helper from this APK".
- "Forget the pairing" in Advanced deletes the file and the Keystore key. Android keeps
  its own list of paired devices, where the entry is called `Relay@this-phone`; an app
  cannot remove it, and without the key it opens nothing.

### Whom Relay talks to

- Only `127.0.0.1`. mDNS gives a port, and only from an announcement of this phone's own
  address, so a neighbour's phone is not mistaken for this one. Anything on the phone or
  its Wi-Fi can announce a false port with that address. So Relay tries each port that is
  announced, once, and a false one beside the real one costs a moment.
- **A refusal does not delete the pairing.** A false port can refuse too. Relay then asks
  for a new code, and the old key is replaced only when a new pairing has worked.
- **Pairing proves both sides.** It is SPAKE2 over TLS, bound to that TLS session. An app
  that announces a false pairing port learns one wrong guess, and not the code.
- **Connecting proves only Relay.** adb has never let a client check the daemon, so an
  app holding a false port could be sent the start command. It holds an APK path and a
  class name, and nothing secret; the app gains nothing, and Relay does not find a helper.
  Success is therefore reported only when the starter's port answers too. An app that
  holds both ports can make Relay say "ready" when it is not, and no more than that.

### The protocol is in the Go library

Relay already ships a Go library, whose standard library has TLS 1.3 and the export of
keying material that pairing needs. Android has no public call for the latter before
API 36. What is written here is SPAKE2 as BoringSSL does it, on
`filippo.io/edwards25519` (BSD-3), and the few adb messages one command takes. It was
written from the AOSP and BoringSSL sources (Apache-2.0), and is checked against Google's
own `adb` and against the emulators' real daemon.

## Consequences

- It needs a Wi-Fi network at the moment of starting, because Android does not turn on
  wireless debugging without one. The phone's own hotspot does not count. The app says
  so, and that the cable does not need it.
- Developer options, USB debugging and wireless debugging have to be turned on. The
  second and third are real openings, and stay the person's own decision.
- Notifications must be allowed, since the code is typed in one.
- As in ADR-0017, an update of Relay ends the starter, and only the main user is served.

## Alternatives

- **`WRITE_SECURE_SETTINGS`, granted over adb.** Relay could then turn wireless debugging
  on by itself after a restart, as Shizuku does. Refused: it lets an app change every
  secure setting for good, to save one tap, and the key would have a second use.
- **`libadb-android`.** Maintained and GPL-compatible, but published only on JitPack,
  and it reaches the keying material through hidden Android calls or a second copy of
  Conscrypt.
- **The RSA key itself in the Keystore.** TLS 1.3 needs an RSA-PSS signature over a digest
  from the Go side, which the Keystore gives only for whole messages. Encrypting the file
  is what Shizuku does too, and keeps a copy of it useless.
- **Reading the port from a system property, or scanning for it.** Apps may not read it,
  and a scan is slower and finds other apps' ports as well.
