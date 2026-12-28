# Relay Exclusion List (Leak Protection & Kill Switch)

This document defines the exact exclusions required and supported for Relay's Full Mode leak protection (`relaywg-client.exe`) and kill switch so traffic stays sealed inside the WireGuard tunnel without breaking Relay's own transport or local loopback.

---

## 1. Built-in Automatic Exclusions (Hardened in WFP)

When **Block traffic around the tunnel** (`LeakProtection`) is enabled, `relaywg-client.exe` installs a default-deny policy in its own dedicated high-priority (`0xFFFF`) WFP sublayer across all four ALE layers (`ALE_AUTH_CONNECT_V4/V6` and `ALE_AUTH_RECV_ACCEPT_V4/V6`). Only these mandatory, leak-safe allowances are permitted automatically:

| Weight | Rule | Scope / Match | Why it is safe & necessary |
|---|---|---|---|
| `15` | **Loopback** | `FWP_CONDITION_FLAG_IS_LOOPBACK` (IPv4 & IPv6, connect & recv-accept) | Prevents localhost (`127.0.0.1` / `::1`) breakage; loopback never hits a physical NIC. |
| `15` | **Relay Tunnel Binary (UDP only)** | `ALE_APP_ID == <install_dir>\relaywg-client.exe` AND `IPPROTO_UDP` | Allows encrypted WireGuard handshakes, keepalives, and roaming to the phone. TCP is **not** exempted. |
| `15` | **Pinned Tunnel DNS** | `IP_LOCAL_INTERFACE == WinTun LUID` AND `port == 53` (UDP/TCP) AND `remote == resolver` (`1.1.1.1`) | Strictly binds DNS to the WinTun adapter; queries to `1.1.1.1:53` on Wi-Fi/Ethernet are still blocked. |
| `14` | **DNS Block** | Blocks UDP/TCP `53` outside the tunnel, always. With **Block local network** on, also UDP `5353` (mDNS), UDP/TCP `5355` (LLMNR) and UDP `137` (NetBIOS-NS) | Sits above the LAN and all user exclusions (`weight 11`), so neither can leak a DNS query. |
| `13` | **WinTun Adapter** | `IP_LOCAL_INTERFACE == WinTun LUID` (`CONNECT_V4` & `RECV_ACCEPT_V4`) | Carries all tunnel traffic. The IPv6 half is permitted only when the tunnel carries IPv6; otherwise IPv6 is blocked. |
| `12` | **DNS over TLS/QUIC Block** | `853` to the local network and to every excluded range, always | Below the tunnel, so the same resolver still answers through it; above what is open outside. |
| `11` | **Local network** | IPv4 `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, and discovery to `224.0.0.0/24`, `239.0.0.0/8`, `255.255.255.255`. Absent with **Block local network** on | Printers, shared folders and remote desktop keep working. Looking up a local name (`nas`, `printer.local`) asks the local network, as it did in 2.12. IPv6 on the local network stays blocked. |
| `11` | **DHCPv4** | UDP `68 <-> 67` (`255.255.255.255` outbound) | Keeps the underlying PC-to-phone Wi-Fi/hotspot/USB lease alive during long sessions. |

Everything else on every physical or virtual non-tunnel interface—including IPv6, non-tunnel DoH (`443`), DoT (`853`), source-bound sockets, lower-metric adapters, and specific routes—hits the weight `0` **Block All** rule.

---

## 2. Optional User Exclusion List (Settings or `exclusions.json`)

You can configure exclusions in Relay's Settings on Windows: **Follow the phone to a new address** under Connection, **Block the local network too** and **Keep blocking if Relay crashes** under Privacy and protection, and **Addresses that skip the phone** under Expert. Changes are validated and saved to:

```text
%LOCALAPPDATA%\Relay\exclusions.json
```

(Or edit the JSON file directly; see [exclusions.example.json](exclusions.example.json) for a copyable starter file.)

### Supported Fields

| Field | Default | Description & Risk Notes |
|---|---|---|
| `blockLan` | `false` | Blocks the local network too (the row above). Off by default, so printers, SMB shares and RDP work while Relay is connected. DNS on ports `53` and `853` stays inside the tunnel in both states; DNS over HTTPS to a resolver on the local network looks like any other HTTPS there and is not blocked while the network is open. A settings file that cannot be read counts as `true`. |
| `allowDiscovery` | `true` | Permits `Relay.App.exe` on **UDP port `47654` and to TCP port `47655` only**. The first receives pairing beacons, so Relay follows your phone if its LAN DHCP IP changes mid-session (`RoamAsync`). The second asks the phone for a connection, so a kill switch left by a crash can be replaced by connecting again. On by default because [`pairing-beacon.md`](../shared/pairing-beacon.md) requires it: without it a changed address ends the connection. |
| `strictLeakBlock` | `true` | Fail closed: refuses to bring up the tunnel if WFP filters fail to install. Keep `true` unless debugging filter creation. |
| `persistKillSwitch` | `false` | When **Kill switch** (`-hold-on-loss`) is also on, persists WFP lockdown rules (`FWPM_FILTER_FLAG_PERSISTENT`) across app/tunnel crashes until explicit **Disconnect**, next Relay startup recovery, or `relaywg-client.exe -clear-killswitch`. |
| `excludeCidrs` | `[]` | Array of specific **IPv4/IPv6 CIDR prefixes** (e.g. `"203.0.113.10/32"`, `"192.168.50.0/24"`) allowed outside the tunnel. Anything wider than `/8` is rejected: `0.0.0.0/1` and `128.0.0.0/1` are together everything. A range that contains the tunnel's DNS server is accepted, but that server is still reached through the tunnel. |

`allowLan` and `excludeApps` from earlier development builds are ignored. There is no per-app exclusion: Windows sent such a program's traffic into the tunnel anyway.

### CLI Recovery Command (Persistent Kill Switch)

If you enabled `persistKillSwitch: true` + Kill switch and terminated Relay externally, unlock Windows networking by either:
- Re-opening **Relay** (startup crash recovery detects `persistent-killswitch.armed` and offers elevation to clear it), **or**
- Running from an elevated Administrator terminal:

```powershell
& "$env:LOCALAPPDATA\Programs\Relay\relaywg-client.exe" -clear-killswitch
```

*(Adjust path if Relay is installed in another directory.)*

---

## 3. Recommended Windows Exclusion List Reference

### Relay Application Files (Antivirus / Third-Party Firewall Exclusions)
If Microsoft Defender, Kaspersky, ESET, or another third-party firewall interferes with the WinTun adapter or blocks WFP registration:
- `%LOCALAPPDATA%\Programs\Relay\Relay.App.exe` (or your install path)
- `%LOCALAPPDATA%\Programs\Relay\relaywg-client.exe`
- `%LOCALAPPDATA%\Programs\Relay\wintun.dll`
- `%LOCALAPPDATA%\Relay\` (user settings, logs, and `exclusions.json`)

> If Relay's **Discovery / Roaming** is enabled (`allowDiscovery: true`), third-party firewalls should only allow **UDP port `47654`** for `Relay.App.exe` on Private networks.

### NEVER Add These to `excludeCidrs`
Relay rejects these, because they are a full bypass:
- `0.0.0.0/0`, `::/0`, or any range wider than `/8`

Not rejected, and still a bad idea:
- Public DoH/DNS resolver IPs (`1.1.1.1/32`, `8.8.8.8/32`, `9.9.9.9/32`) in `excludeCidrs` — apps can then send DoH on port `443` around the tunnel to those resolvers.

---

## 4. Phone-Side Exclusions (Android VPN Apps)

When Relay shares an existing VPN running on your Android phone (such as v2rayNG, NekoBox, Clash / FlClash X, or WireGuard), configure split-tunnel / bypass exclusions inside that Android VPN app as well so pairing and WireGuard transport between phone and laptop are not captured into the upstream VPN:
- **App bypass (only if your phone VPN blocks local LAN return traffic):** `io.relay.app`
- **Subnet bypass (preferred when supported by the VPN app):**
  - `192.168.0.0/16` (Wi-Fi / Android Wi-Fi hotspot default subnets)
  - `172.16.0.0/12` and `10.0.0.0/8` (USB tethering `rndis0` and carrier-private hops)
  - `10.13.37.0/24` (Relay Full Mode internal WireGuard subnet — must route through Relay, **not** be hijacked back into another VPN's `tun0`)
- Do **not** disable Android's *LAN Bypass* while expecting Relay pairing replies to reach the PC; see [VPN compatibility](vpn-compat.md) for Group 1/2/3 details.
