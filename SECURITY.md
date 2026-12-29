# Security

Relay moves your network traffic and, while connected, decides what else your PC
may reach. Both are things you are entitled to be careful about, so this document
says plainly what Relay does, what it deliberately does not do, and where the
sharp edges are.

## Reporting a vulnerability

Please report privately, **not** as a public issue:

- Use [GitHub's private vulnerability reporting](https://github.com/Mahdi-mortazavi/relay/security/advisories/new)
  on this repository.

Please include what you did, what happened, and what you expected. A proof of
concept helps enormously. You will get a first response within **7 days**, and
an assessment with a fix plan or a reasoned decline within **30 days**. If a fix
ships, you are credited in the release notes unless you would rather not be.

This is a small volunteer project with no bug bounty. Reports are still very
welcome.

## What Relay guarantees

**Local-only, zero telemetry.** The apps open no network connections other than
relaying your own traffic between your two devices and checking GitHub for a newer
version. No analytics, no accounts, no crash reporting, no cloud service. The
diagnostic log is kept in memory and never leaves the device unless you share it.

**One encrypted tunnel.** Everything between the PC and the phone is WireGuard. A
computer that pairs by code gets its own key only after the person holding the phone
taps Allow, or if it was marked "Always allow", which it proves with a key it holds
([ADR-0012](docs/adr/0012-trusted-computers.md)). Session keys live in memory and are
discarded when sharing stops.

**Nothing left behind on Windows.** The adapter and the filters end with the tunnel
process, even when it is killed. There is one exception: "Keep kill switch across crashes",
off by default, is meant to stay ([ADR-0016](docs/adr/0016-kill-switch-across-crashes.md)).
While it is still in force Relay cannot be uninstalled, because nothing else would remove it.

## Threat model, stated honestly

| Scenario | Exposure |
|---|---|
| Someone else on the same network | Can see that a phone is sharing, its name and the two-digit code, and can ask to pair. They get nothing unless you tap Allow. |
| **Someone who sees the QR** | **The QR holds a key.** Whoever scans it while sharing is on can use your connection without being asked. Do not show it around. |
| The exchange that hands a key over | It is not encrypted. Someone recording that network at the moment you tap Allow could read the key. A QR or the USB cable avoids it. |
| Another app on the phone | Can ask to pair over loopback while a cable is in. You are asked each time, unless you choose Always allow for it. After three requests nobody allowed, the phone stops asking. |
| Port forwards you add | Open to everyone on the network Relay is sharing on. None exist until you add one. |

### Also worth knowing

- **The phone resolves DNS for the PC.** That is the point — it keeps DNS inside
  whatever VPN is active on the phone — but it does mean the phone sees every
  hostname the PC looks up. With DNS over HTTPS on, so does the provider you chose.
- **Relay encrypts only between your two devices.** From the phone on, your traffic
  has whatever protection TLS and the phone's VPN give it.
- **The Windows installers are unsigned.** SmartScreen will warn on first run.
  Code signing is tracked in [`docs/release.md`](docs/release.md); until then,
  verify the checksums published with each release.
- **The installer never asks for administrator rights.** Connecting does, once each
  time, for the one process that makes the adapter and the filters. **Ask for permission
  only once** (off by default) leaves a Windows service that only your account can start,
  running a copy only an administrator can change. While it is on, a program running as you
  can start a Relay tunnel without a prompt, and so send this PC's traffic elsewhere or cut
  its internet off. [ADR-0022](docs/adr/0022-permission-once.md) says what it can and cannot do.
- **The phone can hand the Windows installer to a PC over plain HTTP** on the local network,
  only while you share and have fetched it. The phone checks it against the release; the way
  from the phone to the PC is not protected, so use your own hotspot or a Wi-Fi you trust.

## Supported versions

Only the latest release receives fixes. There are no
long-term-support branches.

## Automated checks

Every pull request runs CodeQL over both languages and a dependency review
([`.github/workflows/security.yml`](.github/workflows/security.yml)), alongside
the unit, device and cross-platform test suites described in
[`docs/testing.md`](docs/testing.md).

> **Maintainer note:** dependency review is currently advisory because the
> repository's **Dependency graph** is not enabled (Settings → Code security).
> Turning it on also enables Dependabot alerts; after that, remove
> `continue-on-error` from that job so a vulnerable dependency blocks the merge.
