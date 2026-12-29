# Changelog

Notable changes to Relay. Format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/);
a minor version may change behaviour, and says so under *Changed*.

One tag ships both platforms (`vX.Y.Z`) — see [`docs/release.md`](docs/release.md).
Artifacts for every version are on the
[Releases page](https://github.com/Mahdi-mortazavi/relay/releases).

## [Unreleased]

## [2.15.1] — 2026-12-30

What a tester found in 2.15.0. Update both the phone and the PC.

### Fixed

- **The phone showed its code only after some seconds** when it starts Relay's helper to get past a VPN. The code is there at
  once now, and the helper comes while you type it. A PC that connects under a strict VPN in between
  waits for it.
- **Windows: with "Ask for permission only once" and "Block the local network" both on, the PC no longer heard the phone while
  connected**, so it did not follow it to its helper or to a new address. The kept part of Relay lets the app listen again.
- **A PC that has paired before finds the phone sooner.** Under a strict VPN the phone cannot hear a PC that looks for it, and
  the PC's firewall can drop what the phone calls out to everybody. The phone now also tells the PCs it knows directly.
- **A connection could fail again and again until the phone's helper was up.** The PC now follows the phone to its new
  port while it is still connecting, and not only once it is connected.
- **A VPN that blocks the PC is noticed on both sides.** The phone counts a PC it can no longer hear as gone after seconds
  when it knows that its VPN is in the way, and the PC ends the connection and says why.
- **Windows said "choose Yes" while nothing was being asked.** Those words are only there when Windows may really ask, and
  after that Relay says that it waits for the phone.
- **With "Keep the helper until the phone restarts" on, pulling out the cable still ended the connection** if the
  phone had restarted since. A restart closes what the switch opens, and a PC that then started the helper over the
  cable did not open it again. Now it does. Update both the phone and the PC.

### Added

- **Windows: "Block what a VPN may let out" (UDP)**, in Settings, Privacy and protection. Some VPN apps carry only web traffic
  and send the rest, WebRTC among it, by the phone's own connection, and then a site can see your real address. **Check the
  connection** now looks for that through the phone too and offers to turn this on. Off by default: calls and games
  use UDP ([ADR-0023](docs/adr/0023-check-the-connection.md)).
- **Android: that switch now says whether the helper can really come back by itself.**

## [2.15.0] — 2026-12-29

Relay finds out what is wrong by itself, puts itself on a PC that has no internet, and can stop asking Windows for
permission every time.

### Added

- **Check the connection**, in Settings on both apps and on the PC's main screen while it is connected. It looks at every
  step from the PC to the internet, says in one sentence which one fails, and offers the thing that can put it right. On the
  PC it also shows which address and country sites see, and whether WebRTC gives the PC's own address away. It asks outside
  servers only when you press the button, and the page says which ones ([ADR-0023](docs/adr/0023-check-the-connection.md)).
- **Put Relay on a PC from the phone.** The phone fetches the Windows installer, checks it against the release's checksum,
  and the PC opens it in its browser from an address the phone shows. It is kept for the next PC, and works without internet
  from then on ([ADR-0024](docs/adr/0024-windows-installer-from-the-phone.md)).
- **Windows: "Ask for permission only once"**, in Settings, Connection. Off by default, because with it on a program running
  as you can start a Relay tunnel too without a question. Windows asks again after an update that changes the tunnel
  ([ADR-0022](docs/adr/0022-permission-once.md)).
- Icons for the groups of Settings, on both apps.

### Fixed

- **Android 11: turning on "Keep the helper until the phone restarts" could do nothing, without a word.** Relay asked the
  phone two things right after each other on two connections, and the phone drops one that comes that soon. Both are asked
  on one now.

### Security

- The tunnel program no longer lets the other end of its pipe act in its name.

## [2.14.2] — 2026-12-29

Relay notices a lost connection in seconds. Update both the phone and the PC.

### Fixed

- **"Connected" stayed for up to three minutes after the phone was cut off**, for example when its VPN was changed
  for one that lets no PC in. The PC now says "Reconnecting" about 12 seconds after the phone stops answering, half
  a minute at most when nothing is being loaded, goes on by itself if the phone comes back within a minute and a half, and
  otherwise says that the connection was lost.
- **Android: a PC whose lid was closed counted as connected for three minutes.** Now it is under one.
- **A laptop that slept for more than three minutes no longer loses its session** if the phone is still sharing.
- **Android: with "Keep the helper until the phone restarts" on, one dropped connection could stop the helper
  from starting.** Android's debugging sometimes hangs up right after it lets Relay in. Relay now asks again, and
  starts the helper without keeping it if the phone still cannot be asked.

## [2.14.1] — 2026-12-28

Update from 2.14.0 if you have used "Keep the helper until the phone restarts". A 2.14.0 beta counts itself as
2.14.0, so it was never offered that version; it is offered this one.

### Fixed

- **Android: turning off "Keep the helper until the phone restarts" could leave the debugging port open** until the
  phone restarted. Relay hung up too early, and Android's debugging then sometimes restarted without closing it.
  Relay now waits, looks whether the port is closed, and asks again if it is not. A computer still needed a key
  that the phone trusts to get in there.

### Changed

- **Android: newer libraries**: Compose 2026.12.00, AndroidX Core 1.20.0 and ZXing 3.6.0, which draws the QR code.

## [2.14.0] — 2026-12-28

A PC gets past a strict VPN on the phone without Shizuku and, from Android 11, without a cable; and both apps have
a new look. One tester has used it on a real phone, a Galaxy A73; `docs/testing.md` lists what is still open.

### Added

- **A Settings place, behind the gear, on both apps.** It replaces the Advanced list. Every option
  has a plain name, says what it is for and what its default is, and can be put back.
  Settings from an older version are kept.
- **VPN help, on both apps.** It gives the ways past the phone's VPN as numbered steps, and the
  errors a VPN causes lead there. On the phone it also says how things stand now, and the home
  screen and the notification lead to it.
- **Relay's language can be chosen**, Persian or English, apart from the system's. A running
  session goes on. From Android 13 it is also in the system's own app settings.
- **Relay brings its own typeface for Persian**, Estedad (SIL Open Font License 1.1).
- **Android: the setup checklist and the connection details** can be opened again from Settings.

- **Android: Relay's helper has a switch of its own** once the phone is paired, so it can be
  turned off without losing the pairing. The key can be removed with a button under it.
- **Android: the helper can be kept until the phone restarts.** Off by default. It then comes back
  by itself after a cable is pulled out or Wi-Fi goes, for which Android's debugging port stays
  open. The option says what that means.
- **Android: the helper starts by itself.** Once this phone's wireless debugging has been paired
  with Relay, starting to share under a VPN also starts the helper, as long as Wireless debugging
  is on. The code is not asked for again.

### Changed

- **New READMEs and pictures**, made from the real screens of this version.
- **A new look, on both apps.** The icon's arc stands on the main screen, between phone and PC, and
  is drawn in the state the connection is really in. Solid grounds and lines take the place of
  the glass cards. On Android, Start Sharing and Stop stay at the bottom, under the thumb.
- **In Persian, speeds and totals have Persian digits.** The code stays as it was. The PC also takes
  a code typed with a Persian keyboard.
- **Windows: an option that works only with another one is disabled until that one is on.** It could
  be switched on and silently did nothing. Its value is kept.
- **Windows: the phone's address moved** from the connected screen to Settings, Help and report.
- **Android: the home screen shows one card at a time**, the one that matters most, instead
  of up to six.

### Removed

- **Android: the option that sent the PC's traffic with a fixed TTL of 65.** A phone that
  had it on goes back to the normal value after the update.

### Fixed

- **Some sites failed after a VPN was turned on under a connected PC**, often with
  `ERR_SSL_VERSION_OR_CIPHER_MISMATCH`. Windows and the browser kept the addresses they had been
  given without the VPN. The PC now looks names up again when the phone's network changes.
- **A connection could come up and carry nothing**, or not come up at all, right after an attempt
  that had failed. The failed attempt's request arrived late and took the new connection's key.
- **Stopping on one side left the other one "connected"** for up to three minutes. Each side now
  tells the other, and the PC says that the phone stopped sharing.
- **Android: turning a VPN on while a PC was connected cut the PC off** until sharing was stopped
  and started. The helper, or Shizuku, is now called in the middle of a session too, and the PC
  follows. Connections of the PC that were open on the old network are opened again on the new one.
- **Android: a PC that went quiet kept its last speed on the screen.** It now falls to zero.
- **Android: a reached data limit said "online"** above the sentence that said the opposite.
- **Windows: a setting that Windows refused to save said so only in the log.** It now says so under
  the option.
- **Android: the helper that lets a PC past a strict VPN could not start** when another
  app happened to hold UDP port 51822, for as long as that app ran. It now takes the
  next free port.
- **Windows: the first connection after a tunnel that had died could fail** with
  `ERR_WG_START_FAILED`, when Windows took more than fifteen seconds to replace the
  adapter. It is now tried once more.

## [2.13.1] — 2026-12-26

### Fixed

- **Windows could not connect at all in 2.13.0.** Every attempt ended in
  `ERR_WG_START_FAILED`, with or without a VPN on the phone, over Wi-Fi, a hotspot or a
  cable. Update the PC; a phone on 2.13.0 needs nothing.

## [2.13.0] — 2026-12-26

A PC can now get in when the phone's VPN blocks it. The ways past a VPN and the Windows
filters were tested automatically: on Android emulators with a test VPN, and on a
Windows runner with a real tunnel adapter. Wi-Fi Direct, the speed caps and the changes
to the Windows window have no test. **None of it has been used on a real phone with a real VPN app
yet**; `docs/testing.md` lists what is open. This is not a promise that every VPN works.

### Changed — read this before updating

- **Windows blocks more around the tunnel.** "Block traffic around the tunnel", on by
  default as before, used to stop only DNS and IPv6. Now everything outside the tunnel
  is blocked except your local network and the addresses you exclude. Printers, shared
  folders and remote desktop keep working. **Another VPN on the PC, such as Tailscale
  (100.64.x), or a local network with public addresses stops working while Relay is
  connected**: exclude its range in Advanced, or turn the option off.
- **If those filters cannot be installed, Relay does not connect.** It used to connect
  without them.
- **Several PCs can be connected at once.** Each PC that pairs by code gets its own key
  and address. One QR still serves one PC.
- The long code has ten characters on `10.x` and `172.16–31.x` networks, and eight on
  `192.168.x`. Relay 2.12 on Windows does not take the ten-character one; the two-digit
  code and the QR work with it.

### Added

- **USB cable, without typing commands.** *Connect by USB cable* on Windows finds the
  phone, opens the way and closes it afterwards. When a phone Windows can hear does not
  answer, it tries the cable by itself. It needs USB debugging on the phone and `adb` on
  the PC; Relay says so when either is missing and never downloads `adb`. The phone
  listens only while sharing is on and a cable is in, only to itself, and asks about
  every PC that is not trusted. After three requests in a row that nobody allowed it
  stops asking until sharing starts again. It can be turned off in Advanced. The phone
  needs this version too. [ADR-0014](docs/adr/0014-usb-cable-and-choosing-a-path.md)
- **Shizuku helper (off by default).** With Shizuku or Shevery running, a small part of
  Relay carries the PC's packets past a VPN, "Block connections without VPN" included. It
  does not touch the VPN or its settings, and the PC's traffic still leaves through the
  VPN. Shizuku has to be started again after each reboot.
  [ADR-0013](docs/adr/0013-shizuku-lan-helper.md)
- **The phone says how a PC can get in**, and says plainly when none of the ways can work.
- **Block local network** on Windows (off by default). DNS never goes to the local network
  on ports 53 and 853, whether it is on or off.
- **Addresses and ranges to leave out of the tunnel** on Windows, nothing wider than `/8`.
- **IPv6 inside the tunnel**, on by default with a switch on Windows. Sites on it open when
  the phone's connection has IPv6.
- **Keep kill switch across crashes** on Windows (off by default).
  [ADR-0016](docs/adr/0016-kill-switch-across-crashes.md)
- **Wi-Fi Direct** on the phone, for when there is no network to share on.
- **Advanced on the phone**, all off until set: DNS over HTTPS, another DNS server, upload
  and download caps, a session quota, port forwards to the PC, a ping relay and a fixed
  TTL. [ADR-0015](docs/adr/0015-optional-doors.md)
- Two Android libraries: `dev.rikka.shizuku:api` and `:provider`.

### Fixed

- **Phones on some VPNs got no answer out.** With a VPN that routes in two halves or allows
  bypass, the phone's answers went into the VPN. They now leave the way the PC's packets
  came. This is a partial improvement: a VPN that takes the default route, and "Block
  connections without VPN", still need the cable or Shizuku.
- **Slow or broken downloads on networks with a small packet size.** Small packets passed
  and large ones were dropped.
- **Windows took every connection for a new network** ("Relay 9"). It is one network now.
- **Cancel on Windows** left the busy screen up while the phone was asking.
- **Two screens on top of each other on Windows (#188).** A cause was found in the code
  and removed. The fault was not reproduced, so please say if you still see it.
- After the phone moved to another address, a PC that followed it was shown as missing.
- If Shizuku stops while sharing, connecting by code goes on working.
- On Windows, only you and administrators can open the pipe that carries the session's
  key to the tunnel. Before, another account signed in on the same PC could read it.
- An entry such as `8.8.8` for DNS is refused instead of being erased.
- Settings in Advanced on Windows have names for screen readers.

### Diagnostics

- The report now tells apart the causes behind "connected, but no internet" and failed
  pairings: which network was used, whether the phone and the internet answered, each
  pairing attempt with its result, and how the Windows prompt ended. **The reports of "no
  internet" (#204, #207, #210, #185) have no proven cause yet and are not claimed as
  fixed.** A new report from *both* devices is what will settle them.
- The message for a closed Windows prompt mentions the taskbar and the administrator
  password (#193, #208).

## [2.12.0] — 2026-11-10

### Added

- **Trusted computers: "Always allow".** The phone's approval prompt gains a
  third choice for a Windows PC, and the computers you choose it for stop being
  asked about. Manage them under Advanced → Trusted computers: each shows its
  name and a short fingerprint, and can be removed one at a time or all at once.
  A computer is recognised by a key it holds, not by a name or an address — both
  of which anyone on the network can type — so a stranger copying your laptop's
  name still gets the prompt. The Windows app makes its key on first use and
  keeps it under `%LOCALAPPDATA%\Relay`. Older phones and older PCs are
  unaffected in either direction. Design: [ADR-0012](docs/adr/0012-trusted-computers.md);
  contract: `shared/pairing-beacon.md` → "Trusted computers". Not yet checked on
  hardware; the list of what to check is in `docs/testing.md`.

- **Windows: automatic updates can be turned off (#173).** Advanced → "Update Relay automatically".
  When off, Relay never checks for, downloads or installs a version by itself; it applies from the next launch.

### Fixed

- **Android 17: the PC could not find or pair with the phone.** Android 17
  blocks an app that targets API 37 from using the local network until it holds
  `ACCESS_LOCAL_NETWORK`, and Relay neither declared nor asked for it. The block
  is silent: the beacon never left the phone and the pairing port dropped the
  PC's connection, while sharing looked healthy and the diagnostic report showed
  no errors. Relay now declares the permission and asks for it, once, when
  sharing starts on Android 17. Earlier versions are unchanged.

### Documentation

- **READMEs redesigned** in both languages: a "how it works" diagram, feature
  cards, a comparison with USB tethering, hotspots and proxy apps, and an FAQ.
  The diagram, icons and social preview are drawn by `scripts/readme-assets.py`.
- **`llms.txt`, `AGENTS.md` and `CITATION.cff`** so AI assistants, coding agents
  and citation tools describe Relay from the source rather than guessing.
- **A new README cover in the iOS 27 / Liquid Glass style**: a drifting aurora,
  floating glass, the phone showing its code and the PC's window going live,
  with traffic riding the encrypted link between them. It is CSS and SMIL
  inside the SVG, still under `prefers-reduced-motion`, and a finished
  picture with animation off. `scripts/readme-cover.py` draws it, the
  narrow version and the matching social preview.
- **`docs/architecture.md` matches the app again**: one WireGuard transport
  (ADR-0009), pairing by beacon and two-digit code, and the automatic route
  (ADR-0011). It still described the retired SOCKS5 Fast Mode as the default.

## [2.11.1] — 2026-10-21

A tidy-up of the screens 2.11.0 rebuilt, and of the repository around them.

### Changed

- **Android → Advanced is three groups**, each with a heading: *Connection*
  (the phone's address and where the PC's traffic goes), *Appearance*, and
  *Diagnostics* (version and activity log). The manual proxy field is folded
  behind *Use a specific proxy* unless one is already set — almost nobody needs
  it now that the route is automatic.
- The notification, tile and widget say **"Sharing with your PC"** instead of
  counting devices: only one PC can ever be connected.
- The idle screen drops its tagline. The one button is the subject.
- Unused strings removed from both apps.

### Docs

- **Both READMEs rewritten**: shorter, in the same order in both languages, and
  with a plain section on sharing a phone that runs a VPN — including the limit
  (a VPN with no LAN option, no per-app list and no local proxy can't be shared)
  and what to try instead.
- The Persian README now calls the app «رله», as the app itself does.

## [2.11.0] — 2026-10-21

An interface release. Every change here traces to a numbered finding in
[`docs/ux-audit.md`](docs/ux-audit.md), which also lists what is still open.
Nothing about the tunnel, pairing or routing changed.

### Fixed — buttons that said one thing and did another

- **Windows "Try Again" now tries again.** For ten error codes it only went
  back to the idle screen, exactly like the *Dismiss* beside it. It now repeats
  the last attempt: the same phone, found again by its code in case it moved;
  the same long code; or the same QR.
- **Android errors lead with the fix.** When only a setting can help (no Wi‑Fi
  or hotspot, only mobile data, only the VPN), the main button opens network
  settings. *Try Again* is still there, for after the setting is changed. Each
  error also says what Relay already tried, and keeps the code and recent log
  lines under *Technical details*.
- An unknown error on Windows no longer shows the retired proxy's message.
- The Windows status chip says **Problem** on an error, not "Not connected"
  beside a red dot.

### Changed — the phone's connected screen is about the connection

It used to be the pairing screen with one extra line, so the biggest things on
it were a code and a QR nobody needed any more. Now it says the PC is online,
shows **download and upload speed** with totals underneath, and keeps the code
one tap away.

### Fixed — the approval prompt names the computer

The PC has always sent its name, and the pairing contract has always said the
prompt shows it. The phone threw it away and showed only an address. Both the
dialog and the notification now read "MAHDI‑LAPTOP (192.168.1.23) wants to
share your connection". The name is cleaned first: control and
direction-override characters removed, at most 32 characters. While it waits,
the PC shows the same name, so the two screens can be checked against each
other.

### Accessibility

- **Screen readers hear state changes.** TalkBack and Narrator are told when
  the state becomes Starting, Waiting, Connected or Problem. Before, every
  change was silent.
- **Android shows the state as a word**, not only a coloured dot.
- **Contrast.** A new test reads `shared/design-tokens.json` and fails if any
  text colour is below 4.5:1 on the worst background it can sit on. It found
  five such colours, and all five are now fixed in `/shared` first: light
  warning, light secondary, light accent, light error and dark error. On
  Windows, small captions (the status chip and every Advanced label) went from
  3.3:1 to 6.0:1.
- **Enter on Windows acts on the focused control.** Before, pressing Enter on
  *Dismiss* ran the main action.
- **Text scaling.** Windows buttons and the code box grow with *Text size*
  instead of clipping. Advanced labels wrap instead of truncating. Android
  paragraphs use a new 14/21 style instead of 12/16, and banner buttons sit
  under the text so long sentences stay readable at large sizes.
- **Reduced motion.** Android stops its pulses when *Remove animations* is on.

### Persian and right-to-left

- Windows speeds and sizes are in Persian (کیلوبایت، مگابایت، در ثانیه).
  Figures stay Latin with a full stop, because they are compared across two
  screens.
- Phone rows on Windows are separate runs instead of one padded string, so a
  Latin model name and a Persian link word no longer reorder each other.
- The Advanced arrow points the right way in RTL.
- Onboarding step numbers follow the reader's digits.

### Changed — first run

Onboarding separates the two things sharing needs (notifications, battery)
from the three shortcuts (tile, widget, long-press), and can be skipped from
the first screen. The notification step now ticks as soon as it's allowed.
"No VPN is active" no longer uses the warning colour, and the battery request
no longer appears twice.

## [2.10.0] — 2026-10-21

The release for everyone who has a VPN on the phone and a PC that finds the
phone and then gets nothing — #124, #125 and #126 — and for the two Windows
reports that followed.

### Changed — Relay chooses the PC's route by itself, and keeps choosing

Until now the arrangement that gives a PC both the connection *and* the VPN on
a capturing phone needed two steps: exclude Relay in the VPN app, then find
Relay's Advanced section and tap the proxy it had found. Almost nobody did the
second, so the people who did the hard part got the phone's bare connection.

Relay now decides for itself, again every ten seconds while sharing
([ADR-0011](docs/adr/0011-automatic-route.md)):

- **Relay inside the VPN** → the phone's own route, which already is the VPN.
- **Relay outside the VPN, and the VPN app's local proxy answers** → through
  that proxy, so the PC gets the VPN.
- **Neither** → the phone's own route, so the PC stays online.

It asks Android which network *Relay* is on rather than guessing, and the
switch happens under a live tunnel: same keys, no handshake lost, open
downloads finish on the path they started on. A proxy that was carrying the PC
has to miss two looks in a row before it is given up.

This also makes **proxy-only VPN modes** work out of the box — Oblivion's
`SOCKS5 only` and the proxy modes of v2ray- and sing-box-based clients. With no
system VPN nothing captures Relay's replies, so the PC pairs first time, and
Relay finds the VPN behind its loopback port. For the phones in #126's group 3,
where the approval prompt never appears, that is now the simplest fix.

Advanced shows the route in force and why. A proxy typed by hand still wins and
is never dropped; **This phone's route only** restores the old behaviour.

### Added — a kill switch on Windows (#165)

**Advanced → Kill switch.** Off by default. When on and the phone stops
answering, the tunnel stays up and holds the laptop's traffic instead of letting
every app fall back to the laptop's own connection without a word. The window
says Reconnecting, and when the phone answers again on the same sharing session
traffic resumes with nothing pressed. Disconnect always works.

It needs no firewall rule of its own: the tunnel's default route, kept in
place, is what does the blocking, and it disappears with the tunnel process
exactly as before.

### Fixed — a laptop whose only internet is Relay never updated (#166)

The update check runs shortly after launch — when nothing is connected yet, so
on a laptop with no other internet it failed ("No such host is known") and its
retry was five, then ten, then twenty minutes away. A short session ended
before any of them. The tunnel coming up now brings a failed check forward, so
those laptops update like everyone else. A check that already succeeded is not
repeated.

### Changed — the "no reply" banner names the fix that keeps the VPN

`PC_GOT_NO_REPLY` now says that excluding Relay, or switching the VPN app to
proxy mode, keeps the VPN for the PC — because Relay finds the proxy itself.

## [2.9.0] — 2026-09-17

Relay is being prepared for the open-source app repositories. Most of that is
metadata, but one thing in it is a real behaviour change and it is why this is a
minor release rather than a patch.

### Changed — updates belong to whoever installed Relay

Relay checks GitHub for a newer APK and offers to install it. That is right for
someone who downloaded the APK, and wrong for everybody else: an app repository
already updates what it installed, and a banner asking you to sideload a file
instead quietly pulls you out of the channel you chose. On a build signed by
someone else's key it is worse than that — the sideloaded APK cannot install
over it at all, so the banner leads to a dead end.

Relay now asks the platform who installed it. If that is a repository client —
F-Droid, F-Droid Basic, Droid-ify, Neo Store, Foxy Droid, Obtainium, or Play —
**the update check does not run**. Nothing on screen, nothing fetched.

A copy you downloaded yourself behaves exactly as before: it checks, it shows a
banner, and it installs only if you tap the button and confirm Android's own
prompt.

It fails toward *showing* the banner. Android offers an app no way to ask whether
an installer is a store, so the list cannot be exhaustive — and an identifier
that is missing or misspelled has to cost a redundant banner rather than a missed
update. A test pins that direction, because the inverse is the tempting way to
write it and the inverse is silent.

This is also what IzzyOnDroid's inclusion policy requires: fetching executable
binaries must be opt-in. The copy such a repository serves now never fetches one.

### Added — descriptions the repositories can read

`fastlane/metadata/android/{en-US,fa}/` now carries the title, summary, full
description and per-version changelogs, in English and Persian. F-Droid and
IzzyOnDroid read that structure directly, so there is one copy of this text
rather than one here and another pasted into a submission.

Three things are in that description because leaving them out would have been a
false claim by omission: that the Android app is one half of a pair and does
nothing without the Windows client, that it checks GitHub for updates and what
that means, and why each permission exists.

### Added — how to get updates without checking back

Both READMEs now link [Obtainium](https://github.com/ImranR98/Obtainium), which
watches the releases page and installs each new version itself. The link goes
through Obtainium's own redirect, because GitHub strips `obtainium://` from
rendered pages and a direct deep link would have been dead.

### Added — where Relay stands in each repository

[`STORE-LISTING-STATUS.md`](STORE-LISTING-STATUS.md), with the requests and the
metadata draft in [`docs/store/`](docs/store). Obtainium and Komi Store need no
submission at all; the IzzyOnDroid request is written; F-Droid is not ready, and
the file says which three toolchain problems have to be fixed first rather than
implying it is a paperwork delay.

## [2.8.9] — 2026-09-17

### Fixed — `ping` through Relay always succeeded, and meant nothing

Reported by a user whose phone and laptop both said **Connected** while nothing
worked. Their output:

```
ping 1.1.1.1        ->  Reply ... time=49ms TTL=64
tracert 1.1.1.1     ->  1   315 ms  291 ms  55 ms  one.one.one.one [1.1.1.1]
nslookup google.com ->  DNS request timed out
```

The first two lines are the tell. A real `1.1.1.1` is dozens of hops away and
answers with a TTL in the forties; **`TTL=64` means one hop**, and a traceroute
that finishes in **one hop** means whatever answered ignored TTL. Something
local was replying.

That something was Relay. The gVisor stack it forwards through has to run in
promiscuous mode — without it, the TCP and UDP forwarders never see a packet
addressed to the internet — and with `icmp.NewProtocol4` registered, that same
setting made gVisor treat an echo request for **any address in the world** as
locally destined and answer it from inside the phone. Relay forwards TCP and UDP
and nothing else, so every one of those replies was a statement about a path
nothing had tried.

So the first command anybody reaches for could not fail. It cost that user an
evening, and it is exactly what this project says it will not do: claim a state
it is not in.

Echo requests for anything but Relay's own end of the tunnel are now dropped.
`ping 10.13.37.1` still answers — the peer really is talking to it, and the
Windows client measures tunnel latency with it. Everything else gets silence,
which is the truth: **Relay does not carry ping.**

Not forwarded instead, because it cannot be honestly: Android gives an app no
unprivileged way to send ICMP, and the SOCKS5 upstream added in 2.8.6 cannot
carry it at all, so forwarding would work in one configuration and not the other.

**How to actually check a tunnel** is now written down in
[`diagnostics.md`](docs/diagnostics.md) — four commands, in the order to read
them, testing TCP and UDP separately, because one of them working while the
other does not is a different fault from neither working.

**This fixes the diagnosis, not that user's connection.** What is wrong there is
still open: their phone reports a VPN with no local proxy Relay could find, and
whether TCP crosses at all has not yet been measured.

## [2.8.8] — 2026-09-16

### Added — Relay finds the VPN's proxy port for you

2.8.6 added the setting that puts the PC on the phone's VPN, and left the hardest
part to the person: a port number nothing tells you. The field's placeholder
suggests v2ray's `10808`. The phone this feature was built against was on
**`1819`**. Finding that meant dumping `/proc/net/tcp` over adb — which an app
cannot do, because Android 10 stopped showing an app any socket but its own.

So Relay knocks instead. Opening **Advanced** with the field empty scans the
loopback ports these clients are found on, and offers one that answers — one tap
to use it. Offered, not filled in: this is the only setting in Relay that changes
where packets go.

The probe asks each port for **UDP ASSOCIATE**, not just a greeting. A proxy that
grants `CONNECT` and refuses datagrams would pass a politer check and then break
every name lookup the PC makes, so nothing would work at all while the setting
read correctly. Tor's SocksPort is that proxy, and it is in the candidate list so
the scan has to meet one and turn it down.

Nothing leaves the phone: every probe is a loopback connection to another process
on the same device.

**Excluding Relay from the VPN still cannot be automated, and this is not a
"not yet".** That list belongs to the VPN app, which hands it to
`VpnService.Builder.addDisallowedApplication` when it builds its tunnel; no
public API reaches another app's list and the settings key that would hold it
throws. [`vpn-compat.md`](docs/vpn-compat.md) now records it as a refusal with
its reason — along with the part people lose half an hour to: Android reads that
list when the tunnel is **built**, so changing it does nothing until the VPN is
turned off and on.

### Fixed — the Windows busy screen described a feature removed three ADRs ago

While connecting, Relay said it was *"checking the network and applying your
proxy settings."* It has changed no system-wide setting since ADR-0009 removed
Fast Mode. So the one screen someone stares at while nothing visibly happens
described a thing the app does not do — and left out the thing that does.

Starting the tunnel needs a network adapter, the adapter needs elevation, and
Windows' `runas` blocks with no timeout until the prompt is answered. That prompt
appears on the secure desktop, behind whatever window is in front. Unanswered, it
looks exactly like a hang — and the phone, twenty seconds after sending the
configuration, reports that no reply left it, which is a guess and the wrong one:
nothing left the PC. The line now names the prompt.

### Corrected — an A/B in the docs had one row of evidence, not two

2.8.7's notes and `docs/testing.md` presented both rows of the proxy measurement
as proof. Re-measured with no tunnel up at all, the laptop's own exit reads
`109.125.167.170` from Cloudflare and `31.171.100.141` from ipify — the same
egress, two services, two addresses. The "control" had come from one and the
table from the other, and the phone was on the same Wi-Fi as the laptop, so an
excluded Relay's egress and the laptop's own are the same connection.

The feature's claim is unaffected: `warp=on` is a Cloudflare WARP egress, the
laptop cannot produce one by itself, and it appears only with the proxy set. But
half of what was offered as evidence was not evidence, and is now marked as such
wherever it was published.

## [2.8.7] — 2026-09-16

A release about the release before it. 2.8.6's proxy forwarding shipped with the
part that mattered untested; it has since been measured on hardware, and the
measuring turned up a bug in how Relay keeps itself current.

### Fixed — one failed update check cost a whole day

Seen on the maintainer's laptop with 2.8.5 installed and 2.8.6 published: the
check at launch did not complete, left nothing behind, and the next one was
twenty-four hours away — so that launch was never going to update. A relaunch
seven minutes later downloaded all 48 MB and installed it in thirty-seven
seconds, over the same network that answered `api.github.com` in under a second
either side.

The cause was that "there is nothing new" and "I could not find out" arrived at
the loop as the same answer, so both were followed by a full day's wait. They are
now distinguishable: a check that could not be made is retried in **five
minutes**, doubling and stopping at the ordinary daily interval, so a laptop
offline for a week is not asking every five minutes for a week.

A failed check still shows nothing and interrupts nothing — but it is now
written to the activity log. It was not, which is why the one time it happened
there was no way to tell afterwards which of the two silent paths the app had
taken.

### Verified — 2.8.6's proxy forwarding carries real traffic

Measured against Oblivion's own SOCKS5 port on an SM-A307FN, with the VPN
full-tunnelling the phone: it grants UDP ASSOCIATE, 10 MB crossed at 1.5 MB/s,
and the laptop's exit became a Cloudflare WARP address — `104.28.192.178`,
`warp=on` — which appears only with the proxy set and is gone when it is
cleared. Nothing changed in the app; this is the claim 2.8.6 made now standing
on numbers.

*Corrected after publication:* this release originally cited the empty-proxy
address as the other half of an A/B. It is not evidence — the phone was on the
same Wi-Fi as the laptop, so an excluded Relay's egress and the laptop's own are
the same connection, and the two readings had come from different services.
`docs/testing.md` has the correction. The `warp=on` half stands.

The port is rarely the one you would guess — Oblivion's is `1819`, not the
`10808` the field's placeholder suggests — so
[`vpn-compat.md`](docs/vpn-compat.md) now says how to read the real one off the
phone.

### Verified — the accent colour, on a real screen

`#4ADFBF` in dark and `#0F7A63` in light, sampled off screenshots from the
phone rather than inferred from the tests that were already passing.

## [2.8.6] — 2026-09-16

Everything here came out of one hardware session: a Samsung SM-A307FN over USB,
with a full-tunnel VPN live on the phone.

### Added — the PC can get the phone's VPN again

Relay had two states and neither was the one people wanted. With Relay inside
the phone's VPN, the VPN swallows Relay's replies and the PC cannot connect at
all. With Relay excluded — which is what every VPN's own support tells you to do
— the PC connects and gets the phone's **internet** rather than the phone's
**VPN**, because Relay cannot send through a tunnel it has been shut out of.

Excluding Relay is what makes the connection possible and what takes the VPN
away, and those are the same act. So the traffic has to go back into the tunnel
by another door, and nearly every VPN client already has one: a local SOCKS5
port, there to serve the apps it is not routing.

**Advanced → "Send the PC's traffic through a proxy."** Empty by default, which
is what every release so far did. Set it to the VPN's local port and Relay stays
outside the tunnel so it can answer the PC, while what it forwards goes in
through the proxy. Both at once.

It carries **UDP**, not only TCP — the SOCKS5 client is written by hand for that
reason, because a proxy mode that silently dropped datagrams would turn Relay
into a browser tunnel with nothing on screen to say so. Calls and games keep
working. See [ADR-0010](docs/adr/0010-forward-through-a-local-proxy.md).

This does not help a VPN with no local port and no local-network exemption.
There, the choice between the connection and the VPN still stands — Relay can
describe the arrangements that exist, not add a port to somebody else's app.

### Fixed — Relay said the VPN was shared when it was not

The advice to exclude Relay ended with *"the VPN keeps running — Relay shares
it."* It does keep running, for everything except the PC, which is the one thing
the person is looking at.

Both apps now lead with **"local network access"** where the VPN offers it —
the only setting that keeps the connection *and* the VPN without a proxy — and
state the trade plainly where it does not.

Also written down, because it cost half an hour to find: Android reads a VPN's
per-app exclusion list when the tunnel is **built**, so changing that setting
does nothing until the VPN is turned off and on again.

## [2.8.5] — 2026-09-16

Tested against a real phone — a Samsung SM-A307FN on Android 11, over USB
tethering, with a full-tunnel VPN live on it. That is the configuration
[`vpn-compat.md`](docs/vpn-compat.md) describes and no CI job can assemble, and
it produced three findings.

### Fixed — the activity log cut off the only part worth reading

The Windows log did not wrap, inside a box that only scrolls vertically, so
every line wider than the popover lost its tail. On the test machine that meant
`Tunnel did not start: ERR_WG_` and `Full Mode: dialling 192.168.1` — the error
code and the address, which are the two things a log line exists to carry.

### Fixed — the "that phone can't answer" message named the wrong fix

It worked exactly as designed: the phone advertised that its replies were not
getting out, the PC marked the row **can't answer** before it was clicked, and
clicking refused in four seconds instead of spending twenty-three.

Then it told the user to turn off *"Block connections without VPN"* — while the
phone had just reported that setting was **off**. That is the commoner case: an
ordinary full-tunnel VPN swallows replies just as thoroughly and has no such
switch to find. The message now leads with the fix that works — excluding Relay
in the VPN app's own per-app or split-tunnel list — and mentions the other
second. The PC cannot know which cause it is, on purpose: what the phone
broadcasts says only *"replies are not leaving"* and never names a VPN.

### Fixed — a spent installer no longer lives in `%TEMP%` forever

A 48 MB `Relay-Setup-x64.exe` was found sitting in the update directory with no
record beside it, its hash matching the published release exactly: a real
download that did its job and was then abandoned.

The *successful* path left it, which is why no failure test caught it.
Installing clears the record before starting the installer, then the app exits so
Setup can replace it; the relaunched app finds no record and returns at the first
line, and the only thing that deletes an installer needs a record to be
reachable. So every successful self-update leaked fifty megabytes, permanently,
and the next one leaked fifty more.

### Changed — the shared tokens and the design files agree with the code again

The accent existed as **three** values at once: `#45D6B8` in
`shared/design-tokens.json` and the Compose theme, `#4ADFBF` in the Windows
tokens, and `#4ADFBF` a third time as a private byte table inside the Windows
client. The colour users have actually seen for the life of the product was
written down in no authoritative place. It is `#4ADFBF` everywhere now,
`/shared` first, and the private table is gone.

`/shared` also still carried contrast values Android had already corrected, and
declared a light theme the Windows popover does not have. Both reconciled.

### Fixed — copy that described things that do not exist

- The Full Mode error told the user to *"Try Fast Mode"*. ADR-0009 removed Fast
  Mode; there is no other mode to try, in either language.
- *"Something went wrong. Sharing stopped unexpectedly."* now names battery
  optimisation and points at the exemption Relay already offers.
- `GB`, `MB`, `KB` and `B` were Kotlin string literals — four user-facing words
  that never reached `strings.xml`, so the translation test could not see them
  and a translator had nothing to translate.

## [2.8.4] — 2026-09-13

### Added — each side now says what only it can see

Seven issues say the same thing in different words: *it will not connect and I
cannot tell why*. The cause is structural — a failure is spread across two
devices, neither can see the other's half, and the person is left joining up the
fragments. Both halves of that gap are addressed here.

**The phone tells the PC, on the one channel that survives.** When a phone's own
VPN captures Relay its unicast answers are routed into the tunnel and never
arrive, while its link-scoped broadcast bypasses the tunnel and does. The beacon
now carries an optional `blocked: "replies"` when the phone knows a pairing
cannot complete — either the lockdown setting reads on, which drops LAN replies
by definition, or a PC took a configuration and never handshaked.

This reaches the case that was otherwise unreachable: a capture severe enough to
stop the TCP handshake means `accept()` never returns, so the phone shows no
prompt and no warning at all. On the PC the phone stays listed and clickable —
it is genuinely there — but clicking it explains at once instead of spending
twenty seconds reaching a message whose advice ("scan the QR") is wrong here.

The wire value is deliberately `replies` and **not** `lockdown` or `vpn`: the
beacon is unauthenticated and read by everything on the link, and naming the
cause would tell a whole café that this phone's owner runs a VPN. The
explanation lives on the PC, shown to one person. An unreadable setting sets
nothing at all.

**The PC says which empty its empty list is.** Discovery could fail to start —
port 47654 taken, or a policy forbidding the bind — and that was a log line and
nothing else, on the reasoning that the QR and the eight-character code both
still work. True about the severity, wrong about the silence: a fallback only
helps somebody who knows to reach for it, and what they saw was an empty list
telling them to start sharing on a phone that already was. It now distinguishes
three cases: could not listen, not on a network at all, or listening and nothing
has answered yet.

**Not yet on hardware.** The phone half needs a real capture to observe end to
end, the PC half needs port 47654 held by another program. CI covers the units.

## [2.8.3] — 2026-09-13

### Added — Relay names the setting that is blocking it

When a PC takes Relay's settings and the tunnel never handshakes, the phone now
checks whether Android's **"Block connections without VPN"** is on — and if it
is, says so by name, explains that the setting drops replies to your own network,
and offers a button straight to the VPN screen. The message is explicit that
**your VPN keeps running**; turning it off is never the advice.

Relay can read that one switch and nothing else about it: Android leaves
`always_on_vpn_lockdown` readable to any app and closes the key that would say
*which* VPN. There is no deep link to the page the switch is on either, so the
button opens the VPN list and the message names the last tap.

The reading is three-valued, and **"unknown" is never shown as "off"** — a
full-tunnel VPN with no always-on configured causes the identical fault while
this setting reads off, so a clear reading never means nothing is wrong. Every
diagnostic report's header now carries it, on every start.

**Not yet confirmed on a phone.** The `@Readable` annotation that makes the read
legal is verified in AOSP source for API 31/33/35/36, and no device has been
asked. Nothing else depends on it — a failed read is `unknown` and falls back to
the message 2.8.2 already shipped — but until a phone has answered, treat the
banner as unproven rather than as a feature. `docs/testing.md` carries the four
checks that would settle it.

## [2.8.2] — 2026-09-12

Every item here came out of **one diagnostic log**, sent by a user on Telegram.
The pattern in all of them is the same: Relay had the information and did not
write it down.

### Fixed — turning on USB tethering and pressing Start no longer loses a race

Android takes a few seconds to give a freshly-enabled tethering interface an
address. Relay looked exactly once, saw nothing, and said *"No usable Wi-Fi or
hotspot interface found"* — so switching tethering on and immediately pressing
Start failed, seven times in a row in the log this came from, and then worked
without the user changing anything.

It now looks eight times over about eight seconds. The first look still costs
nothing, so a phone already on Wi-Fi starts exactly as fast as before.

### Fixed — the message now says which link is missing

That one sentence covered four different situations, and told three of those
users to do something they had already done. It is now four messages:

| What Relay found | What it says |
|---|---|
| A link up with no address yet | **"Your cable is still connecting."** Wait and try again — the only one of these that does not ask you to change anything |
| Only mobile data | Turn on Wi-Fi, the hotspot, or the cable |
| Only the phone's own VPN | The same — and it says plainly that **your VPN stays on and Relay will share it** |
| Nothing at all | The original message, unchanged |

### Fixed — a VPN warning that fired on connections that were working

*"Your VPN is blocking Relay"* was raised from a route lookup that predicts which
interface a reply *would* take. The log settled what that is worth: the check
flipped its verdict four times in one session, announced that replies were lost,
and sixty-four seconds later that phone paired a PC and carried its traffic.

A warning that fires on a working connection is the reason the next real one is
not believed. It is replaced by one built on what the phone actually observes —
a PC took the settings, and the tunnel was never handshaked in the twenty seconds
that followed. That is the exact signature of the fault and of nothing else, and
it appears at the same moment the PC gives up, which is what the PC's own message
has always promised.

### Fixed — Windows updates now actually install

Found on the maintainer's own laptop, which was running a build from 16 August
while 2.8.1 was published. A 48 MB installer sat in the temp folder, downloaded
and checksum-verified, **never run**, for three days.

Installing could only happen inside a single run of the app: it had to still be
open, to have been open a while, and to be disconnected, all at the same time.
Relay is opened in order to be *connected* to, so someone who opens it, connects,
and closes it when they are done never met that. Every launch started again from
nothing and downloaded the same fifty megabytes.

A verified download is now remembered, and goes in **when you close Relay** —
which costs you nothing — or at the next launch if the app never got a clean
exit. Its hash is checked again before it runs. The daily check no longer
re-downloads something already on disk, and the first check happens 30 seconds
after launch rather than two minutes, which is longer than many whole sessions.

Separately: an update now installs **over the copy that is running**. Windows
remembers the previous install's folder, and a silent install accepts it with no
dialog for anyone to correct — on that laptop it still pointed at a directory
deleted months earlier, so the update would have installed itself perfectly
somewhere nobody launches Relay from, and reported success.

### Changed — the diagnostic report is worth reading

Every line now carries a level (INFO / WARN / ERROR), an area, and named fields
instead of values buried in prose. A failure records **every network interface
the phone had at that moment**, and why each one was refused:

```
ERROR link  No usable Wi-Fi, hotspot or USB link  code=LINK_NEGOTIATING
            links="rndis0(no-ipv4) wlan0(192.168.1.5 wifi score-3) tun0(10.8.0.2 vpn)"
```

`rndis0(no-ipv4)` is the answer that previously took a message to the user, in
another country, and a day. The report ends with a count of its own errors and
warnings. [How to read one](docs/diagnostics.md).

Two things were wrong in it and are fixed. Its header claimed the clock started
when sharing did; it started when the app did, so a report from a phone open for
ninety minutes began at `4999.58` and read like it came from another machine. And
timestamps followed the phone's language setting — on a Persian phone every
number in a shared report came out in Persian-Indic digits. A report the
maintainer cannot read is a report that was not sent.

## [2.8.1] — 2026-09-10

### Fixed — the phone tells the laptop which way it reached it

A phone with a cable in *and* Wi-Fi on sends its beacon out of both, and the
laptop had no way to tell which copy came by which route. Each datagram now
carries the address of the interface it left by.

### Added — the reply path is recorded before a PC ever knocks

The phone writes a `Reply path checked` line into its diagnostic log when sharing
starts, so a report from a phone whose VPN swallows Relay's replies says so even
when the pairing never got far enough to produce a warning. **Log-only on
purpose** — and 2.8.2 explains why that was the right call.

### Changed

The cable offer says the cable exists where people actually look for it.

## [2.8.0] — 2026-09-07

### Added — connect over the USB cable

Plug the phone into the laptop and Relay uses the cable. No Wi-Fi in range, no
hotspot draining the battery, nothing sharing the airwaves with it.

Because USB tethering is a *system* setting that no app permission can switch
on, Relay does the two things it is allowed to do: it notices the cable and it
opens the right screen. A card appears while you are sharing — *"Cable to your
PC?"* — and its button takes you straight to Android's tethering switch. Turn it
on and the phone says **Over USB**; the PC shows the link on the row it is about
to connect to, and again on the address line once it has.

The card asks rather than announces, on purpose. Android gives no public way to
tell a computer from a wall charger on the other end of a cable, so this is a
good guess and is worded like one — and **Not now** makes it go away until you
plug in again.

What it does *not* claim is that a cable is faster. That was never measured, and
a good 5 GHz link can beat USB 2.0. What is true by construction: nothing else
shares the medium, it works with no Wi-Fi in range at all, and no battery goes
on holding an access point up.

### Fixed — a phone on two links at once

A phone with a cable in *and* Wi-Fi on has two addresses, and the beacon only
ever carried one of them. Every copy of the datagram was built from a single
chosen address and then broadcast on every interface — so the laptop on the
cable was handed the phone's *Wi-Fi* address, which it has no route to. The
failure looked like this: the phone appears in the list, showing the right code,
and connecting times out for no visible reason.

Each datagram now carries the address of the interface it leaves by, and names
what kind of link that is. The PC ranks them and takes the cable.

**Two live addresses are no longer read as a phone that moved.** The old rule —
"a different address for the same code means the phone moved" — turns a phone on
two links into a phone changing house once a second, with the PC re-pointing its
tunnel back and forth for as long as both are up. A different address is a *new*
address only once the previous one has gone stale; while both are fresh they are
two paths to one phone.

**And one phone on two links was being listed as two phones.** The count that
decides "which phone has this code?" was counting *paths*, so a single phone
reported `ERR_CODE_AMBIGUOUS` and appeared twice on the pairing screen, asking
you to choose between two rows that were the same device.

A phone with the hotspot up and a cable in also put its hotspot address in the
QR about half the time — the two scored equally, and the winner was decided by
whichever network interface the system happened to list first.

### Fixed — English text on the Persian UI

The link labels ("USB", "Wi-Fi", "hotspot") were about to ship as English words
baked into shared code, where no translation could reach them. Every user-facing
string in this app exists in both languages; Windows has enforced that since six
keys once shipped missing, and **Android now enforces it too** — the same names,
the same plurals, and the same format arguments in both. A translation that
drops a `%d` throws when it is shown, and only for the people reading Persian.

### Verified on hardware

Not only in CI, which has no cable to test with: a phone and a laptop, both
links live, released 2.7.1 as the PC client. It listed one phone, chose the
cable address, and carried 35.5 MB three times — with the tunnel's packets on
the cable and Wi-Fi idle.

## [2.7.1] — 2026-08-27

### Fixed — the approval prompt could not be answered, and then stopped appearing

Reported as a VPN bug: with a VPN running on the phone, pressing Connect on the
PC never brought up the "allow this computer?" prompt, and turning the VPN off
made it work again. Reproduced on a phone, where the VPN turned out to be a red
herring and two separate faults were hiding behind it.

**The prompt only existed inside the app's own screen.** It reached someone
already watching their phone and nobody else — which is the opposite of the
normal case, because you press Connect on the laptop, where you are looking,
while the phone lies face down on the desk. Measured with Relay in the
background: the request timed out after twenty seconds having shown nothing at
all — no dialog, no notification, no sound.

The question is now asked in the notification shade too, with **Allow** and
**Deny** on it, so it can be answered without opening the app.

**And a missed prompt was remembered as a refusal.** Refusing when nobody
answers is deliberate and has not changed — a phone in a pocket must fail
closed. But recording it was wrong: nobody had decided anything, and yet every
later attempt from that computer was turned away in milliseconds without anyone
being asked. The one prompt that was missed was the only prompt there would ever
be. The only way out was restarting sharing — and toggling a VPN happens to
restart sharing, which is the whole of why this looked like a VPN problem.

A person's answer is still remembered. Silence no longer is.


## [2.7.0] — 2026-08-25

Four defects on the path every byte takes, found by reading it end to end and
then measuring it. Numbers below are from benchmarks that now run on every pull
request, so the next regression here is visible rather than silent.

### Fixed — every connection died after five minutes

The forwarder set a deadline once, five minutes out, and called it an idle
timeout. It was an absolute one: a connection carrying traffic the whole time
was still torn down five minutes after it opened. Large downloads, video calls,
SSH sessions and websockets all failed at the same mark — which from the outside
is indistinguishable from a flaky network, and was reported as instability.

The deadline now moves with the traffic, and it belongs to the pair rather than
to each direction: a download is silent upstream from the first byte to the
last, so a per-direction timeout would reap exactly the transfers it exists to
protect.

### Fixed — leak protection broke `localhost`

The IPv6 rule was written as "all of `ALE_AUTH_CONNECT_V6`", and that is
literally all of it — Windows classifies loopback at that layer too, so it took
`::1` with it. Windows resolves `localhost` to `::1` before `127.0.0.1`, so
while Relay was connected every localhost connection on the machine failed or
stalled: development servers, database clients, apps talking to their own
helpers. Unrelated software breaking, and the tunnel getting the blame.

Loopback is now permitted above the blocks. This cannot leak — loopback never
reaches a network interface, so there is no adapter for it to escape by.

### Fixed — the phone leaked a pooled buffer for every packet

The read path took a buffer from the network stack's own pool for each packet
and never gave it back, so the pool never recycled and the garbage collector
chased the difference — on the phone, on the one processor that measurement
keeps finding to be the limit. Per packet, in both directions, for the life of
every session.

That path is now **3.3× faster and allocates 57% less**. A second queue and a
thread hand-off per packet went with it, which also means the buffering that was
deliberately cut to hold latency down is now the size it was meant to be
(it had been quietly double).

Honest note: this does **not** make downloads faster. End-to-end throughput is
governed by encryption, and measured the same before and after. What it buys is
lower latency under load, and less work and memory on the phone.

### Fixed — UDP held its resources five times too long

Every DNS lookup opens a flow, and each one held two threads, a socket and a
64 KB buffer until it was reaped. UDP never says when it is finished, so that
was five minutes per lookup; a browsing session accumulated hundreds. Now one
minute, which is still generous for the flows that legitimately persist.

### Changed — you are told when the tunnel comes up unprotected

If the filters cannot be installed the tunnel still comes up, deliberately: a
leak is bad and a Relay that refuses to connect is worse. But the only place
that was said was a log nobody reads, while the switch still read "on" — so the
person had been told they were protected and would act on it. It now says so on
screen.


## [2.6.1] — 2026-08-25

### Fixed — the Windows updater could not work on the connections Relay is for

2.6.0 connected the updater. Testing it on a real machine showed it still could
not finish, for two reasons that only appear outside a CI runner.

**It waited to be disconnected before downloading.** On the connection this was
tested from, `api.github.com` answers in under a second and GitHub's release
CDN returns zero bytes in five minutes. That is not an unlucky network — it is
the network Relay exists for. Waiting for the tunnel to be down before
downloading meant waiting for the one state in which the file cannot be
reached, so the check found the new version every day and never got a byte of
it. Relay now downloads whenever it can and waits only to *install*, which is
the part that would cost you your connection. The download can use your phone's
data; once per release, that is the better of the two mistakes.

**It held the whole installer in memory, on one deadline.** Fifty megabytes
buffered in RAM, and a single ten-minute timeout covering the entire transfer —
so a slow link simply ran out of time and, because this path is deliberately
silent, gave up until the next day. It streams to disk now, hashing as it goes,
under a name nothing will run until the hash matches.

## [2.6.0] — 2026-08-25

### Fixed — Relay could not update itself, on either platform

The check, the version comparison, the download, the checksum verification and
the installer launch were all written, all tested, and called by nothing. On
Windows, `UpdateCheck` and `UpdateInstaller` had sat unused for three releases.
On Android, `checkForUpdate` had no callers at all, so the update banner in the
app has never appeared for anybody. A Windows user stayed on whatever version
they first installed, while the README said updates were offered.

They are connected now:

- **Windows** checks a couple of minutes after launch and then daily, tells you
  what it found, and installs it at the next moment the tunnel is down. It never
  interrupts a connection — the installer stops Relay to replace it, and doing
  that mid-call would drop the call.
- **Android** checks when you open the app *and* when sharing starts, so someone
  who only ever uses the Quick Settings tile or the widget finds out too. Android
  does not let a sideloaded app install silently, so it offers; the last tap is
  always yours.

Nothing is installed that was not verified against the checksums the release
published.

Windows also comes back after updating itself. It now closes before running the
installer — otherwise Setup stops on a "please close Relay" dialog that a silent
install does not suppress and nobody is there to answer — and Setup starts it
again afterwards.


## [2.5.0] — 2026-08-25

Two things a user found, both fixed and both checked on the machines they were
reported from.

### Fixed — traffic was leaving around the tunnel

Reported with the detail that made it findable: it happened on a Wi-Fi the
laptop shared with the phone, and never on the hotspot the reporter normally
uses. That asymmetry names the cause.

**DNS.** The tunnel sets a resolver on its own adapter, but Windows resolves
names on *every* interface at once. On a hotspot the only other resolver is the
phone, so nothing shows. On a shared Wi-Fi the other resolver is the router —
and a leak test then lists the local ISP beside the tunnel's exit.

**IPv6.** The client configures IPv4 and nothing else. No v6 address, no v6
route, no v6 block. On any network with working IPv6, every v6 connection left
by the physical adapter carrying the real address, and the tunnel never saw it.

Both are now closed with Windows Filtering Platform rules the tunnel installs
for itself: block IPv6, block DNS, permit DNS only to the tunnel's resolver.
The filters live in a session marked dynamic, so Windows destroys every one of
them when the tunnel process ends — including when it is killed or crashes. A
dead Relay cannot leave a machine that resolves no names, which is what makes
failing closed safe rather than reckless.

Deliberately narrower than a full kill switch. Relay's own discovery keeps
working, so following a phone that changes address survives. There is a switch
in Advanced for anyone who needs the filters off, and it says what it trades.

The first attempt at this shipped and did nothing: the library Relay borrowed
needs a Windows service account, and Relay's tunnel is an elevated user process
by design. It reported success while installing no filters. That is why the
tunnel now says `LEAK-PROTECTION-FAILED` out loud when it cannot protect you.

### Fixed — 2.2 moved data more slowly than 2.0

While connected, the byte counters update once a second. Each update rebuilt the
foreground notification *and* pushed a fresh view across a process boundary into
the launcher, on the phone CPU that is already the limit. Neither surface shows
bytes — the notification counts devices, the widget shows the code — so that was
a round trip every second to redraw identical pixels. Both are now skipped
unless something visible changed.

Measured on two machines on one Wi-Fi, before and after: **5.66 → 14.89 Mbps**
down.

### Changed — the phone does less work per packet

The tunnel handed WireGuard one packet at a time where it is built to take up to
128, so every packet paid the whole per-batch cost. TCP options gVisor leaves
off are now on, including SACK, which matters because this traffic crosses Wi-Fi
twice. The packet queue was over a second deep on a slow link and is now a
quarter of that. Connection splicing reuses pooled buffers instead of allocating
64 KB per direction per connection.

Honest note: on the hotspot topology none of this is measurable, because the
tunnel is not the bottleneck there. Latency through it is 10 ms against 11 ms
for the bare hotspot.

## [2.2.0] — 2026-08-20

### Added

- **A mark of its own.** A signal arcing from one point to another, white on a
  saturated ground, drawn to survive 16 px. Android had been carrying a leftover
  play triangle and Windows whatever .NET puts on an unbranded executable.
- **Quick Settings tile**, with the pairing code in its subtitle, so the shade
  answers "what do I type on the PC" without opening anything.
- **Home screen widget** showing the code large enough to read while you are
  looking at the laptop.
- **Long-press the icon → Start Sharing**, available before the app has ever
  been opened.
- **First-run setup** that walks through notifications, battery exemption, the
  tile and the widget — and adds them for you where Android allows it.
- **Start with Windows**, using the per-user key so it needs no elevation.
  Launched that way Relay comes up in the tray rather than over your work.
- **Updates that install.** The download is checked against the SHA256SUMS the
  release publishes, and nothing that fails verification is kept or run.

### Fixed

- **The window could not be closed.** It was created without a title bar, so
  there was no close button, no minimise, nothing — and clicking away stops
  working once a connection is up. It draws its own controls now. Close puts
  Relay in the tray; Exit on the tray menu still quits.
- **Minimise minimised to the wrong place**, because the tray auto-hide read the
  deactivation as focus moving elsewhere.
- **The update banner's button did nothing.** It had never been wired up.
- **The tunnel now follows a phone that changes address** instead of dialling a
  DHCP lease that has moved.


## [2.0.0] — 2026-08-18

One transport instead of two, a two-digit code that works for it, and the
tunnel finally telling the truth about itself.

### Changed — Fast Mode is gone (ADR-0009)

Relay had two transports. Fast Mode was a **system-wide SOCKS5 proxy**, and it
is removed. Not because it was broken: it was measured working on hardware, and
`curl --socks5-hostname` returned the phone's VPN exit while the laptop's own
exit differed.

It is gone because of what it cost. A machine-wide proxy mutation, a rollback
protocol, a crash-recovery hook, and this project's most dangerous failure — a
stranded SOCKS proxy breaks every application on the machine, and most of the
safety machinery in the Windows client existed for that one risk. What it bought
was TCP-only sharing, so games, calls, installers and anything using UDP were
never actually shared. Telegram Desktop was the common report: the browser
worked, everything else did not, because only some programs honour a system
proxy.

There is now one transport, a real WireGuard tunnel, and **every** application
goes through it.

### Added — pair with the two digits, not just the QR

Full Mode's keys live only inside the QR payload, so a laptop with no camera had
no way in at all. Keys still cannot ride the beacon — it is broadcast and
unauthenticated — so the beacon carries a `pairingPort` and the configuration
comes over a short TCP exchange that is held until the person holding the phone
allows it. The phone mints keys only after Allow, sends them once, and discards
them when sharing stops.

Phones already sharing now appear on the PC's first screen, so one click is the
whole pairing when the list is not empty.

### Added — the connected screen says what is happening

A notification when the tunnel comes up, and live download and upload rates,
totals, tunnel latency and connection duration — every figure read from the
adapter Windows created, so it cannot drift from reality. Latency is measured to
the tunnel's own peer and labelled as such, rather than blaming Relay for the
round trip to a website.

### Fixed

- **"Connected" over a tunnel that had never handshaked.** The client reported
  ready as soon as the WinTun adapter existed, which is equally true of a tunnel
  whose peer is gone or whose keys have rotated. One field report showed four
  `Connected` lines against zero peers seen by the phone. It now waits for a real
  handshake, exits when the peer stops answering, and the app watches for that.
- **Full Mode never reached the Connected state.** It dispatched one state
  transition where Fast Mode dispatched two, so a live tunnel carrying traffic
  displayed "Connecting…" with a Cancel button for as long as you cared to look.
- **Connections opened before the tunnel stayed outside it.** Windows binds a TCP
  connection to a source address for life, so long-lived ones — Telegram's, in
  particular — kept leaving by the adapter they were born on. They are now closed
  when the tunnel comes up so their owners reconnect through it; loopback and the
  local network are left alone.
- **The phone now says when its own VPN is swallowing the tunnel.** Android
  routes by UID, and a full-tunnel VPN claims Relay's, so the handshake reply
  went into the VPN instead of to the laptop. It cannot be fixed from inside the
  app, so it is detected and named, with the one action that helps.
- **Windows refusing to elevate from the install folder** is reported as itself.
  Behind a junction — `%LOCALAPPDATA%\Programs` redirected to another drive —
  ShellExecute fails before any prompt appears, and Relay used to blame other
  VPNs.
- **The popover stopped discarding what you were doing.** It hid on any focus
  loss, so typed codes were lost and the window vanished mid-connect, including
  when the elevation prompt took focus.
- **Relay has a way back to itself.** It appears in Alt-Tab, stays put while
  connected, and stops floating once it is no longer transient — Windows 11 hides
  new tray icons, so the documented route back was behind a chevron.
- **Advanced is reachable at any window size.** The window is capped by its own
  maximum and again by the monitor's work area, and nothing scrolled, so
  expanding Advanced pushed content under the bottom edge of a window that cannot
  be resized.
- **Errors stopped recommending a mode that no longer exists.**

### Removed

Fast Mode, the in-repo SOCKS5 server, the system-proxy session with its
snapshot, rollback and crash-recovery hook, and the `--restore-proxy` entry
point. Nothing Relay does now outlives its process.

### Known limitations

- **Sharing a phone VPN that captures Relay's UID does not work yet.** Inside the
  VPN the tunnel's own transport is swallowed; excluded from it, the forwarded
  traffic is the phone's plain connection. Relay detects the first case and says
  so. Routing forwarded traffic through the VPN app's local proxy is the
  intended fix.
- One client per sharing session: the endpoint is configured with a single peer,
  so the QR and the code deliver the same configuration rather than two.
- No split tunnelling or per-application routing; the tunnel is all or nothing.


### Fixed — the August field reports

Five separate defects, reported together and for a while assumed to be one. The
thread that connected them was that nothing in the product could say which build
was in front of anybody.

- **Browsers now actually go through Relay.** The system proxy was written as
  `socks=host:port`. In WinINET's syntax that means SOCKS**4** — Chromium maps a
  bare `socks` scheme to `SCHEME_SOCKS4` — and the phone only ever speaks
  SOCKS5. So Chrome and Edge opened a socket, sent a SOCKS4 handshake, and had
  it dropped, on every page, while Relay's own health probe spoke SOCKS5 by hand
  and went on reporting **Connected**. Users found that entering the same
  proxy by hand in a browser extension worked perfectly and concluded the app was
  broken; it was. The value is now `socks=socks5://host:port`, asserted
  literally by a test so no future edit can quietly walk it back.
- **The Windows QR scanner reads a phone.** Camera frames arrive as BGRA8, four
  bytes per pixel, and were handed to ZXing's three-argument constructor — which
  does not auto-detect anything, and is hard-coded to three-byte RGB24. Every
  frame was consumed at the wrong stride, squeezed by 4/3 with the alpha byte
  folded in as a bright comb; no finder pattern survived, so scanning failed at
  every distance in every build. The decode moved into `Relay.Core` as
  `BgraQrDecoder`, where a test can render a real QR into a real BGRA buffer and
  demand the payload back — which is why this went unnoticed for seven releases:
  it lived in a WinUI project no test assembly can reference. Dark-mode QR codes
  (light-on-dark) now decode too.
- **Exit and Disconnect work from the tray.** Two independent causes, both
  fixed. The tray icon was created free-floating, so its menu had no XamlRoot to
  route clicks through; it now lives in the window's visual tree with an
  explicit `ContextMenuMode`. And every menu command awaited an unbounded
  operation: a Full Mode handshake blocking on a pipe read held the session lock
  that Disconnect and Exit both need, so the menu opened, accepted the click and
  did nothing, forever. Reads now have a deadline, commands have a timeout, and
  Exit has a backstop that no managed code can block. "Only Task Manager could
  close it" is not a sentence that should be true of a tray app.
- **The camera preview is no longer mirrored on a right-to-left Windows.** The
  window sets `FlowDirection` for RTL locales, which mirrors its whole subtree —
  including the `Image` showing camera frames. The preview is pinned to
  left-to-right. (Cosmetic on its own; it is not why scanning failed, and
  treating it as the cause is part of what delayed finding the real one.)
- **A phone sharing in Full Mode says so instead of being called invalid.**
  Full Mode's keys exist only in the QR, so a pairing built from the beacon
  alone was rejected with *"That's not a Relay code"* — in front of a code that
  was entirely correct. New `ERR_FULL_MODE_NEEDS_QR` says to scan the QR.

### Fixed — knowing which build you have

- **The app reports its real version.** Nothing in the .NET build ever stamped
  one, so the diagnostic report — the only place a Windows user ever sees a
  version — said `1.0.0` from v1.0.0 through v1.7.0, while Add/Remove Programs
  and the installer filename both said the truth. Every field report named a
  version that did not exist. The tag is now stamped into the assembly, the
  release job fails if the stamp did not land, and both apps show their version
  in **Advanced**, where a user can read it out.
- **One publishing path.** `android-release.yml` and `windows-release.yml` are
  deleted. The Android one never built the Full Mode library and never passed
  `-PrelayRequireWg`, so it could publish a signed release of an app offering a
  mode that could not start, and it emitted no universal APK; both created
  releases under non-semver tags that GitHub could promote to *Latest*, which
  breaks every `releases/latest/download/…` link in the README at once. This is
  the mechanism behind the report that the universal and arm64 APKs "have
  different code": they were built from different releases and nothing on either
  screen could say so. A tag that is not `v*.*.*` now releases nothing.
- **A tag runs the tests before it ships.** `ci.yml` triggers on branches and
  pull requests, so a tag push matched none of its filters and published without
  a single test having run on that commit. Both release jobs now run their unit
  suites first.
- **The phone only shows two digits when two digits can be found.** The short
  code carries no address; it works only if a PC can hear the phone. On a network
  where neither broadcast nor probe-answer is possible it was still displayed,
  so the PC searched for it forever — and the escape hatch on the PC ("my phone
  shows a longer code") led to a code the phone had never printed. The phone now
  checks, and falls back to the eight-character code, which needs no discovery.
- `repo-maintenance.yml`'s "keep only the newest release" switch is restricted to
  `v*` tags and orders by version rather than by creation date. As written it
  could have kept a stray non-semver release and deleted the one the README
  points at.

### Added

- **Full Mode works on Android and can be switched on.** The phone runs a
  userspace WireGuard endpoint that carries the PC's TCP *and* UDP (ADR-0008).
  Three separate things had to be fixed before it could work at all, and none of
  them had a test:
  - the forwarder library was never put into the APK, so the mode was offered by
    a build that did not contain it;
  - the configuration the app assembled was `wg-quick` INI, while wireguard-go's
    IPC only reads flat hex — every attempt failed as "rejected configuration";
  - the phone routed its peer at `10.7.0.2` while the client and the endpoint
    both use `10.13.37.2`, which would have given a tunnel that handshakes and
    then carries nothing.
  The exact configuration string now lives in `/shared/test-vectors.json`,
  asserted by the Android suite and applied to a real device by the Go suite,
  and the endpoint's own test suite is cross-compiled for Android and run on an
  emulator.
- Full Mode reports its connected peer, so the phone shows **Connected** and
  holds the transfer wake lock while a laptop is actually using the tunnel,
  instead of sitting on "waiting for a PC" through a whole download.
- `scripts/build-wg-aar.sh` builds the forwarder library; CI, the release
  workflow and a developer's machine all use it.

- **A device lab that GitHub provisions itself** (`.github/workflows/e2e.yml`).
  Every pull request now runs the real APK on a real Android emulator (API 30
  and 34), drives the golden journey through the real UI, and relays real HTTP
  traffic through the real SOCKS5 server. A third job runs the Windows client's
  own code against a *live phone* over `adb`, so the two platforms' shipping
  implementations are tested against each other rather than against a fixture. A
  fourth installs, launches and uninstalls the real Windows installer, checking
  the system proxy registry after every stage. Screenshots, the issued pairing
  payload and `logcat` are uploaded from every run.
- `Socks5ServerTest`: 18 protocol-level tests against the real SOCKS5 server
  over real loopback sockets, running on every PR.
- `SECURITY.md`, including an honest threat model for the unauthenticated
  proxy on a shared network.
- Static analysis and dependency review on every PR
  (`.github/workflows/security.yml`), plus Dependabot.
- Issue and pull-request templates.

### Fixed

- **The two apps asked for different codes.** The phone shows a two-digit
  number; the Windows code box was captioned "the 8-character code shown under
  the QR", placeholdered `XXXX-XXXX` and accepted nine characters. The
  two-digit path existed and worked — nothing in the interface pointed at it,
  so holding both screens read as "these two apps do not go together". The box
  is now two characters wide, and the long code moved behind a link named for
  what the user would be looking at ("my phone shows a longer code") rather
  than for its length.
- **Six user-facing strings did not exist**, so the app spoke to people in
  identifiers: someone who typed a code no phone was answering was told
  `CodeNoDevice`, and the error underneath said `ErrCodeNotFound`. They had
  been added to a pair of `.resw` files that nothing reads. Those files are
  deleted — `Strings.cs` is the only store — and a test now derives every key
  the app asks for from the sources and fails if either language is missing
  one.
- **A PC with a default firewall could not find the phone at all.** The
  listener is an unelevated app and Relay's installer is per-user, so Windows
  drops the phone's beacons before Relay sees them: the phone displays a code
  and the PC insists no phone is showing it. The PC now sends a probe and the
  phone answers unicast, so the PC's own outbound state entry opens the return
  path (`/shared/pairing-beacon.md` → The probe). Asserted from both sides
  against `/shared/test-vectors.json`, including on a real device.
- **The phone contradicted itself after the hotspot changed address.**
  Re-advertising dropped the two-digit code, so the screen fell back to the
  eight-character one, and the beacon kept announcing the old address forever —
  a PC that found the code connected to an IP that no longer answered.
- **Full Mode's native library would not have loaded on Android 15's 16 KB-page
  devices.** gomobile aligns for 4 KB pages by default and every emulator image
  uses 4 KB pages, so the app would have installed, offered the mode, and died
  the moment anyone on a new phone turned it on — with nothing in CI to notice.
  The library is now linked with `max-page-size=16384` and the build checks the
  ELF headers rather than trusting the flag.
- The APK no longer carries `com.wireguard.android`'s `GoBackend` natives: a
  second, complete copy of wireguard-go for running a *client* tunnel, which
  this app never constructs. 3.5 MB per ABI, 14 MB off the universal APK.
- **"Stop sharing" did not stop the traffic.** Closing the listening socket and
  cancelling the coroutine scope cannot interrupt a blocking read; only closing
  the socket can. The notification and wake lock went away while the laptop kept
  browsing through the phone.
- **The phone fell back to "waiting for a device" mid-download.** A connection
  that aborted during the handshake, or whose CONNECT failed, decremented the
  per-IP client counter it had never incremented — and a browser produces those
  routinely from the same IP as its live tunnel. The transfer wake lock was
  released with the tunnel still open.
- **Full Mode was selectable but could never start**, so choosing it always
  ended in "Couldn't start Full Mode". It is now shown as not available in this
  build, and a Full setting saved by an earlier version falls back to Fast.
- **The pairing card re-faded and the QR was re-encoded once a second** for the
  whole session, because the state crossfade was keyed on a value carrying live
  byte counters. QR encoding also moved off the main thread.
- **An undismissible notification after any error.** Error paths set the state
  and returned without stopping the foreground service, so the ongoing
  notification survived dismissing the error in the app.
- **UI freeze and ANR risk when starting.** Interface enumeration and up to four
  socket binds ran on the main thread.
- **Content drawn under the system bars** — edge-to-edge was enabled with no
  insets handling.
- **Windows: a lost connection could silently strand the system proxy.** If the
  rollback threw after the reconnect budget was exhausted, the exception
  vanished as an unobserved task fault: the proxy stayed applied, the phone was
  gone, and the UI still said "Connected".
- **Windows: signing out or shutting down while connected left a dead proxy**
  with nothing to undo it. Relay now registers a one-shot recovery entry for
  exactly as long as a session is applied, so the next sign-in repairs it.
- **Windows: uninstalling could delete the proxy backup after failing to restore
  it**, turning a recoverable problem into a permanently broken machine. The
  backup now survives uninstall; only the disposable log is removed.
- **Windows: quitting from the tray after a failed rollback exited silently**,
  leaving the proxy applied and no app to fix it.
- **Windows: a crash-recovery failure at startup could brick every launch**, and
  a flaky VPN or virtual adapter could crash the app on Connect.
- **Windows: the camera preview could crash the app mid-scan** and leaked an
  unmanaged bitmap per dropped frame.
- A leaked file descriptor per failed port bind on Android.

### Changed

- The Windows pairing screen lists the phones announcing themselves right now,
  each with the code it is showing, so the two screens can be checked against
  one another and a single visible phone needs no typing at all. A code typed
  before the phone's first beacon arrives now connects when it lands, instead
  of leaving "no phone has that code" on screen.

- Mode segments are proper radio controls with 48 dp targets.
- `docs/testing.md` describes the automated lab, and states what it cannot
  reach — physical camera scanning, WinUI control automation, Windows sleep — as
  **BLOCKED — infrastructure** rather than omitting it.

---

Earlier history predates this file; see the
[releases](https://github.com/Mahdi-mortazavi/relay/releases) and the commit log.
