# Architecture Decision Records

Short, immutable records of significant decisions. New decision → new numbered file; superseding → new ADR that references the old one (never edit history).

| ADR | Title | Status |
|---|---|---|
| [0001](0001-two-transport-modes.md) | Two transport modes — SOCKS5 (Fast) and WireGuard (Full) | Accepted |
| [0002](0002-no-discovery-qr-pairing.md) | No local discovery — direct connect via versioned QR payload | Accepted |
| [0003](0003-foreground-service-strategy.md) | Foreground service + battery-exemption onboarding on Android | Accepted |
| [0004](0004-github-only-build-and-release.md) | GitHub Actions is the only build, test, and release system | Accepted |
| [0005](0005-windows-stack-winui3.md) | Windows stack — .NET 8 + WinUI 3, unpackaged, EXE installer | Accepted |
| [0006](0006-in-repo-socks5-server.md) | In-repo minimal SOCKS5 server on Android | Accepted |
| [0007](0007-bounded-auto-reconnect.md) | Bounded auto-reconnect as an internal policy, not a new state | Accepted |
| [0008](0008-full-mode-wireguard-forwarder.md) | Full Mode — phone as a userspace WireGuard forwarding endpoint | Accepted |
| [0009](0009-full-mode-only-and-code-pairing.md) | One transport, and a code that works for it | Accepted |
| [0010](0010-forward-through-a-local-proxy.md) | Let the phone forward through a local proxy | Accepted |
| [0011](0011-automatic-route.md) | Choose the PC's route automatically, and keep choosing | Accepted |
| [0012](0012-trusted-computers.md) | Trusted computers — remember a PC by a key it holds, not a name it types | Accepted |
| [0013](0013-shizuku-lan-helper.md) | A helper under the shell's UID stands on the LAN when a VPN will not let Relay | Accepted |
| [0014](0014-usb-cable-and-choosing-a-path.md) | A USB cable gets past a VPN, and Relay chooses the path by itself | Accepted |
| [0015](0015-optional-doors.md) | DNS over HTTPS, port forwards and Wi-Fi Direct are doors a person opens | Accepted |
| [0016](0016-kill-switch-across-crashes.md) | A kill switch may outlive Relay, when someone asks for that | Accepted |
| [0017](0017-own-helper-over-the-cable.md) | Relay's own helper, started once over the USB cable | Accepted |
| [0018](0018-own-helper-started-on-the-phone.md) | Relay's own helper, started on the phone itself through wireless debugging | Accepted |
| [0019](0019-a-line-inside-the-tunnel.md) | The phone and the PC talk inside the tunnel | Accepted |
| [0020](0020-keeping-the-helper.md) | Keeping the helper until the phone restarts | Accepted |
| [0022](0022-permission-once.md) | Administrator permission once, for who asks for it | Accepted |
| [0023](0023-check-the-connection.md) | "Check the connection", and asking the internet when the person says so | Accepted |
| [0024](0024-windows-installer-from-the-phone.md) | Relay for Windows, from the phone | Accepted |
