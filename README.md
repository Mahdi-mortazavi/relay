<div align="center">

<picture>
  <source media="(max-width: 640px)" srcset="docs/assets/cover-mobile.svg">
  <img src="docs/assets/cover.svg" alt="Relay — share your Android phone's internet with your Windows PC over an encrypted WireGuard tunnel. اینترنت گوشی‌ات را با کامپیوترت به اشتراک بگذار." width="100%">
</picture>

<br>

[<img src="docs/assets/btn-windows.svg" alt="Download Relay for Windows" height="46">](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-Setup-x64.exe)
&nbsp;
[<img src="docs/assets/btn-android.svg" alt="Download Relay for Android" height="46">](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-android-arm64-v8a.apk)
&nbsp;
[<img src="docs/assets/btn-guide-fa.svg" alt="راهنمای فارسی" height="46">](README.fa.md)

[![Latest release](https://img.shields.io/github/v/release/Mahdi-mortazavi/relay?sort=semver&color=4ADFBF&label=release)](https://github.com/Mahdi-mortazavi/relay/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Mahdi-mortazavi/relay/total?color=4ADFBF&label=downloads)](https://github.com/Mahdi-mortazavi/relay/releases)
[![Stars](https://img.shields.io/github/stars/Mahdi-mortazavi/relay?color=4ADFBF)](https://github.com/Mahdi-mortazavi/relay/stargazers)
[![Device lab](https://github.com/Mahdi-mortazavi/relay/actions/workflows/e2e.yml/badge.svg)](https://github.com/Mahdi-mortazavi/relay/actions/workflows/e2e.yml)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-4ADFBF)](LICENSE)

**Your laptop has no internet. Your phone does. Relay fixes that in three taps.**<br>
Mobile data, Wi-Fi or the phone's VPN, for every app on the PC, through one encrypted WireGuard tunnel.<br>
Free and open source. No root, no account, no server.

[**Download**](#download) · [**How it works**](#how-it-works) · [**With a VPN**](#share-your-phones-vpn) · [**Compare**](#relay-vs-tethering-hotspot-and-proxy-apps) · [**FAQ**](#faq) · [**Developers**](#for-developers)

</div>

<br>

<a name="get-online-in-three-steps"></a>
## Get online in three steps

<div align="center">

<img src="docs/assets/relay-demo.gif" alt="Relay in three steps: tap Start Sharing on the phone, click the phone in Relay on the PC, tap Allow on the phone, and both screens show the PC online" width="760">

| 1. Phone | 2. PC | 3. Phone |
|:---:|:---:|:---:|
| Tap **Start Sharing** | Click your phone in the list,<br>or type its two digits | Tap **Allow** |

</div>

The two devices only need to reach each other: **the same Wi-Fi**, **the phone's hotspot** or a
**USB cable**. With a cable plugged in, Relay opens the USB tethering switch for you.

<a name="how-it-works"></a>
## How it works

<div align="center">
<img src="docs/assets/readme/how-it-works.svg" alt="How Relay works: the phone's internet, including its VPN, reaches every app on the PC through an encrypted WireGuard tunnel carried over Wi-Fi, the hotspot or USB." width="100%">
</div>

The phone runs a small WireGuard endpoint; the PC runs a WireGuard client that routes the whole
system through it. Pairing makes fresh keys, the phone asks you before any computer gets in, and
the keys are destroyed when sharing stops. There is no server in the middle — and no account to
make one necessary.

<a name="see-it-work"></a>
**Want to watch someone use it?** [KASRA MAX's four-minute walkthrough](https://raw.githubusercontent.com/Mahdi-mortazavi/relay/main/docs/assets/relay-demo-kasra.mp4)
goes from install to browsing, in Persian with English subtitles. It was recorded on an earlier version, so
the screens look different now. Thank you, Kasra, for that and for the bugs you keep finding.

<a name="features"></a>
## What you get

<table>
<tr>
<td width="33%" valign="top"><img src="docs/assets/readme/icon-apps.svg" width="44" alt=""><br><b>Every app, not just the browser</b><br>One tunnel carries TCP <i>and</i> UDP: games, calls, installers and updates.</td>
<td width="33%" valign="top"><img src="docs/assets/readme/icon-status.svg" width="44" alt=""><br><b>Status you can trust</b><br>The arc is whole only after a real handshake. Stop on one side and the other one says so.</td>
<td width="33%" valign="top"><img src="docs/assets/readme/icon-roam.svg" width="44" alt=""><br><b>Keeps going</b><br>Follows the phone to a new address and rides out packet loss and a switch from Wi-Fi to LTE.</td>
</tr>
<tr>
<td valign="top"><img src="docs/assets/readme/icon-shield.svg" width="44" alt=""><br><b>No leaks, optional kill switch</b><br>DNS and IPv6 can't slip around the tunnel. The kill switch blocks the internet if the phone stops answering.</td>
<td valign="top"><img src="docs/assets/readme/icon-tap.svg" width="44" alt=""><br><b>One tap away</b><br>Quick Settings tile, home-screen widget and shortcut on Android; a tray app on Windows that can start with the system.</td>
<td valign="top"><img src="docs/assets/readme/icon-globe.svg" width="44" alt=""><br><b>English and فارسی</b><br>Right-to-left done properly, with TalkBack and Narrator support on both platforms.</td>
</tr>
</table>

<a name="share-your-phones-vpn"></a>
## Share your phone's VPN

Relay shares whatever the phone is online with — **including its VPN** — and picks the route by
itself, re-checking every ten seconds:

| Your VPN app… | What to do |
|---|---|
| Lets local traffic through (most do) | Nothing. It just works. |
| Has **"local network access"** / **"LAN access"** | Turn it on. |
| Has a **per-app list** or a **proxy-only mode** | Exclude Relay, or switch to proxy-only, then turn the VPN off and on. Relay finds the VPN's local proxy, and the PC still gets the VPN. |
| Has none of these, or Android's **"Block connections without VPN"** is on | Use **Relay's helper**, below. |

### Relay's helper: for the strict ones

New in 2.14. The helper is a small part of Relay that carries only the PC's connection past the VPN. It doesn't
change the VPN, and the PC's traffic still leaves through it. **Settings → VPN help** walks you through it:

- **On the phone alone** (Android 11 and later): pair once with Android's *Wireless debugging*. After that Relay
  starts the helper by itself when a strict VPN is on. Android wants Wireless debugging switched on once after
  each restart of the phone.
- **With a USB cable** (Android 10 and later): needs USB debugging, and `adb` on the PC. **Connect by USB cable**
  also works without any helper, for as long as the cable is in.
- **With Shizuku or Shevery**, if you already run one.

**What is proved:** a tester got a PC past strict VPN apps on a Samsung Galaxy A73, with the helper started on the phone
and with Shizuku. Everything else has run on Android emulators with a test VPN. If the cable started the helper, pulling
it out can still end the connection; **Keep the helper until the phone restarts** is there for that and hasn't been
confirmed on a real phone yet. [The full compatibility notes →](docs/vpn-compat.md)

<a name="relay-vs-tethering-hotspot-and-proxy-apps"></a>
## Relay vs. tethering, hotspot and proxy apps

| | **Relay** | USB tethering | Phone hotspot | Proxy app |
|---|:---:|:---:|:---:|:---:|
| Works over the Wi-Fi you already have | ✅ | — | — | ✅ |
| Also works over a hotspot or a USB cable | ✅ | USB only | Hotspot only | ✅ |
| Shares the phone's VPN | ✅ most VPNs | ❌ usually not | ❌ usually not | ✅ |
| Every app on the PC, TCP **and** UDP | ✅ | ✅ | ✅ | ❌ only apps you configure |
| Encrypted between phone and PC | ✅ WireGuard | — cable | ✅ Wi-Fi | ❌ usually not |
| Something to install on the PC | Relay | nothing | nothing | proxy settings |

<a name="download"></a>
## Download

| | File | For |
|---|---|---|
| **Windows** | [**Relay-Setup-x64.exe**](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-Setup-x64.exe) | Windows 10 and 11 · installs for you alone, no admin rights |
| **Android** | [**Relay-android-arm64-v8a.apk**](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-android-arm64-v8a.apk) | Android 8 and later · almost every phone since 2017 |
| Android, any CPU | [Relay-android-universal.apk](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-android-universal.apk) | If the one above says *App not installed* |
| Windows 32-bit | [Relay-Setup-x86.exe](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/Relay-Setup-x86.exe) | Only if you know you need it |

- **No internet on the PC yet?** In Relay on the phone, **Settings → Connection → Put Relay on a PC** fetches the installer and gives the PC an address to open it from.
- **Updates:** Windows updates itself while you're not connected. Android offers each update (the platform never allows a silent one), or add Relay to [**Obtainium**](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Mahdi-mortazavi/relay) to get them automatically.
- **Check what you downloaded:** every release carries [`SHA256SUMS.txt`](https://github.com/Mahdi-mortazavi/relay/releases/latest/download/SHA256SUMS.txt).

<a name="faq"></a>
## FAQ

<details>
<summary><b>How do I share my phone's internet with my PC without a hotspot?</b></summary>
<br>
Put both on the same Wi-Fi (or connect a USB cable), tap <b>Start Sharing</b> in Relay on the phone, pick the phone in Relay on the PC and tap <b>Allow</b>. The PC's traffic then leaves through the phone's own connection.
</details>

<details>
<summary><b>Can I share my phone's VPN with my PC?</b></summary>
<br>
Yes. Most VPN apps need nothing, and strict ones need Relay's helper. See <a href="#share-your-phones-vpn">Share your phone's VPN</a>. Ordinary USB tethering and hotspots usually skip the phone's VPN; Relay is built to go through it.
</details>

<details>
<summary><b>Do I need root, an account or a server?</b></summary>
<br>
No. Relay is a normal app on each device. There is no sign-up and no relay server: traffic goes from the PC to the phone and out, and nowhere else.
</details>

<details>
<summary><b>Is it free?</b></summary>
<br>
Yes. Relay is open source under GPL-3.0, with no ads, no subscriptions and no tracking.
</details>

<details>
<summary><b>Which phones and computers does it support?</b></summary>
<br>
Android 8 and later, and Windows 10 and 11 (64-bit and 32-bit). Linux and macOS clients are on the <a href="ROADMAP.md">roadmap</a> — a Linux client is the best place to contribute.
</details>

<details>
<summary><b>Windows says it protected my PC when I run the installer. Is that safe?</b></summary>
<br>
The installer isn't code-signed yet, so SmartScreen warns about any unsigned file: choose <b>More info → Run anyway</b>. You can check the file against <code>SHA256SUMS.txt</code> in the release first.
</details>

<details>
<summary><b>It doesn't connect. What now?</b></summary>
<br>
Relay's error screens say what it already tried and what to do next — <a href="docs/errors.md">every error is explained here</a>. Install problems on Android are covered in <a href="docs/install-troubleshooting.md">install troubleshooting</a>. <b>Check the connection</b>, in Settings on both apps, looks at every step and says which one fails. Still stuck? <a href="https://github.com/Mahdi-mortazavi/relay/issues/new/choose">Open an issue</a> with the log (<a href="docs/diagnostics.md">how to get it</a>).
</details>

<a name="privacy"></a>
## Privacy

- **No accounts, no servers, no telemetry, no analytics.** There is nowhere for your data to go.
- **Keys are made per pairing and destroyed when sharing stops.** They are never broadcast. A computer pairing by code gets nothing until you tap **Allow** on the phone, which shows its name.
- **Relay asks a server only when you do.** It looks on GitHub for updates. **Check now** and **Show address and country** ask Cloudflare (on the PC also Quad9 and Google) once, like opening a site, and the answer stays on that page.
- **Nothing outlives the app**, unless you ask for it. A crash can't leave your PC broken. There are two exceptions, both off by default: **Keep kill switch across crashes** goes on blocking until you press Disconnect or start Relay again, and **Ask for permission only once** leaves a small Windows service that does nothing until Relay starts it.
- **DNS over HTTPS is off by default.** Turned on, the phone sends the PC's DNS questions to the provider you chose.

## Known limits

- Several PCs can pair by code and be connected at once. Two PCs that scan the *same QR* take the tunnel from each other.
- Some VPN apps carry only web traffic and let UDP out by the phone's own connection, so WebRTC can show your real address. **Check the connection** on the PC finds that, and **Block what a VPN may let out** in its Privacy settings stops it. Calls and some games need UDP.
- IPv6 sites open through the tunnel only when the phone's own connection has IPv6.
- While connected, Windows can reach the tunnel, private networks (`10.x`, `172.16–31.x`, `192.168.x`) and the addresses you exclude, and nothing else. Another VPN on the PC, such as Tailscale, needs its range excluded or **Block traffic around the tunnel** off.
- The Windows installer is unsigned for now; signing is next on the [roadmap](ROADMAP.md).
- What real hardware hasn't proved yet is listed in [`docs/testing.md`](docs/testing.md), not hidden.

<a name="contribute"></a>
## Help Relay grow

- **Star it**, and send it to the friend whose laptop never has internet.
- **Tell us about your VPN app.** Which one, which phone, and did it work? [Open an issue](https://github.com/Mahdi-mortazavi/relay/issues/new/choose); real phones are what the test lab lacks.
- **Build the [Linux client](https://github.com/Mahdi-mortazavi/relay/issues/74).** The phone's side is ready and the protocol is written down.
- **Translate it**, or ask in [Discussions](https://github.com/Mahdi-mortazavi/relay/discussions).

<a name="for-developers"></a>
## For developers

```text
android/   Kotlin + Jetpack Compose        windows/   .NET 8 + WinUI 3
wg/        WireGuard endpoint and client   shared/    the contract both apps are tested against
           (Go, wireguard-go + gVisor)
```

**There is no local build step** — CI is the build system ([ADR-0004](docs/adr/0004-github-only-build-and-release.md)).
Push a branch and it is built, tested on real Android images and a real Windows runner, and ready
to release. Before your first pull request: change `/shared` first, write every string in English
and Persian, and read [`CONTRIBUTING.md`](CONTRIBUTING.md).

| Start here | |
|---|---|
| [Architecture](docs/architecture.md) · [Decision records](docs/adr/) | How the pieces fit, and why |
| [`shared/`](shared/) | Wire format, pairing rules, state machine, design tokens |
| [Errors](docs/errors.md) · [Diagnostics](docs/diagnostics.md) | What every error means; how to read a user's log |
| [Testing](docs/testing.md) · [Releasing](docs/release.md) | What CI proves, what hardware still has to |
| [`AGENTS.md`](AGENTS.md) · [`llms.txt`](llms.txt) | For AI coding agents and assistants |


<br>

<div align="center">

<img src="https://avatars.githubusercontent.com/u/127998145?v=4" width="88" alt="Mahdi Mortazavi">

**Mahdi Mortazavi** · built because a laptop kept having no internet while the phone did.<br>
If Relay got your PC online, a ⭐ helps the next person find it. If it breaks, [tell me](https://github.com/Mahdi-mortazavi/relay/issues/new/choose). I read everything.

[![Telegram](https://img.shields.io/badge/Telegram-@Mahdi__mortazavi1-26A5E4?style=flat-square&logo=telegram&logoColor=white)](https://t.me/Mahdi_mortazavi1)
[![Community](https://img.shields.io/badge/Community-Startup_Legend-26A5E4?style=flat-square&logo=telegram&logoColor=white)](https://t.me/Startup_legend)
[![Email](https://img.shields.io/badge/Email-Get_in_touch-EA4335?style=flat-square&logo=gmail&logoColor=white)](mailto:Mahdi.mortazavi.135@gmail.com)
[![Website](https://img.shields.io/badge/Website-mahdi--mortazavi.github.io-4ADFBF?style=flat-square&logo=googlechrome&logoColor=white)](https://mahdi-mortazavi.github.io)

Made in Iran · [GPL-3.0](LICENSE) · "WireGuard" is a registered trademark of Jason A. Donenfeld.

</div>
