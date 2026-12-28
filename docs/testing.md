# Testing

Three rungs, all provisioned by GitHub. Nothing here needs a maintainer's
hardware, an emulator started by hand, or a device plugged into anything.

One thing this arrangement structurally cannot reach: the emulator and the
Windows runner are two machines in two jobs, so **the two apps have never once
found each other over a real network**. A phone plugged into a laptop closes
that gap — [`local-device-testing.md`](local-device-testing.md) is the runbook,
and it lists exactly which six checks are worth doing there and which are
already covered here.

| Rung | Where | What it proves | Workflow |
|---|---|---|---|
| Unit | `ubuntu-latest` + `windows-latest` | Pure logic, and the SOCKS5 protocol over real loopback sockets | `ci.yml` |
| Device | Android emulator, provisioned per run | The real APK on a real Android image: the golden journey, the foreground service, real relayed traffic | `e2e.yml` |
| Cross-platform | Emulator + the Windows client's own code | The two platforms' shipping code talking to each other over `adb` | `e2e.yml` |
| Windows app | `windows-latest` | The real installer: install → launch → restore → uninstall | `e2e.yml` |
| Windows sessions | `windows-latest` | The published app connecting to the phone's own endpoint, carrying traffic and letting go of the machine | `e2e.yml` |
| Install matrix | Emulators, Android 11 → 16 | That the *published* APK installs, on the Android versions people run, including over a previous release | `install-matrix.yml` |

## Rung 1 — unit tests (`ci.yml`)

- **Core logic:** QR payload encode/decode/validation (against [`/shared/test-vectors.json`](../shared/test-vectors.json)), connection state-machine transitions (against [`/shared/connection-states.json`](../shared/connection-states.json)), typed code, reconnect policy, and proxy snapshot/rollback with a mocked OS layer.
- **The SOCKS5 server itself** (`Socks5ServerTest`) is tested over real loopback sockets — real greetings, real CONNECTs, real byte relaying, real malformed input. Not a mock in sight; it is simply fast enough to run on every PR.
- Android tests run via Gradle on `ubuntu-latest`; Windows tests via `dotnet test` on `windows-latest`. Both are required checks on every PR.
- Coverage target: meaningful coverage of core logic; no vanity percentage on UI glue.

## Rung 2 — the device lab (`e2e.yml` → `android-device`)

GitHub creates the AVD, boots it, installs the real debug APK and drives the
real UI. Two API levels, chosen because Relay behaves differently on them
rather than for matrix size: **30** (no runtime notification permission, no
typed foreground services) and **34** (both).

`GoldenJourneyTest` is the canonical journey, asserted end to end:

1. the app opens on the idle screen,
2. **Start Sharing** is tapped the way a user taps it,
3. the phone reaches `Advertising` and renders a real QR,
4. a client connects **to the advertised address** — which also proves
   `LocalAddress` chose an address that is actually bound and reachable,
5. a real HTTP request is relayed through the real SOCKS5 server,
6. the phone reports the connected device,
7. **Stop** tears down the listener *and the live tunnel*, verified by the
   client's socket reaching EOF and the port refusing new connections.

Alongside it: a port-collision failure injection (the preferred port is
occupied; the phone must fall back and still work) and a UI-follows-service
check.

`vpn-reply-path.sh` runs first, on both levels. The test APK contains a real
`VpnService`; the host plays the PC, and the script checks for each kind of VPN
whether the PC's packet reaches Relay's UID and which way the answer leaves. Its
results are in [`vpn-compat.md`](vpn-compat.md) → "What Android does with a
PC's packet".

`shizuku-e2e.sh` comes next, under the same VPN, and runs Relay itself. It starts
Shizuku's real server with adb, then Shevery's, and plays the PC from the host:
probe, pair, handshake, and one packet out through the VPN and back. Each VPN
round with Shizuku runs without the LAN helper first, and there the PC has to fail. One round
kills the helper and requires Relay's own ports back. `LanHelperSessionTest`
holds the phone's half, and the script fails if it does not pass.

The same script then does the USB cable, under the full tunnel and under lockdown. In
one session the PC is turned away on the network and gets in over `adb forward`, with
`AdbCable` and `PairingClient` as the Windows app runs them (`CableTests`). A second
test reports the battery unplugged and requires both loopback ports to close, then to
come back. Both are required by name. `TestTheTunnelRunsOverTheCableBridge` does the
Windows half of the tunnel on a real adapter.

`own-helper-e2e.sh` runs on two emulators of its own, with no Shizuku. The Windows app's
code (`HelperTests`) asks the phone and starts Relay's own helper (ADR-0017); the PC then
goes in over the network, under the full tunnel and under lockdown. The rest is about
what can go wrong: the adb server stopped, the helper killed, the VPN gone, another app
that touches the port, calls the provider or holds the helper's binder, the helper turned
off, Relay force-stopped and updated. The universal APK job starts it in the minified build.

`phone-start-e2e.sh` runs on two more, and starts the same helper with no PC (ADR-0018).
`phone-ui.py` is the person: it taps Relay's button and Android's own switches, reads the
code from Android's pairing screen and types it in Relay's notification, a wrong one first.
Then wireless debugging and Wi-Fi go off, and a PC has to get through the full tunnel. It
starts the helper again under lockdown with no code, after a real restart of the phone,
and once with a key that Android was told to forget. It runs on the
Google Play images, because the others let any adb key in, and it fails if adbd's log says
a key went unchecked. `/wg/internal/localadb` has the
protocol's own tests, in which Google's `adb` pairs with this code.

Every run uploads an artifact with a screenshot of each state, the exact
pairing payload the app issued, a journal of what the test did, and `logcat`.

`windows-screens` photographs the Windows app the same way: every screen in English and Persian,
at 100, 150 and 200% text size, the middle one with animation effects off. It runs a copy built with
`RelayScreens=true` that puts its own window into each state (`MainWindow.Screens.cs`), so it says how
the screens look and nothing about connecting. `report.txt` beside the pictures fails the job for cut
text, a control with no name, a target under 44, a screen that scrolls while the window could be taller,
Estedad not loaded, a page that does not take the focus, a language change that touches the connection,
and an option that does not come back as it was stored. **Whether it looks right is still for a
person to say, from the pictures.**

Two notes on how the lab is wired, both of which cost a debugging round:

- The APK is built with `-PrelayTestAbis=true`, which adds an **x86_64** split.
  Releases still ship arm64-v8a only; without the extra split `installDebug`
  fails outright on an AOSP emulator image, which has no ARM translation.
- Evidence is written to the app's **internal** files directory and retrieved
  with `run-as`. Scoped storage hides `/sdcard/Android/data/<pkg>` from the
  shell user on API 30+, so `adb pull` returns nothing and the artifact arrives
  empty with no error.

## Rung 3 — the cross-platform leg (`e2e.yml` → `cross-platform`)

The only test where both platforms' real code meets. The device holds a live
session open (`CrossPlatformSessionTest`) while the host runs
`windows/Relay.E2E.Tests` — built from the shipping `Relay.Core` the Windows
app uses — against it through an `adb forward` tunnel:

- the Windows decoder reads the phone's **actual** QR string, so a drift
  between the two implementations fails CI instead of a user;
- both platforms must agree on when the typed code exists at all;
- the shipping Windows client completes the **pairing exchange** against the
  shipping phone: it asks, the phone's gate is answered, and the configuration
  that comes back is compared field-for-field against the one in the QR. Both
  sides are already asserted against `/shared/test-vectors.json` separately,
  which catches one platform drifting from the contract; only this catches the
  contract being wrong, or both sides reading it the same wrong way;
- a version the phone does not speak is answered rather than dropped, and the
  answer carries no key material.

No production code is modified to make this testable: the rendezvous is two
marker files, and the app under test is the same APK a user would install.

## Rung 4 — the Windows app (`e2e.yml` → `windows-app`)

Exercises the artifact a stranger downloads, on a machine that has never seen
Relay: silent install, installed-layout checks (including `resources.pri`,
whose absence once made the window fail to load), launch and survive, the
`--restore-proxy` entry point the uninstaller depends on, then silent
uninstall with nothing left behind.

Every step reads the real `HKCU` proxy values back and asserts they are
identical to the pre-install snapshot. Relay's most dangerous failure is
leaving a dead SOCKS proxy behind, which breaks every app on the machine, so
that assertion is made after install, while idle, after `--restore-proxy`, and
after uninstall.

### Whole sessions (`e2e.yml` → `windows-sessions`)

2.13.0 passed everything above and could not start one connection: the app was
launched, the tunnel client was tested, and nothing had run the two together.
`WindowsAppSessionTests` does. It drives the **published** app's own
`AppController` with the settings a new user has, so the default route and the
leak filters are on, through pairing, traffic both ways, names, counters,
disconnect, reconnect, cancel, a phone that dies and comes back, both kill
switches, a closed local network and the settings 2.12 leaves. Each test ends by
checking that no process, adapter, route or filter of Relay's is left and that
the machine has its own internet again.

The phone is [`wg/cmd/labphone`](../wg/cmd/labphone/main.go): the endpoint the
phone ships, on a second adapter with a network stack of its own, because Windows
treats a machine's own addresses as loopback and would let them past the filters.
What it forwards goes to an internet made in the same program. So this does not
show the phone's sockets, its radio or a real network, and the runner is elevated,
so the elevation prompt answers itself. "The next launch" is a second controller in
the same process, over the same files and registry; no app is killed and started.

### Honest limits of the automated lab

| Not covered | Why | Status |
|---|---|---|
| USB tethering end to end: the cable carrying the tunnel, and the laptop choosing the cable address over the Wi-Fi one when both are live | An emulator has no USB host on the other end, and the two ends of a cable are two machines. The ranking and the per-link payload are unit-tested on both sides against `beaconPaths` in `/shared/test-vectors.json`; the cable itself is not | **BLOCKED — infrastructure.** Runbook: `docs/local-device-testing.md` → The cable check |
| Physical camera scanning a QR off a real screen | No camera on either runner; `-camera-back none` | **BLOCKED — infrastructure** |
| The WinUI window's own controls (clicking Connect, reading the popover) | No reliable UI automation for unpackaged WinUI 3 on a GitHub runner | **BLOCKED — infrastructure** |
| The elevation prompt in front of the tunnel client | `windows-sessions` starts the client the way the app does, on a runner that is already elevated, so Windows shows no prompt | **BLOCKED — infrastructure** |
| Real Wi-Fi/hotspot radio behaviour, screen-off survival, battery | Emulated networking only | **Manual matrix below** |
| Windows sleep/resume | Not available on a hosted runner | **BLOCKED — infrastructure** |
| Play Protect blocking a sideloaded install | Emulator images carry no Play Store | **BLOCKED — infrastructure** |
| A native arm64 device | GitHub's arm64 runners expose no `/dev/kvm`; arm64 coverage is binary translation on x86_64 | **BLOCKED — infrastructure** |
| **That forwarding through a VPN's local proxy carries real traffic** (`upstream.go`, ADR-0010, shipped 2.8.6) | The Go suite drives CONNECT, UDP ASSOCIATE, datagram framing and every refusal against a fake SOCKS5 server, so the protocol is covered. A real VPN client's port is not something CI has | **VERIFIED on hardware, 2026-09-16.** Measurements below: [Forwarding through a VPN's own proxy](#forwarding-through-a-vpns-own-proxy--proved-on-hardware-2026-09-16) |
| **That the accent change actually renders** (`#45D6B8` → `#4ADFBF`, 2.8.5) | CI builds and tests both clients but nobody looks at the result | **VERIFIED on hardware, 2026-09-16.** Sampled off `adb shell screencap` of an SM-A307FN running 2.8.6, not inferred from the passing tests: the status dot is **`#4ADFBF`** in dark (164 of 169 pixels exact, the rest antialiasing) and **`#0F7A63`** in light — the AA-corrected light value in `Theme.kt`, matching both themes as written. No trace of `#45D6B8` |
| **That the stale-build gate works on a phone** (`scripts/device-verify.sh`, 2026-09-21) | Verified without a device: it parses, exits 1 with nothing attached, exits 1 on a missing file, refuses when two devices are present, and its hash comparison separates identical from one-byte-different input | **PARTIALLY VERIFIED.** The half that needs hardware is untested: whether `adb shell sha256sum $(pm path io.relay.app)` returns a hash on a real phone, and whether the mismatch branch exits 2. One run settles both: `scripts/device-verify.sh <the apk you installed>`, then again against a *different* APK, which must exit 2 |
| **That Relay really does stand down when a repository installed it** (`InstallSource`, 2.9.0) | The JVM suite covers the decision — sideload, each listed repository client, and the fail-safe direction for an installer nobody listed. What it cannot cover is the platform call: whether `getInstallSourceInfo` returns what this expects on a real device, and therefore whether the check is actually skipped | **UNVERIFIED — and it is asserted to a third party.** The IzzyOnDroid request in [`docs/store/`](store/izzyondroid-request.md) tells them the copy they serve never fetches a binary. One command settles it, and it does not need F-Droid installed: `adb install -i org.fdroid.fdroid -r Relay-android-arm64-v8a.apk`, launch, and the activity log must read `Updates are the installer's job, not ours installer=org.fdroid.fdroid`. Reinstall without `-i` afterwards and the update banner must come back |
| **That the proxy scan finds a real VPN's port on a real phone** (`ProxyScan`, 2.8.8) | The JVM suite drives the probe against fake servers over real loopback sockets — granted, refused, auth-demanding, accepts-and-never-answers, nothing listening — so the protocol and the refusals are covered. What CI has no copy of is a phone with a VPN client on it | **PARTIALLY VERIFIED.** The exact byte sequence `ProxyScan` sends was mirrored in Python and run against Oblivion's own port through `adb forward` on 2026-09-16: `1819` → granted, bound `127.0.0.1:33311`; `1820` → read timeout, correctly refused. **The Kotlin itself has not run on the phone**, so what is unproven is the app reaching loopback from its own UID and the line appearing under the field |
| **That the Shizuku helper gets a PC through on a real phone** (`net/lan`, ADR-0013) | Proved on the API 30 and 34 emulators with the real Shizuku and Shevery servers, a full-tunnel `VpnService`, and lockdown. The tethered link there is a virtual pair, permission was given with `pm grant`, and the server was started by adb | **PARTIALLY VERIFIED.** One tester's phone, a Galaxy A73 on 2.14.0-beta.2 with strict VPN apps: it worked. Android version and VPN names were not given. Still open: Needs a phone with a real VPN app: over Wi-Fi, its own hotspot and USB tethering; Shizuku started by wireless debugging; the permission asked for from Relay's own switch; and other Android versions and makers |
| **That Relay's own helper works on a real phone, and outlives the cable** (ADR-0017) | Proved on the API 30 and 34 emulators: started by the Windows app's own code through the real adb server, under a full-tunnel `VpnService` and lockdown, and still there after that server was stopped | **DOES NOT OUTLIVE IT on a Galaxy A73**: pulling out the cable cut the PC off there, on 2.14.0-beta.4. Keeping it (ADR-0020) has run on an emulator only. An emulator has no USB. Restarting adbd ends the helper, and a phone in file transfer mode may do that when the cable comes out. Needs a phone with a real VPN app: unplug in both "No data transfer" and "File transfer" mode, then lock the screen for an hour, then connect again |
| **That the helper can be started on a real phone without a PC** (`HelperSetupService`, ADR-0018) | Proved on the API 30 and 34 emulators with Android's own Settings, under a full-tunnel `VpnService` and lockdown, and after a restart | **PARTIALLY VERIFIED.** One tester's phone, a Galaxy A73 on 2.14.0-beta.2 with strict VPN apps: it worked. Android version and VPN names were not given. Still open: Needs a phone on real Wi-Fi with a real VPN app. The makers' own Settings may name or place the switches differently, or stop the helper when wireless debugging goes off; Android 12, 13 and 15 to 17 were not run; and nobody who had not seen it before has followed the steps |
| **That the USB cable gets a PC through on a real phone** (`AdbCable`, ADR-0014) | Proved in two halves: the phone's on the API 30 and 34 emulators over the real adb server, under a full-tunnel `VpnService` and lockdown; the PC's on a Windows runner with a real adapter. No run had both, and an emulator has no USB | **NOT TESTED.** Needs a phone with USB debugging on, a data cable and the Windows app: the button; the automatic turn to the cable with a strict VPN on, including the second Windows prompt; pulling the cable and plugging it back in; a PC port the phone reports as a charger; Windows without adb installed |
| **DNS over HTTPS, port forwards, traffic caps and the ping relay** (ADR-0015) | The Go suite runs each through a real tunnel on loopback, except that no test measures a speed cap | **NOT TESTED** on a phone |
| **Wi-Fi Direct** (`WifiDirectLink`, ADR-0015) | Nothing. An emulator has no Wi-Fi Direct | **NOT TESTED.** Needs a phone: the button, the permission, joining from Windows with the passphrase, and the group being taken away |
| **IPv6 inside the tunnel** | The Go suite carries it over loopback. Neither runner has an IPv6 route, so IPv6 escaping around the tunnel is not measured | **NOT TESTED.** Needs a phone whose connection has IPv6 |
| **Several PCs at once** | The Go suite runs two peers, and the pairing suites check that each gets its own key and address | **NOT TESTED** with two real PCs |
| **A crash with "Keep kill switch across crashes" on** (ADR-0016) | `windows-sessions` kills the client and checks that the filters stay, and that Disconnect or the next launch removes them; the window, the prompt and a reboot are not run | **NOT TESTED** by hand |
| **That the pipe to the elevated client opens when another administrator answers the prompt** | The pipe's access list is tested; the prompt is not | **NOT TESTED** |
| **That `Settings.Secure.always_on_vpn_lockdown` survives the `@Readable` gate** (`VpnLockdown`, shipped 2.8.3) | Read successfully from Relay's own UID on a Samsung SM-A307FN, 2026-09-16: forcing the key to `1` put `blocked: "replies"` on the beacon within a second and `logcat -s RelayVpnLockdown` stayed empty, so nothing threw. **But that phone is Android 11 — API 30 — and the gate only exists from API 31.** The read was never actually gated, so the interesting half is untested | **PARTIALLY VERIFIED.** Needs one phone on Android 12+, ideally a second manufacturer. Checks 1, 2 below pass; 3 is the open one |

#### The four checks that would settle `VpnLockdown` (2.8.3)

`adb shell settings get secure always_on_vpn_lockdown` **does not answer this**:
the shell holds permissions an app does not, and the `@Readable` gate keys off the
*calling package's* `targetSdk`. It has to be read from inside Relay.

1. `adb shell settings put secure always_on_vpn_lockdown 1`, start sharing, and
   confirm the in-app log line says `lockdown=on`. `0` must give `lockdown=off`.
   Restore whatever the value was.
2. `adb logcat -s RelayVpnLockdown` stays **empty** across both — the class only
   logs when the read throws, so a line there means the key is closed on this ROM
   and the state is `unknown`.
3. The same on a second manufacturer's ROM (Samsung, Xiaomi). One phone proves
   one phone.
4. The banner and its button lay out in **both languages** — the Persian body is
   materially longer than the English and sits beside a button.

## Rung 5 — the install matrix (`install-matrix.yml`)

Every other rung installs an APK that CI has just built. A user installs a
different thing — the file on the release page — and the gap between those two
sentences is where "it works in CI" and "it installs on my phone" stop being
the same claim.

This rung downloads the published assets and installs them unmodified on
emulators running Android 11, 12, 14, 15 and 16, through both `adb install` and
the `pm install` path the on-device package installer uses. Where an install
succeeds it goes on to check that the platform selected a native ABI and that
the process survives launch, because an APK that installs and then dies on a
missing `.so` is still a broken download to the person holding the phone.

It also probes the upgrade path, which is what almost everyone actually does:
the previous release is installed first, then replaced by the new universal
build, and the app is started afterwards. That sequence makes the platform
reconcile signing keys, version codes and the native ABI it committed to on the
previous install — none of which a clean install exercises.

**Dormant since 1.8.0.** Every release before 1.8.0 was deleted from the
Releases page (they shipped defects that made the app look broken; leaving them
downloadable was worse than losing them), so there is no earlier release for the
probe to upgrade *from*. It now reports that and passes having tested only a
clean install. This wakes up on its own the moment 1.9.0 ships and 1.8.0 becomes
the previous release — but until then, the upgrade path is untested in CI, and
that is exactly the kind of green-but-proved-nothing result this document exists
to refuse to hide. The 1.7.0 → 1.8.0 upgrade was instead verified by hand, on a
real phone, before the release was cut.

`release.yml` starts it as its last step, once the release exists, and it also
runs monthly, since new Android versions change what sideloading accepts
without any change of ours to trigger a run.

It is started explicitly rather than subscribing to the `release` event,
because a release published with `GITHUB_TOKEN` raises no event — GitHub
suppresses it to stop workflows triggering one another. Subscribing looked
correct and ran for nothing.

Two limits worth stating plainly:

- **No native arm64 device.** GitHub's arm64 runners have no `/dev/kvm`
  (`Failed to open the device 'kvm'`), so an accelerated arm64 emulator is not
  available at any price. The `google_apis` x86_64 images translate arm64,
  which is what lets the upgrade probe install the previous arm64-only release,
  but that is translation and not the real instruction set.
- **No Play Protect.** The emulator images carry no Play Store, so the one
  cause of "App not installed" that cannot be reproduced here is the one Google
  applies on real phones. See
  [`install-troubleshooting.md`](install-troubleshooting.md).

## Manual test matrix (what the lab cannot reach)

Everything above runs on every PR. What follows is the residue that still needs
a human, a phone and a laptop.

There is no local dev loop: manual verification always uses an **installable artifact from a CI run or Release** (APK / Windows installer). Each phase adds its acceptance criteria here with a step-by-step check.

### Setup for the Phase 1 matrix

1. From the Phase 1 CI run (or a release), install the **arm64-v8a APK** on an Android phone and the **x64 installer** on a Windows laptop.
2. On the phone, turn on the Wi-Fi hotspot. Connect the laptop to that hotspot's Wi-Fi.
3. (Optional but representative) turn on any VPN app on the phone.

### Phase 1 acceptance

| AC | How to verify | Pass condition |
|---|---|---|
| **AC1.1** Time-to-connect < 30 s | Fresh install both sides. Start sharing on phone → Scan QR on laptop. Stopwatch from tapping **Start Sharing** to the laptop popup showing **Connected**. | ≤ 30 s, first attempt |
| **AC1.2** Screen-off survival 10 min | While connected and loading a page/stream on the laptop, turn the phone screen off. After 10 min, refresh on the laptop. | Data still flows; state still **Connected** (WakeLock + battery-exemption + foreground service) |
| **AC1.3** Symmetric disconnect < 5 s | (a) Tap **Stop** on phone → laptop shows disconnected within 5 s. (b) Repeat, this time **Disconnect** on laptop → phone returns to waiting within 5 s. | No silent half-open on either side |
| **AC1.4** Clean rollback | Before connecting, note Windows proxy state (Settings → Network → Proxy). Connect, then Disconnect. Re-check. | Proxy values identical to the pre-connect snapshot (the app also asserts this by read-back; failure surfaces `ERR_ROLLBACK_INCOMPLETE`) |
| **AC1.5** Core unit tests pass in CI | Open the Phase 1 CI run. | Both **Android** and **Windows** jobs green; QR/typed-code round-trips and state-machine tests included |
| **AC1.6** CI artifacts installable | From the CI run's artifacts (and the eventual Release), download and install both. | APK installs on arm64-v8a; Windows installer runs (SmartScreen "Run anyway" expected — unsigned) |

### Cross-checks worth doing

- **Two-digit path:** on the laptop choose **Enter the 2-digit code** and type the two digits the phone is showing. Same connect result as scanning. The phone should also appear by itself in the list under the box, with the same two digits next to its name — if the box shows nothing while the phone is plainly sharing, that is the discovery path failing, not a mistyped code.
- **Discovery through a default firewall (the one CI cannot prove):** the laptop's beacon listener is an unelevated app, and Windows blocks unsolicited inbound UDP to those by default, so the PC also probes and the phone answers unicast (`/shared/pairing-beacon.md` → The probe). Verify on a PC that has *never* been told to allow Relay through the firewall, and on a **Public** network profile: the phone must still appear. If it only appears after clicking Allow on a firewall prompt, the probe path is not working and every fresh install will look broken.
- **Address change mid-session:** while connected, drop and restore the hotspot so the phone comes back on a different IP. The two digits on the phone must not change, and the laptop must be able to reconnect with them.
- **Camera denied:** deny camera to desktop apps, tap **Scan QR** → the app shows the `ERR_CAMERA_DENIED` message pointing to manual entry, never a crash.
- **Phone not on hotspot:** try to connect with the laptop on a different network → `ERR_HOST_UNREACHABLE`, and the proxy is rolled back (re-check as in AC1.4).
- **Crash recovery:** connect, kill the Windows app from Task Manager, relaunch → the proxy is restored on start (unless you changed it meanwhile, in which case your change is kept).

## Phase 2 — Hardening & UX polish

### Automated (CI)

- `ReconnectPolicy` on both platforms is asserted equal to `/shared/test-vectors.json → reconnect` (schedule, attempt count, and the ~11 s bound) — this is the CI-verifiable half of **AC2.3**.
- Existing QR/typed-code/state-machine/proxy tests continue to gate every PR.

### AC2.2 — every surfaced error is actionable

Fully enumerated in [`errors.md`](errors.md): each code has a severity and exactly one next action, wired to EN/FA strings on both platforms. Verify by reading that table against the app strings; no raw exception text is ever shown.

### AC2.1 — no crash or stuck state across the manual matrix

Run each row from an installable CI artifact; **pass = the app shows a correct state or an actionable error, never a crash or a frozen/half-open state.**

| # | Scenario | Expected |
|---|---|---|
| M1 | Start sharing with hotspot **off** | Phone shows `HOTSPOT_OFF`; retry works after enabling it |
| M2 | Start sharing with **no VPN** active | `NO_VPN_ACTIVE` banner; sharing still works; banner dismissible |
| M3 | Occupy the SOCKS port with another app, then start | `PORT_IN_USE`, or automatic bind to a fallback/preferred port |
| M4 | Laptop scans a **non-Relay** QR | `ERR_QR_INVALID` locally; no system change |
| M5 | Laptop connects while **not on the hotspot** | `ERR_WRONG_NETWORK`; proxy untouched (verify by read-back) |
| M6 | Deny camera, then Scan QR | `ERR_CAMERA_DENIED` pointing to manual entry; no crash |
| M7 | Windows Firewall blocks the port | `ERR_FIREWALL_BLOCKED`; proxy rolled back |
| M8 | Toggle dark/light OS theme while the popup / app is open | Both apps re-theme; text stays legible over glass/acrylic |
| M9 | Open Settings on both; change the language on both and the theme on Android, view logs | Settings persist; logs are local-only and clearable |
| M10 | Kill either app mid-session | Android: service stops cleanly; Windows: proxy restored on next launch |

### Full Mode, phone → PC over real Wi-Fi — proved on hardware (2026-08-15)

The row above says the Windows client cannot be reached by CI, and that is still
true of CI. It has now been done by hand, on an SM-A307FN and a Windows 11
laptop on one Wi-Fi, with a full-tunnel VPN active on the phone:

```
phone   1 device connected · ↑ 11.8 MB ↓ 12.9 MB
adapter Relay · Up · 10.13.37.2/32
route   0.0.0.0/0 metric 0 on the Relay adapter
        Find-NetRoute 1.1.1.1 -> InterfaceAlias Relay
egress  167.233.126.217   (the laptop's own exit is 109.125.167.231)
```

The egress differing from the laptop's own is what makes it a proof rather than
an adapter that merely exists: the traffic left through the tunnel, through the
phone, and out of the phone's VPN. The UAC prompt was accepted by the
maintainer; that step still cannot be automated.

**Observed in passing, and worth knowing:** upgrading the APK killed the process
and `START_STICKY` restarted the service by itself — `Starting sharing` with no
one touching the phone — which minted fresh WireGuard keys and a fresh pairing
code. Any QR already scanned is silently dead at that moment. That is the
mechanism behind "Full Mode worked once and never again"; it is now surfaced as
`ERR_WG_NO_HANDSHAKE` rather than reported as a successful connection.

### Forwarding through a VPN's own proxy — proved on hardware (2026-09-16)

ADR-0010 shipped in 2.8.6 with the protocol tested against a fake SOCKS5 server
and the one thing that mattered untested: whether a **real** VPN client grants
UDP ASSOCIATE, what it does under load, and whether the PC's public address
actually becomes the VPN's exit. All three were measured on an SM-A307FN
(Android 11) cabled to a Windows 11 laptop, with Oblivion — `org.bepass.oblivion`,
Cloudflare WARP — full-tunnelling the phone and Relay excluded from it.

**The phone's arrangement, measured rather than assumed:**

```
ip route get 1.1.1.1        uid 10698 -> dev wlan0  via 192.168.1.1  (Relay, excluded)
ip route get 192.168.163.44 uid 10698 -> dev rndis0 src 192.168.163.131
ip route get 1.1.1.1        uid 10103 -> dev tun0   src 198.18.0.1   (anything else)
```

**The VPN's proxy, probed directly** over `adb forward` so the client answering
is the real one:

```
127.0.0.1:1819  SOCKS5, no authentication
                CONNECT        -> OK, exit 104.28.214.161 (warp=on)
                UDP ASSOCIATE  -> GRANTED, relay at 127.0.0.1:42113
127.0.0.1:1820  never answered a SOCKS5 greeting — not every listening port is one
```

`adb forward` carries TCP only, so the datagram half could not be sent from the
laptop; the grant was read off the control connection, and the datagram path is
proved by the DNS lookups below instead.

**The A/B that settles it.** Same phone, same VPN running, same cable, minutes
apart. The only thing changed is **Settings → Expert → "Always use this proxy"**
(called "Send the PC's traffic through a proxy" when this was measured):

| Relay's proxy setting | the laptop's public address | `warp` | `loc` |
|---|---|---|---|
| empty | `109.125.167.170` | **off** | IR |
| `127.0.0.1:1819` | `104.28.192.178` | **on** | AZ |

**The second row is the proof. The first row is not, and was published as though
it were.** Corrected on 2026-09-16, a few hours later, by measuring with no
tunnel up at all:

```
laptop, no tunnel, cloudflare/cdn-cgi/trace  ->  109.125.167.170
laptop, no tunnel, api.ipify.org             ->  31.171.100.141
```

The same egress, reported as two different addresses by two services — so
`31.171.101.58`, which the first version of this section offered as "the
laptop's own exit", came from `api.ipify.org` while both table rows came from
Cloudflare. Comparing them was comparing two things that were never comparable,
and the phone was on the same home Wi-Fi as the laptop, so an excluded Relay's
egress and the laptop's own egress are **the same connection and the same public
address**. The empty row is true and tells you nothing: it cannot distinguish
"through the phone" from "not through the tunnel".

What the table does establish is the claim the feature makes. `104.28.192.178`
with `warp=on` is a Cloudflare WARP egress, and the laptop cannot produce one on
its own — it appears only with the proxy set, and it is gone when the proxy is
cleared. Set gives the phone's **VPN**, which no release before 2.8.6 could do.

The lesson is cheap and worth keeping: **read both sides of an A/B off the same
service.** Two "what is my IP" endpoints do not have to agree, and here they did
not.

**Under load, and carrying UDP:**

```
10,000,000 bytes  at 1,570,724 B/s   (speed.cloudflare.com, through tunnel + proxy)
tunnel latency    4–6 ms             (USB, reported by the Windows client)
UDP DNS           1.1.1.1 and 8.8.8.8 both answered through the tunnel
```

The DNS lookups are the point of the hand-written client: `golang.org/x/net/proxy`
speaks only TCP, and this is the traffic a TCP-only proxy mode would have
dropped in silence.

**Observed in passing, not yet explained.** On the last of four reconnects the
phone raised `PC_GOT_NO_REPLY` at its 20-second mark (`HandshakeWatch.GRACE_MS`)
and the Windows client went on to complete the handshake anyway; the banner
cleared itself as soon as it did. So the phone's grace window can be shorter than
the Windows client's willingness to retry, and someone watching the phone sees
"Your PC is not getting an answer" over a connection that then works. Seen once,
self-corrected, timing not captured.

### The automatic route and the kill switch — awaiting hardware (2.10.0)

What CI proves: the Go suite re-points a live tunnel at a proxy and back and
checks a malformed address leaves the route alone; the Kotlin suite pins the
route table and its hysteresis (`RouteChoiceTest`); the Windows suite pins the
kill-switch flag and the PEER-LOST / PEER-BACK lines (`WgTunnelSessionTests`)
and the update retry on connect (`UpdateServiceTests`).

What only a phone and a laptop can show, and has not yet been run:

1. Relay excluded from a full-tunnel VPN that exposes a SOCKS5 port: the log
   says `Route chosen via=127.0.0.1:<port> why=VPN_PROXY` and the laptop's
   public address is the VPN's exit.
2. The same VPN app closed mid-download: within about twenty seconds,
   `Route switched via=phone why=NO_PROXY`, and the tunnel itself never drops.
3. A VPN app in proxy-only mode with no system VPN: the PC pairs first time and
   gets the VPN's exit.
4. Kill switch on, phone's Wi-Fi turned off for four minutes: the laptop shows
   Reconnecting and nothing loads; Wi-Fi back on, the same session resumes
   with nothing pressed.

### The 2.11 interface pass — awaiting hardware

What CI proves: `DesignTokensTest` (every Compose colour equals its token, every
text colour clears 4.5:1 on its worst ground), the PC's name reaching the
approval prompt (`PairingServerTest`, `ClientGateTest`), Windows units staying
in `Strings.cs` and figures staying Latin under `fa-IR` (`StringsCoverageTests`,
`TunnelStatsTests`). The existing device journeys still pass through the new
connected and error panels.

What only a person with the devices can say, and has not yet been checked:

1. TalkBack and Narrator announce Starting → Waiting → Connected → Problem,
   once each, without repeating every second.
2. The approval dialog and notification read "MAHDI-LAPTOP (192.168.1.23)…" in
   the right order in Persian.
3. Android at 200% font size on a 360dp phone: banners, the connected rates and
   the error buttons wrap rather than clip.
4. Windows at 200% *Text size*: buttons grow instead of clipping, and the
   switches in Settings stand under their names.
5. Windows: Tab to Dismiss on an error and press Enter — it dismisses.
6. Windows: an error after a code pairing, then Try Again — it re-pairs the
   same phone without retyping.
7. Android with *Remove animations* on: no pulsing dot or "Starting…".

### Trusted computers ("Always allow") — awaiting hardware (ADR-0012)

What is proved, and where: the proof itself (`shared/test-vectors.json` →
`trustedComputers`, asserted by Android's `TrustProofTest` and Windows'
`TrustedComputerTest`, and cross-checked with `openssl` when the vectors were
made); the phone's list (`TrustedDevicesTest`: persistence, the bound of 16, a
damaged store trusting nobody); the gate (`ClientGateTrustTest`: nothing is
remembered unless the person asked, a denial is never remembered, an unproven
key cannot be remembered); and the whole exchange over real loopback sockets
(`PairingServerTrustTest`: a trusted computer is not asked, an unknown one is
challenged and offered Always allow, a wrong, missing or replayed proof is asked
like anyone else, a copied name earns nothing). Windows asserts its side of the
conversation against a scripted phone (`TrustedComputerTest`).

What only the two devices can say, and has not yet been checked:

1. The prompt on a real phone shows **Always allow** for the Windows app and not
   for a PC that sent no key (an older Relay build).
2. After Always allow, stopping and restarting sharing, then connecting from the
   same PC: no prompt, and connected.
3. Settings → Privacy and protection → Trusted PCs lists the PC with a fingerprint, and Remove makes
   the next connection ask again. Two PCs with the same name are told apart.
4. The Always allow button, the list and the hint read correctly in Persian and
   at 200% font size.
5. A Windows install with the key file deleted (`%LOCALAPPDATA%\Relay\device-identity.p8`)
   is asked again, and the old entry is still on the phone until removed.
6. An older phone (a build without this feature) still pairs with the new
   Windows app, with the prompt it always had.

### An unanswered UAC prompt is indistinguishable from a hang — 2026-09-16

Worth writing down because it cost a diagnosis twice in one day, and because it
reads as a broken connection from both ends at once.

`WgTunnelSession.Connect` starts the tunnel process through ShellExecute with
`Verb = "runas"`, which **blocks until the person answers the prompt** — there is
no timeout on that call, and none can easily be added, since abandoning the wait
would leave an orphaned prompt that can still elevate. Meanwhile:

- the PC sits on **Preparing** with its busy line showing, and no adapter exists;
- the phone has already sent the configuration, so twenty seconds later it raises
  `PC_GOT_NO_REPLY` — *"no reply ever left this phone"* — which is a guess, and
  in this case the wrong one. Nothing left the **PC**;
- the prompt itself is on the secure desktop, behind whatever window is in
  front, and neither app can see or mention it.

The tell is cheap and unambiguous:

```
Get-Process consent -ErrorAction SilentlyContinue
```

`consent.exe` runs only for UAC. Two of them were waiting, one per connect
attempt.

Two things were changed rather than reasoned about. `BusyDetail` now names the
prompt instead of claiming Relay is *"applying your proxy settings"* — which it
has not done since ADR-0009 removed Fast Mode, so the one screen someone stares
at while nothing happens was describing a thing the app does not do. And this
section exists so the next occurrence is a lookup rather than a diagnosis.

**Still open:** the phone's `PC_GOT_NO_REPLY` text states as fact something it
cannot know. It can prove its own reply path leaves by the link — it logs
`verdict=leaves-by-the-link` while saying replies are not leaving — and it
cannot see the PC at all. Rewording it is a copy decision, not a bug fix, and it
is not being done by guesswork here.

### The probe cannot be answered from inside the phone's VPN — undecided

Measured on an SM-A307FN (Android 11) sharing a Wi-Fi the laptop was also on,
with a full-tunnel VPN active on the phone — Relay's normal case:

```
ip route get 192.168.1.13 uid 10201   -> dev tun0  src 26.26.26.1    (Relay)
ip route get 192.168.1.13 uid 10601   -> dev wlan0 src 192.168.1.14  (outside the VPN)
ip route get 192.168.1.255 uid 10201  -> dev wlan0                   (broadcast escapes)

probe, VPN up   -> no answer
probe, VPN down -> {"v":1,"code":"72","mode":"wireguard",...}
```

The broadcast beacon arrives; the unicast answer does not. `Network.bindSocket`
to the Wi-Fi network was tried on hardware and fails with `EPERM` — an app
inside a VPN may not bind outside it. See
[`/shared/pairing-beacon.md`](../shared/pairing-beacon.md) → "The answer cannot
always be sent" for the full table of what was tried.

**What this costs:** a fresh Windows install has no firewall rule for Relay, so
it depends on the probe. Against a phone with a full-tunnel VPN it will never
find that phone, while the phone displays two digits. The QR and the
eight-character code still work.

**Undecided, and deliberately not fixed by guesswork.** The phone can detect the
condition, but it cannot tell whether the PC in front of it needs the probe or
can hear broadcasts, so always falling back to the eight-character code would
regress every PC that can. The options — surface a warning, always offer the
long code alongside the two digits, or have the PC say what to do when probes go
unanswered — are a UX decision, not a bug fix.

**Also unmeasured:** the same test with the phone as its own hotspot, and any
phone whose VPN is split-tunnel or excludes Relay.

### Discovery through a firewall nobody configured

The check in [`local-device-testing.md`](local-device-testing.md) — "the one that
matters most" — requires a PC that has **never** been told to allow Relay
through. It could not be run on the maintainer's laptop in August 2026: that
machine already carried four `Query User` inbound allow rules for
`Relay.App.exe` at two install paths, created by earlier firewall prompts.
Passive discovery there proves nothing about a fresh install, because the
beacon is being admitted by rule rather than by the probe's return path.

Disabling those rules needs elevation. Until the check is run on a machine with
no rule — or with those rules disabled — **discovery on a fresh install is
unproven on real hardware**, and the probe path is the only thing standing
between a fresh install and "no phone has that code".

### AC2.3 — brief hotspot drop auto-recovers within the bound

1. Connect and start a download on the laptop.
2. Briefly disable the phone's hotspot (or move out/in of range) for **< 11 s**, then re-enable.
3. **Expected:** both apps show **Reconnecting…** (amber), the Windows proxy stays applied, and the session resumes automatically without re-pairing. Recovery completes within the ~11 s bound (`ReconnectPolicy`).
4. **Now exceed the bound:** keep the hotspot off > 11 s. **Expected:** phone → `HOTSPOT_LOST`, Windows → `ERR_CONNECTION_LOST` with the proxy rolled back (verify by read-back, as AC1.4).

### Automatic updates — what August 2026 hardware proved, and what it did not

Run on a Samsung SM-A307FN and the maintainer's Windows laptop, both on the same
Wi-Fi, against the real 2.6.0 and 2.6.1 releases.

**Proven end to end on Android.** A build stamped below the latest release
found it, posted the notification, showed the banner, downloaded the APK,
verified it against the release's `SHA256SUMS.txt`, and handed it to the system
installer, which installed it. The phone finished the run on 2.6.1. The tile
path was checked separately: sharing started from Quick Settings with
`MainActivity` never created, and the notification still appeared — which is the
whole reason that check exists in the service and not only in the activity.

Two platform gates sit in front of it and neither is Relay's to remove: the app
needs *Install unknown apps* (`REQUEST_INSTALL_PACKAGES`), and Play Protect asks
about an unsigned sideloaded APK it has not seen before.

**Proven on Windows.** The check fires at the two-minute mark and reaches
GitHub. Setup restarts Relay after a silent install when, and only when, the
updater's `/relaunch=1` is passed — verified in both directions, since a
one-way check would pass on an installer that always relaunched.

**Not proven on Windows: the download completing, and the install that follows
it.** Not for want of trying — the laptop cannot fetch a GitHub release binary
at all. It downloads a 454-byte asset in five seconds and returns *zero bytes in
five minutes* for anything real, while the phone on the same Wi-Fi downloads the
same file without trouble. That is the environment Relay exists for, and it is
what surfaced the two bugs in 2.6.1 (the wait-for-idle before downloading, and
the whole installer buffered in memory under one deadline).

Closing it needs a route on the laptop that can carry fifty megabytes, which on
that network means going through Relay itself. That attempt was blocked by a
third thing: the phone had another VPN holding `tun0`, and Relay said its
replies would leave by the wrong interface.

**That reading has since been withdrawn.** A diagnostic log from a 2.8.1 phone
shows the same probe flipping its verdict four times in one session, announcing
that a reply "would leave by the VPN", and sixty-four seconds later pairing a PC
and carrying traffic. The probe is a prediction, not an observation, and it was
wrong here too. The banner it drove is gone; what took its place watches for a
PC that took the settings and never handshaked, which is a fact — see
[`vpn-compat.md`](vpn-compat.md).

### Settled, 2026-09-16: the Windows update installs itself

The whole leg above is now proven on the maintainer's laptop, on the same
network. 2.8.4 was launched and left alone:

```
11:02:07  2.8.4 started
11:02:55  installer downloaded — 48,540,114 bytes, the published 2.8.5 asset
11:03:03  version is 2.8.5, and the app has relaunched itself
```

**Fifty-six seconds, no interaction.** So the download does complete on this
network after all — what changed is not the network but `ResponseHeadersRead`
and the per-release retry, and the "zero bytes in five minutes" reading above
belongs to 2.6.0's buffered fetch, not to the link.

The sweep added in 2.8.5 was proven in the same run: the installing app (2.8.4)
had no sweep, so it left its spent installer behind, and the relaunched 2.8.5
deleted it three seconds after start. The directory was empty by 11:03:46.

What this run did **not** cover: install-on-close. This was the start-up path,
because the app was killed rather than asked to quit. Closing Relay from the
tray with an update pending is still unproven.

### Settled, 2026-09-16: it really does wait for the tunnel to go down

The rule the whole design turns on — *never install while connected* — had not
been watched happen. It has now, by downgrading the laptop to 2.8.5 with 2.8.6
published and connecting to the phone before the check fired:

```
13:32:38  Relay-Setup-x64.exe + pending-update.json on disk, verified
          state: Connected, tunnel carrying traffic
13:41:54  still 2.8.5, same process since 13:31:32  -- 9m16s of holding back
13:42:22  Disconnect clicked
13:43:51  version is 2.8.6, running again
13:44:00  staging directory swept clean
```

**Eighty-nine seconds from Disconnect to installed**, which is `IdlePoll` (one
minute) plus the install. So the bounded idle wait works, and it is the
`_idleWait` deadline rather than a coincidence that decides it.

One thing in that trace is **not explained**: at 13:42:40 the process id changed
while the version was still 2.8.5 and `pending-update.json` had already gone.
Sampling was every eight seconds, which is too coarse to say what happened
between the record being consumed and the installer running. Recorded as seen,
not reasoned about.

**Install-on-close remains unproven, and cannot be driven from here.** Its only
trigger is the tray icon's **Exit** item — `AppWindow.Closing` cancels an
ordinary close and hides to the tray instead, so Alt+F4 and the window's own
button do not reach it. The item lives in a WinUI `MenuFlyout` on an
`H.NotifyIcon`, and a synthesised right-click on the Windows 11 notification
overflow does not open it; clicking by coordinate hit the neighbouring app's
icon instead. Same blocker as the window's own controls, one row up.

### What each helper costs in memory — emulators, 2026-12-26

Proportional set size (PSS) in MB, while a PC is served under a full-tunnel VPN, on the
debug build. The parts are rounded. `vpn-lab.sh` prints it on every E2E run; these are from runs 51996903689
and 51999050153.

| | Android 11, own | Android 11, Shizuku | Android 14, own | Android 14, Shizuku |
|---|---|---|---|---|
| Relay | 123 | 123 | 126 | 127 |
| The helper | 40 | 42 | 81 | 84 |
| Waiting beside it | 1 (the starter) | 45 (Shizuku's server and app) | 1 (the starter) | 53 (Shizuku's server and app) |
| **Total** | **164** | **211** | **208** | **263** |

When Relay is not sharing, or no VPN is around it, its own helper is gone and 1 to 3 MB
stay. Shizuku stays as it is. A phone's numbers will differ, and nobody has shown that
this keeps Android from closing a VPN app.

### 2.13.1 with real VPN apps — reported by a tester (2026-12-26)

One tester, on their own phone and PC. They gave no phone model and no VPN names, so
this says no more than they did:

- The tunnel came up with and without a VPN on the phone.
- Of about 10 to 12 VPN apps, 5 or 6 never led to the Allow prompt in the ordinary
  way. Each of those connected once Shizuku was on.
- About once in ten tries the phone closed the VPN app itself. The tester puts it
  down to memory, with the VPN, Relay and Shizuku running together. Nobody has
  measured it.
