# ADR-0017: Relay's own helper, started once over the USB cable

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

The LAN helper ([ADR-0013](0013-shizuku-lan-helper.md)) gets a PC past a VPN that
captures Relay, but only Shizuku can start it. Shizuku is another app, has to be
started again after every reboot, and is started without a PC only through wireless
debugging, which needs Wi-Fi. A tester without Wi-Fi borrowed a hotspot each time.
The same tester saw the phone's VPN app killed about once in ten tries, with the VPN,
Relay and Shizuku running together ([testing.md](../testing.md)).

The Windows app already talks to the phone over adb
([ADR-0014](0014-usb-cable-and-choosing-a-path.md)). A process that adb starts has the
same UID that Shizuku gives the helper.

## Decision

**When a VPN captures Relay and an authorised phone is on the cable, the Windows app
starts the helper from Relay's own APK. After that the cable can come out.** The
person says yes once, on the phone.

### Two processes, so that waiting costs little

| | What it is | When it exists |
|---|---|---|
| The starter | a shell script waiting in `nc` on `127.0.0.1:47656` | from the first plug until the phone restarts |
| The helper | `LanHelper` in `app_process`, a Java VM | only while Relay is sharing and a VPN captures it |

One plug per restart means that something has to stay. A waiting VM is much larger
than a waiting shell, so only the shell stays. Relay connects to the port when it
needs the helper; the connection carries nothing and means only "look now". The
starter then runs the helper, and waits again when the helper has ended.

### Who may do what

There is no Shizuku here to vouch for either side.

- **Relay knows the helper** because the helper hands its binder to a provider in Relay
  that Android guards with `INTERACT_ACROSS_USERS_FULL`, which ordinary apps cannot
  hold, and Relay checks that the caller's UID, as binder reports it, is the shell's.
- **The helper knows Relay** by the UID binder reports on every call, compared with the
  UID the package manager gives for `io.relay.app`. It is the check ADR-0013 has.
- **No secret is in a command line.** The commands hold an APK path and class names. The
  per-session token still travels inside the binder call.
- **The port is not trusted.** Any app can connect to it. All that does is run the
  helper, which asks Relay, is told it is not wanted, and ends. The starter pauses
  between runs, and runs nothing while Relay itself is not running. An app that takes the port first stops the helper from starting, and
  gains nothing else.
- **The APK is Relay's.** The PC asks the package manager for the path and runs nothing
  until it has read the APK's signing certificate and found Relay's. Without this, an
  app that took the name `io.relay.app` on a phone without Relay would be given the
  shell's rights by a PC. Every signature block must name Relay's certificate and the
  v2 block must be there; Android has verified at least one of them at install. On the
  phone the helper checks again that it runs from the path the package manager gives.
- **The provider is Relay's.** An older Relay has none, so another app could take its
  name and send the PC to an address of its own. The PC checks the owner before it asks,
  and the helper checks the provider's UID.
- **It does what the helper does today**, and has no new call.

### Consent

Nothing of Relay's runs as the shell before the person allows it. The PC asks with
Android's own `content` tool, and Relay shows a question with the PC's name. The answer
is kept and can be changed in Advanced. "Not now" is kept too, so that a PC does not ask
at every connection. USB debugging stays the person's own decision, as in ADR-0014.

### When it ends

| | The helper | The starter |
|---|---|---|
| Sharing stops, or the VPN has not captured Relay for half a minute and no PC is connected | ends | waits |
| Relay's process dies | ends (binder tells it) | waits |
| Turned off in Advanced | ends | ends |
| Relay is updated or uninstalled | ends | ends within about a minute: its APK path is gone |
| The phone restarts | ends | ends |

After an update the phone needs the cable once more.

### Order

Plain network, own helper, Shizuku, cable. The own helper is not used unless Relay is
inside a VPN or lockdown is on. Shizuku stays for those who have it, and its switch works
as before.

## Consequences

- The person needs a PC with adb, and USB debugging on, once per restart.
- **Restarting adbd ends the starter and the helper.** Android kills what adbd started
  with it; measured on both emulators, and the shell has no way out of that. Turning USB
  debugging off does it. So may unplugging a phone whose USB mode is file transfer,
  because Android then changes the mode back. That comes from reading Android's code, and
  was not tried on a real phone. Advanced says to use "No data transfer" when it happens.
  A tester's phone has since lost the connection on unplugging in most tries. Changing the
  USB mode restarts adbd too, so the mode has to be set before the helper is started.
- Only the phone's main user is served, and only Android 10 and later: before that the
  phone has no `nc`.
- Whoever installs a build signed with another key, such as a debug build, does not get
  the helper from the released Windows app.
- Relay cannot stop Android from killing a VPN app. It only uses less memory than the
  Shizuku way does; the numbers are in [testing.md](../testing.md).

## Alternatives

- **A secret in the start command.** Refused: other processes of the shell can read it,
  and binder already proves both UIDs.
- **A Unix socket with `SO_PEERCRED`.** Also proved by the kernel, but whether an app may
  connect to a socket of the shell depends on SELinux policy. Binder between the two is
  what Shizuku already relies on.
- **Keeping the VM between sessions.** Simpler, at the cost of a VM's memory all day.
- **Pushing a helper from the PC.** It would need its own versioning against the Relay on
  the phone, and leave a file behind.
