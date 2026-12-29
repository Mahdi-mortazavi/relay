# ADR-0024: Relay for Windows, from the phone

Status: accepted, 2026-12-29

## Context

A PC that needs Relay is often a PC with no internet, and Relay for Windows is on the internet.
People carry the installer over by cable or on a stick, or give up.

## Decision

The phone fetches the installer and the PC opens it from the phone.

- A page in Settings, Connection, and a line under the codes while Relay waits for a PC. Nothing is
  fetched before the person presses the button, which says how large it is.
- It is fetched and checked as Relay's own update is: `Relay-Setup-x64.exe` of the latest release, and
  it is only kept when its SHA-256 is in that release's `SHA256SUMS.txt`. It is checked again before
  it is offered, so it can be given to the next PC without internet.
- The PC types an address into its browser: `http://<phone>:47655`. That is the pairing port, which
  is already the one a helper carries past a strict VPN (ADR-0013, ADR-0017) and the one that is open
  while Relay shares, and only then. A line that begins as a browser's does gets the page. Anything
  else is a pairing request or nothing, as before.
- Only the page and that one file can be asked for. Nothing in the request chooses a path. A few at
  a time. Once the person takes it back or stops sharing nothing is offered, and a download on its way ends.

## What it is not safe against

The page is plain HTTP: a browser trusts no certificate a phone could have. Somebody on the same
network who can change traffic could hand the PC another program. The page on the phone therefore
says to do this on the phone's own hotspot or a Wi-Fi you trust. The installer is not signed yet, so
Windows warns about it as it does about the one from GitHub.

## Alternatives

- **The installer inside the APK.** It would make every Android download five times as large.
- **A port of its own.** The helper would have to carry it, and a strict VPN would keep it closed.
