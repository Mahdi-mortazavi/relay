# ADR-0016: A kill switch may outlive Relay, when someone asks for that

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

"Nothing outlives the app" is a safety invariant: Windows removes the adapter and the
filters when the tunnel process ends, so a crash cannot leave a PC without internet.
For someone who uses the kill switch because traffic outside the tunnel is the danger,
that is the wrong way round: a crash is exactly when it leaks.

## Decision

**"Keep kill switch across crashes" is offered, off by default, and only together with
the kill switch.** With it on, the filters are stored by Windows and stay after a
crash and a reboot.

What keeps it from stranding anyone:

- A marker file is written before the filters are. It is deleted when they are known
  to be gone, never because an attempt was made.
- At start, Relay removes what a crash left. That needs one Windows prompt. When it is
  declined, the window says that the internet is still blocked, and Disconnect asks again.
- Connecting without the option removes them first, and fails if it cannot.
- The uninstaller removes them, also with one prompt.

## Consequences

- If the uninstaller's prompt is declined, the filters stay. Installing Relay again and
  pressing Disconnect removes them.
- If the marker cannot be written, the filters are not made to persist.
