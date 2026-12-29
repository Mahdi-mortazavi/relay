using System.Net.Sockets;
using Relay.Core;
using Relay.Core.Net;
using Relay.Core.Proxy;

namespace Relay.App.Services;

/// <summary>
/// Client-side connection driver. States and transitions are the shared machine
/// (/shared/connection-states.json). "Reconnecting" is an in-place presentation
/// annotation, not a state transition (ADR-0007): a brief drop keeps the proxy
/// applied and retries on the bounded schedule; only exhaustion rolls back and
/// surfaces ERR_CONNECTION_LOST.
/// </summary>
public sealed class AppController(IProxyStore proxyStore, IBackupStore backupStore)
{
    public static AppController Instance { get; } =
        new(new WinInetProxyStore(), new FileBackupStore());

    private readonly ProxySession _session = new(proxyStore, backupStore);

    // Properties, not static fields: Instance above is built before any static field
    // below it is set, so as fields both of these reached the session as null.
    internal static string TunnelExecutablePath =>
        Path.Combine(AppContext.BaseDirectory, "relaywg-client.exe");

    private static TunnelHost NewTunnelHost() => new(TunnelExecutablePath, PermissionOnce.IsEnabled, why =>
    {
        LocalLog.Add(why);
        Instance.SetWindowsMayAsk(true); // It is what this says.
    });

    private static string PersistentKillSwitchMarkerPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "Relay",
        "persistent-killswitch.armed");

    /// <summary>
    /// Full Mode's tunnel. The client sits beside Relay.exe, with wintun.dll
    /// next to it — the DLL is loaded from the executable's own directory, so
    /// the two travel together or neither works.
    /// </summary>
    private readonly WgTunnelSession _tunnel = new(NewTunnelHost());
    private readonly PersistentLockdown _lockdown = new(
        PersistentKillSwitchMarkerPath, () => NewTunnelHost().ClearPersistentKillSwitch());
    private readonly AdbCable _cable = new();

    /// <summary>The open cable, from pairing until the session ends. Swapped atomically, so it is closed once.</summary>
    private AdbCable.Link? _cableLink;

    /// <summary>Counts opens and closes, so an open that finishes after a close is dropped.</summary>
    private int _cableTurn;

    /// <summary>Cancelled by a disconnect, so the attempt it belongs to stops waiting for the phone.</summary>
    private CancellationTokenSource _attempt = new();
    private readonly object _gate = new();
    private readonly object _sessionLock = new(); // serializes all _session IO
    private CancellationTokenSource? _supervisor;

    public string StateName { get; private set; } = ConnectionRules.Initial;
    public QrPayload? Payload { get; private set; }
    public string? ErrorCode { get; private set; }
    public bool Reconnecting { get; private set; }

    /// <summary>Raised on any state change; may fire on a worker thread.</summary>
    public event Action? StateChanged;

    /// <summary>Live byte counters emitted by the tunnel process over the pipe.</summary>
    public event Action<WgTunnelSession.TunnelStatsSnapshot>? TunnelStatsChanged
    {
        add => _tunnel.TunnelStatsChanged += value;
        remove => _tunnel.TunnelStatsChanged -= value;
    }

    public WgTunnelSession.TunnelStatsSnapshot? LatestTunnelStats => _tunnel.LatestTunnelStats;

    /// <summary>
    /// True when the tunnel came up but the filters that keep traffic inside it
    /// did not.
    ///
    /// Exposed because the log was the only place this was said, and the log is
    /// not where anybody looks. The switch still reads "on", so the person is
    /// told they are protected while they are not — which is worse than not
    /// offering the feature, because it is acted on.
    /// </summary>
    public bool LeakProtectionUnavailable => _tunnel.LeakProtectionUnavailable;

    /// <summary>Whether Windows may be asking the person something now. False once the tunnel runs, or when nobody is asked.</summary>
    public bool WindowsMayAsk { get; private set; } = true;

    private void SetWindowsMayAsk(bool may)
    {
        if (WindowsMayAsk == may) return;
        WindowsMayAsk = may;
        StateChanged?.Invoke();
    }

    private int _waitingWired;

    /// <summary>True while a tunnel the phone never answered is being tried again over the USB cable.</summary>
    public bool TryingCable { get; private set; }

    /// <summary>
    /// Opens the USB cable (ADR-0014). With <paramref name="model"/>, only to a
    /// phone of that name. The cable is closed when the session ends; a caller that
    /// starts no session closes it.
    /// </summary>
    public async Task<AdbCable.Result> OpenCableAsync(string? model = null)
    {
        await CloseCableAsync();
        var turn = Volatile.Read(ref _cableTurn);
        var result = await Task.Run(() => _cable.Open(model));
        LocalLog.Add(result.Link is { } link
            ? $"USB cable ready to {link.Model ?? "a phone"}"
            : $"USB cable not usable: {result.ErrorCode}");
        if (result.Link is { } opened)
        {
            Volatile.Write(ref _cableLink, opened);
            if (Volatile.Read(ref _cableTurn) != turn)
            {
                await CloseCableAsync(opened);
                return new(null, "ERR_USB_FORWARD_FAILED"); // cancelled; nobody shows this
            }
        }
        return result;
    }

    /// <summary>One start at a time: a second would end the first one's.</summary>
    private readonly SemaphoreSlim _helperTurn = new(1);

    /// <summary>
    /// Has the phone on the cable start Relay's own helper, when a VPN there keeps this
    /// PC out of the network (ADR-0017). It may ask the person, for up to a minute.
    /// Returns where the helper stands, and whether this PC reaches it there; null without one.
    /// </summary>
    public async Task<(string Host, int Port, bool Reachable)?> StartHelperAsync(string serial, string? host = null)
    {
        await _helperTurn.WaitAsync();
        try
        {
            var said = await Task.Run(() => _cable.StartHelper(serial, Environment.MachineName, host));
            LocalLog.Add(said.Host is null
                ? $"The phone's helper was not started: {said.Answer}"
                : $"The phone's helper stands at {said.Host}:{said.Port}{(said.Keep ? ", and is kept until the phone restarts" : "")}");
            if (said.Host is null) return null;
            // It may stand on a network this PC is not on.
            var reachable = await Task.Run(() => Answers(said.Host, AdbCable.PhonePairingPort));
            if (!reachable) LocalLog.Add("This PC cannot reach it on the network; staying on the cable");
            return (said.Host, said.Port, reachable);
        }
        finally
        {
            _helperTurn.Release();
        }
    }

    /// <summary>
    /// The same for a phone that says it is blocked, if it happens to be on the cable.
    /// Starts no adb server. False when the phone is not there, so it was not asked.
    /// </summary>
    public async Task<bool> HelpBlockedPhoneAsync(string model, string host)
    {
        if (await Task.Run(() => _cable.FindReady(model)) is not { } phone) return false;
        await StartHelperAsync(phone.Serial, host);
        return true;
    }

    private static bool Answers(string host, int port)
    {
        try
        {
            using var client = new System.Net.Sockets.TcpClient(System.Net.Sockets.AddressFamily.InterNetwork);
            return client.ConnectAsync(host, port).Wait(TimeSpan.FromSeconds(3));
        }
        catch (AggregateException)
        {
            return false;
        }
    }

    /// <summary>
    /// Removes the forwards this app made, if any. With <paramref name="only"/>, just
    /// that link's, so an attempt that was given up cannot close its successor's.
    /// </summary>
    public Task CloseCableAsync(AdbCable.Link? only = null)
    {
        AdbCable.Link? link;
        if (only is null)
        {
            Interlocked.Increment(ref _cableTurn);
            link = Interlocked.Exchange(ref _cableLink, null);
        }
        else
        {
            Interlocked.CompareExchange(ref _cableLink, null, only);
            link = only;
        }
        return link is null ? Task.CompletedTask : Task.Run(() => _cable.Close(link));
    }

    /// <summary>Why the USB cable could not stand in for the network that <see cref="ErrorCode"/> is about, or null.</summary>
    public string? CableError { get; private set; }

    private enum Probe { Ok, Refused, Unreachable }

    /// <summary>Call once at startup, before any UI: undo a crashed session's proxy or persistent kill-switch.</summary>
    public bool RecoverIfCrashed()
    {
        var recovered = _session.RecoverIfCrashed();
        if (recovered) LocalLog.Add("Recovered proxy from a previous crash");
        ShutdownRecoveryHook.Disarm();

        if (_lockdown.Armed)
        {
            if (_lockdown.Clear())
            {
                LocalLog.Add("Cleared persistent kill-switch filters from a previous crash");
                recovered = true;
            }
            else
            {
                LocalLog.Add("Could not clear persistent kill-switch filters from a previous crash");
                // This PC has no internet and only Disconnect gives it back.
                Fail("ERR_WG_LOCKDOWN_LEFT");
            }
        }

        return recovered;
    }

    /// <summary>Full pairing flow from a decoded payload. Runs the blocking parts off the UI thread.</summary>
    public async Task ConnectAsync(QrPayload payload)
    {
        if (payload.Mode == QrPayload.ModeWireguard)
        {
            await ConnectFullModeAsync(payload);
            return;
        }
        if (payload.Mode != QrPayload.ModeSocks5)
        {
            Fail("ERR_QR_NEWER_VERSION");
            return;
        }
        if (!Dispatch("start", payload)) return;
        LocalLog.Add($"Connecting to {payload.Host}:{payload.Port}");

        // Actionable before we touch the system: are we even on the phone's network?
        // Enumerating adapters can throw on machines with flaky VPN/TAP or
        // Hyper-V adapters, and this runs under an async void event handler —
        // an escaping exception would take the whole app down on Connect.
        bool onLocalSubnet;
        try
        {
            onLocalSubnet = await Task.Run(() => NetworkCheck.IsHostOnLocalSubnet(payload.Host));
        }
        catch (Exception ex)
        {
            // Undecidable is not the same as wrong: nothing has been touched yet,
            // so let the connection attempt proceed and let the probe judge it.
            LocalLog.Add($"Subnet check failed ({ex.GetType().Name}); continuing");
            onLocalSubnet = true;
        }
        if (!onLocalSubnet)
        {
            LocalLog.Add("Host is not on any local subnet");
            Fail("ERR_WRONG_NETWORK");
            return;
        }

        ProxySession.Result applied;
        try
        {
            applied = await ConnectLocked(payload.Host, payload.Port);
        }
        catch (Exception ex)
        {
            // A registry/file hiccup during apply must not crash the app; undo and surface.
            LocalLog.Add($"Proxy apply threw: {ex.Message}");
            try { await DisconnectLocked(); } catch { }
            Fail("ERR_PROXY_APPLY_FAILED");
            return;
        }
        if (!applied.Ok)
        {
            LocalLog.Add($"Proxy apply failed: {applied.ErrorCode}");
            Fail(applied.ErrorCode!);
            return;
        }
        // A concurrent Disconnect may have moved us back to Idle after the proxy
        // was applied; if so, undo it rather than leaving the proxy on with an
        // Idle UI (silent, unrecoverable-from-the-window proxy leak).
        if (!Dispatch("ready"))
        {
            try { await DisconnectLocked(); } catch { }
            return;
        }

        var probe = await Task.Run(() => ProbePhone(payload.Host, payload.Port));
        if (probe != Probe.Ok)
        {
            try { await DisconnectLocked(); } catch { } // roll back before surfacing
            var code = probe == Probe.Refused ? "ERR_FIREWALL_BLOCKED" : "ERR_HOST_UNREACHABLE";
            LocalLog.Add($"Initial probe failed → {code}");
            Fail(code);
            return;
        }
        if (!Dispatch("clientConnected"))
        {
            try { await DisconnectLocked(); } catch { }
            return;
        }
        LocalLog.Add("Connected");
        // From here until a clean disconnect, an abrupt end (sign-out, shutdown,
        // taskkill, a killed upgrade) would strand the system proxy. Arm the
        // recovery hook so the next sign-in undoes it even if this process never
        // runs its own cleanup.
        ShutdownRecoveryHook.Arm();
        StartSupervisor(payload);
    }

    /// <summary>Rollback with verification (AC1.4); state reflects the outcome truthfully.</summary>
    public async Task DisconnectAsync()
    {
        Volatile.Read(ref _attempt).Cancel();
        try
        {
            await StopSessionAsync();
        }
        finally
        {
            // Last: Exit waits a few seconds, and they belong to the tunnel and its filters.
            await CloseCableAsync();
        }
    }

    private async Task StopSessionAsync()
    {
        StopSupervisor();

        // Full Mode first: if a tunnel is up, that is what "connected" meant,
        // and no proxy was ever applied to roll back.
        // Also when the helper has died and left the kill switch's filters: that
        // PC is offline until they are removed.
        if (_tunnel.IsRunning || _lockdown.Armed)
        {
            WgTunnelSession.Result stopped;
            try
            {
                stopped = await TunnelDisconnectLocked();
            }
            catch (Exception ex)
            {
                LocalLog.Add($"Tunnel stop threw: {ex.Message}");
                Fail("ERR_WG_STOP_FAILED");
                return;
            }
            if (stopped.Ok)
            {
                LocalLog.Add("Disconnected (Full Mode)");
                if (!Dispatch("stop")) Dispatch("dismiss");
            }
            else
            {
                LocalLog.Add($"Tunnel would not stop: {stopped.ErrorCode}");
                Fail(stopped.ErrorCode!);
            }
            return;
        }

        ProxySession.Result result;
        try
        {
            result = await DisconnectLocked();
        }
        catch (Exception ex)
        {
            LocalLog.Add($"Disconnect threw: {ex.Message}");
            Fail("ERR_ROLLBACK_INCOMPLETE");
            return;
        }
        if (result.Ok)
        {
            ShutdownRecoveryHook.Disarm();
            LocalLog.Add("Disconnected");
            // "stop" is legal from Connected; a retry from the Error surface
            // (ERR_ROLLBACK_INCOMPLETE) clears via "dismiss" instead.
            if (!Dispatch("stop")) Dispatch("dismiss");
        }
        else
        {
            LocalLog.Add($"Rollback incomplete: {result.ErrorCode}");
            Fail(result.ErrorCode!);
        }
    }

    /// <summary>
    /// Full Mode (ADR-0008): a WireGuard tunnel to the phone instead of a
    /// system proxy.
    ///
    /// Shorter than the Fast Mode path above, and the difference is real rather
    /// than cosmetic. Relay changes nothing on this machine here — the adapter
    /// and its routes belong to the tunnel process and vanish with it — so
    /// there is no snapshot to take, no rollback to verify, and no recovery
    /// hook to arm against a crash.
    ///
    /// There is no probe because the tunnel reports ready only after a real
    /// WireGuard handshake, which is a stronger statement than "something
    /// answered on that port". That was written before it was true: the client
    /// used to print READY as soon as the adapter existed, so this said
    /// "Connected (Full Mode)" over a tunnel whose peer had never answered, and
    /// — with no probe and no supervision, on the strength of this very comment
    /// — went on saying it. The client now waits for the handshake, and
    /// <see cref="StartTunnelWatch"/> keeps watching afterwards.
    /// </summary>
    private async Task ConnectFullModeAsync(QrPayload payload)
    {
        if (payload.Wg is null)
        {
            // The decoder rejects this already; belt and braces, because the
            // alternative is a NullReferenceException inside the tunnel.
            Fail("ERR_QR_INVALID");
            return;
        }
        if (!Dispatch("start", payload)) return;
        CableError = null;
        if (Interlocked.Exchange(ref _waitingWired, 1) == 0) _tunnel.WaitingForPhone += () =>
        {
            WindowsMayAsk = false;
            // Always said: it is also from now on that the tunnel can be led to a phone that has moved.
            StateChanged?.Invoke();
        };
        var attempt = new CancellationTokenSource();
        Volatile.Write(ref _attempt, attempt);
        bool Cancelled() => attempt.IsCancellationRequested;
        SetWindowsMayAsk(await Task.Run(() => !PermissionOnce.IsEnabled() ||
            ServiceTunnel.Me() is not { } me || !ServiceTunnel.IsReady(TunnelExecutablePath, me)));

        var overCable = string.Equals(payload.Transport, QrPayload.TransportAdb, StringComparison.OrdinalIgnoreCase)
            || payload.Host == "127.0.0.1";
        if (overCable)
        {
            // Already open when the code or the button led here; not when a QR did.
            if (Volatile.Read(ref _cableLink) is null &&
                (await OpenCableAsync()).ErrorCode is { } reason)
            {
                if (!Cancelled()) Fail(reason);
                return;
            }
            LocalLog.Add("Full Mode: over the USB cable");
        }
        else if (string.Equals(payload.Transport, QrPayload.TransportWifiDirect, StringComparison.OrdinalIgnoreCase))
        {
            LocalLog.Add($"Full Mode (Wi-Fi Direct): dialling {payload.Host}:{payload.Port}");
        }
        else
        {
            LocalLog.Add($"Full Mode: dialling {payload.Host}:{payload.Port}");
        }

        WgTunnelSession.Result started;
        var starting = System.Diagnostics.Stopwatch.StartNew();
        try
        {
            started = await TunnelConnectLocked(payload.Wg, payload.Host, attempt.Token, overCable ? Volatile.Read(ref _cableLink)?.TunnelEndpoint : null);

            // The keys are good and the network is what failed, so the same keys go
            // over the cable: the phone does not have to ask again. Another phone there
            // cannot answer them, so one without a name (the long code) is tried too.
            if (started.ErrorCode == "ERR_WG_NO_HANDSHAKE" && !overCable && !Cancelled())
            {
                var opened = await OpenCableAsync(payload.Name);
                CableError = opened.ErrorCode;
                if (opened.Link is { } link && !Cancelled())
                {
                    LocalLog.Add("No answer over the network; trying the USB cable");
                    payload = payload with { Host = "127.0.0.1", Transport = QrPayload.TransportAdb };
                    lock (_gate) { if (StateName == "Preparing") Payload = payload; }
                    SetTryingCable(true);
                    started = await TunnelConnectLocked(payload.Wg!, payload.Host, attempt.Token, link.TunnelEndpoint);
                }
            }
        }
        catch (Exception ex)
        {
            LocalLog.Add($"Tunnel start threw: {ex.Message}");
            if (!Cancelled()) Fail("ERR_WG_START_FAILED");
            return;
        }
        finally
        {
            SetTryingCable(false);
        }
        if (Cancelled())
        {
            // Disconnect owns the state, the tunnel and the cable from here. Another
            // attempt may be up by now, and stopping "the tunnel" would stop that one.
            return;
        }
        if (!started.Ok)
        {
            LocalLog.Add($"Tunnel did not start: {started.ErrorCode} after {starting.Elapsed.TotalSeconds:F1} s{(started.Detail is { } why ? $" ({why})" : "")}");
            Fail(started.ErrorCode!);
            return;
        }

        // A concurrent Disconnect may have moved us back to Idle while the
        // adapter was coming up. Leaving it running would route the machine
        // through a tunnel the UI says nothing about.
        if (!Dispatch("ready"))
        {
            try { await TunnelDisconnectLocked(); } catch { }
            await CloseCableAsync();
            return;
        }
        // And then say so. The state machine's Connected is what the whole UI is
        // a projection of, and Full Mode stopped one transition short of it --
        // "ready" only reaches Advertising. So the tunnel came up, carried real
        // traffic, and the window sat on "Connecting…" with a Cancel button for
        // as long as you cared to look at it.
        //
        // It survived because the log line below says "Connected" and that is
        // what everyone read, while the screen -- which has no UI automation on
        // any runner, and needs a real elevation prompt to reach at all -- said
        // something else entirely.
        //
        // One client, always: the tunnel has exactly one peer (ADR-0009).
        if (!Dispatch("clientConnected"))
        {
            try { await TunnelDisconnectLocked(); } catch { }
            await CloseCableAsync();
            return;
        }
        LocalLog.Add("Connected (Full Mode)");
        if (!string.IsNullOrWhiteSpace(payload.Wg.DohUrl))
        {
            LocalLog.Add($"Encrypted DNS-over-HTTPS active on phone ({payload.Wg.DohUrl})");
        }
        if (!string.IsNullOrWhiteSpace(payload.Wg.ClientIpv6))
        {
            LocalLog.Add($"Dual-stack IPv6 tunnel assigned ({payload.Wg.ClientIpv6})");
        }
        // Said every time, not once: a person who turned leak protection on is
        // entitled to know it did not happen, and the log is what the
        // diagnostic report carries to whoever reads the bug.
        if (_tunnel.LeakProtectionUnavailable)
        {
            LocalLog.Add("Leak protection NOT active — DNS and IPv6 can leave outside the tunnel");
        }
        StartTunnelWatch();
    }

    /// <summary>
    /// Full Mode's liveness, which nothing used to check.
    ///
    /// The tunnel process exits when its peer stops handshaking, and the adapter
    /// goes with it, so the process being gone *is* "the tunnel is dead" — one
    /// signal rather than two that can disagree. No reconnect schedule here, and
    /// that is deliberate: the phone mints fresh keys every time sharing
    /// restarts, so the configuration this session was built from cannot be
    /// dialled again. Re-pairing is the only honest recovery, and saying so
    /// beats retrying five times against keys that no longer exist.
    /// </summary>
    private void StartTunnelWatch()
    {
        // The tunnel outlives a quiet phone, for a minute and with the kill switch on
        // for good, so the process is still there and the loop below has nothing to
        // see. This is how that state reaches the screen instead: as Reconnecting,
        // which is what it is -- WireGuard keeps trying, and the same session coming
        // back resumes with nothing pressed.
        if (Interlocked.Exchange(ref _peerEventsWired, 1) == 0)
        {
            _tunnel.PeerLostChanged += lost =>
            {
                if (StateName != "Connected") return;
                LocalLog.Add(lost
                    ? "The phone stopped answering — waiting for it to come back"
                    : "The phone is answering again");
                SetReconnecting(lost);
            };
            _tunnel.NetworkChanged += () =>
                LocalLog.Add("The phone's internet takes another way now; names are looked up again");
        }
        StopSupervisor();
        var watch = new CancellationTokenSource();
        _supervisor = watch;
        _ = Task.Run(async () =>
        {
            try
            {
                while (!watch.IsCancellationRequested)
                {
                    await Task.Delay(TunnelWatchInterval, watch.Token).ConfigureAwait(false);
                    if (_tunnel.IsRunning)
                    {
                        if (Volatile.Read(ref _cableLink) is { } link && _cable.Restore(link))
                            LocalLog.Add("The USB cable is back; its port is open again");
                        continue;
                    }
                    if (_tunnel.PhoneStopped)
                    {
                        LocalLog.Add("The tunnel stopped — the phone stopped sharing");
                        Fail("ERR_PHONE_STOPPED");
                        return;
                    }
                    LocalLog.Add("The tunnel stopped — the phone is no longer answering");
                    Fail("ERR_CONNECTION_LOST");
                    return;
                }
            }
            catch (OperationCanceledException)
            {
                // Disconnect cancelled us; that is the ordinary way out.
            }
        }, watch.Token);
    }

    /// <summary>
    /// What a report has to say about a session that is "Connected" and carries
    /// nothing (#204, #207, #185): Connected only means the phone answered a handshake.
    /// Blocks for up to two seconds. The ping stays inside the tunnel, where the phone
    /// itself answers it, and Windows' verdict is one it has already reached.
    /// </summary>
    public IReadOnlyList<(string Name, string Value)> SessionFacts()
    {
        var facts = new List<(string, string)>
        {
            ("Account", AccountKind()),
            ("Guards", $"leak protection {(LeakProtectionUnavailable ? "failed" : OnOff(LeakProtection.IsEnabled()))}, " +
                $"kill switch {OnOff(KillSwitch.IsEnabled())}, block local network {OnOff(LeakExclusions.LoadOrDefault().BlockLan)}, " +
                $"block UDP {OnOff(LeakExclusions.LoadOrDefault().BlockUdp)}"),
        };
        if (!_tunnel.IsRunning) return facts;
        facts.Add(("Tunnel", LatestTunnelStats is { } s ? $"{s.RxBytes} bytes in, {s.TxBytes} bytes out" : "no counters yet"));
        facts.Add(("Phone", PingThePhone()));
        facts.Add(("Internet", WindowsVerdict()));
        return facts;

        static string OnOff(bool on) => on ? "on" : "off";
    }

    /// <summary>Whether Yes on the elevation prompt is enough, or it asks for someone else's password.</summary>
    private static string AccountKind()
    {
        try
        {
            using var me = System.Security.Principal.WindowsIdentity.GetCurrent();
            // Before elevation an administrator holds the group as deny-only, which
            // IsInRole does not count and the claims do.
            return me.Claims.Any(c => c.Value == "S-1-5-32-544") ? "administrator" : "standard user";
        }
        catch (Exception ex) { return $"unknown ({ex.GetType().Name})"; }
    }

    private static string PingThePhone()
    {
        try
        {
            using var ping = new System.Net.NetworkInformation.Ping();
            var reply = ping.Send(WgClientConfig.ServerTunnelAddress, 2000);
            return reply.Status == System.Net.NetworkInformation.IPStatus.Success
                ? $"answers inside the tunnel in {reply.RoundtripTime} ms"
                : $"does not answer inside the tunnel ({reply.Status})";
        }
        catch (Exception ex) { return $"could not be asked ({ex.GetBaseException().GetType().Name})"; }
    }

    private static string WindowsVerdict()
    {
        try
        {
            var level = Windows.Networking.Connectivity.NetworkInformation.GetInternetConnectionProfile()?.GetNetworkConnectivityLevel();
            return $"Windows says {level?.ToString() ?? "there is no connection"}";
        }
        catch (Exception ex) { return $"unknown ({ex.GetType().Name})"; }
    }

    private int _peerEventsWired;

    /// <summary>How often the tunnel is checked for having gone.</summary>
    private static readonly TimeSpan TunnelWatchInterval = TimeSpan.FromSeconds(2);

    /// <summary>
    /// Points a live tunnel at the phone's new address
    /// (/shared/pairing-beacon.md → "Following a phone that changes address").
    ///
    /// Only ever called with a beacon carrying the code this session paired
    /// with, which — because a code is drawn once per sharing session and keys
    /// are discarded when sharing stops — means the same session at a new
    /// lease. A different session would have killed this tunnel on its way out,
    /// so still being Connected is what rules that case out.
    ///
    /// The payload's address moves with it: it is what the connected screen
    /// shows, and a screen naming an address the tunnel no longer uses is worse
    /// than one naming none.
    /// </summary>
    public async Task RoamAsync(string host, int port)
    {
        // Also before the first answer: a phone that just goes over to its helper gives none at its old port.
        if (StateName is not ("Connected" or "Preparing") || Payload is null) return;
        if (Payload.Host == host && Payload.Port == port) return;
        // On the cable on purpose: the phone's beacons describe the network it left.
        if (Payload.Transport == QrPayload.TransportAdb) return;

        var from = $"{Payload.Host}:{Payload.Port}";
        bool moved;
        try
        {
            // While it connects the lock is held until the phone has answered, which this may be needed for.
            var connecting = StateName == "Preparing";
            moved = await Task.Run(() =>
            {
                if (connecting) return !TryingCable && _tunnel.Roam(host, port);
                lock (_sessionLock) return _tunnel.Roam(host, port);
            });
        }
        catch (Exception ex)
        {
            LocalLog.Add($"Could not follow the phone to {host}:{port}: {ex.Message}");
            return;
        }
        if (!moved)
        {
            LocalLog.Add($"Could not follow the phone to {host}:{port}");
            return;
        }

        lock (_gate)
        {
            // Re-checked under the lock: a Disconnect may have landed while the
            // write was in flight, and rewriting the payload afterwards would
            // leave the next screen describing a tunnel that is gone.
            if (StateName is not ("Connected" or "Preparing" or "Advertising") || Payload is null) return;
            Payload = Payload with { Host = host, Port = port };
        }
        LocalLog.Add($"The phone moved from {from} to {host}:{port}; the tunnel followed");
        StateChanged?.Invoke();
    }

    public void DismissError() => Dispatch("dismiss");

    /// <summary>True when a tunnel that died has left the kill switch blocking this PC.</summary>
    public bool LockdownLeft => _lockdown.Armed && !_tunnel.IsRunning;

    // All ProxySession IO goes through these so a user Disconnect and the
    // reconnect supervisor can never touch the registry/backup concurrently.
    private Task<ProxySession.Result> ConnectLocked(string host, int port) =>
        Task.Run(() => { lock (_sessionLock) return _session.Connect(host, port); });

    private Task<ProxySession.Result> DisconnectLocked() =>
        Task.Run(() => { lock (_sessionLock) return _session.Disconnect(); });

    // Full Mode's tunnel shares the same lock: a user Disconnect and anything
    // else touching the session must not overlap, exactly as for the proxy.
    private Task<WgTunnelSession.Result> TunnelConnectLocked(
        WgParams wg,
        string host,
        CancellationToken cancel,
        string? wgTcpBridgeEndpoint = null) =>
        Task.Run(() =>
        {
            lock (_sessionLock)
            {
                var blockLeaks = LeakProtection.IsEnabled();
                var hold = KillSwitch.IsEnabled();
                var exclusions = LeakExclusions.LoadOrDefault(log: LocalLog.Add);
                var prefs = ClientPreferences.LoadOrDefault(warn: LocalLog.Add);
                if (prefs.CustomDnsOverride == host)
                {
                    // Its route into the tunnel would take the tunnel's own packets too.
                    LocalLog.Add($"The custom DNS ({host}) is the phone itself; using the phone's DNS setting instead");
                    prefs = prefs with { CustomDnsOverride = null };
                }
                var effectiveWg = prefs.ApplyTo(wg);
                if (!string.IsNullOrWhiteSpace(prefs.CustomDnsOverride))
                {
                    LocalLog.Add($"Using custom in-tunnel DNS override ({prefs.CustomDnsOverride})");
                }
                if (!prefs.EnableIpv6Tunnel && !string.IsNullOrWhiteSpace(wg.ClientIpv6))
                {
                    LocalLog.Add("Dual-stack IPv6 disabled in client preferences; staying IPv4-only");
                }
                if (hold) LocalLog.Add("Kill switch on — if the phone stops answering, traffic is held, not sent around the tunnel");
                return _lockdown.Connect(blockLeaks && hold && exclusions.PersistKillSwitch, persist =>
                {
                    var result = _tunnel.Connect(
                        effectiveWg,
                        host,
                        blockLeaks,
                        hold,
                        exclusions with { PersistKillSwitch = persist },
                        wgTcpBridgeEndpoint,
                        emitStats: true,
                        cancel);
                    return new(result, _tunnel.HelperDied);
                });
            }
        });

    private Task<WgTunnelSession.Result> TunnelDisconnectLocked() =>
        Task.Run(() =>
        {
            lock (_sessionLock)
            {
                return _lockdown.Disconnect(() => new(_tunnel.Disconnect(), _tunnel.HelperDied));
            }
        });

    // --- reconnect supervisor (ADR-0007) -------------------------------------

    private void StartSupervisor(QrPayload payload)
    {
        StopSupervisor();
        var cts = new CancellationTokenSource();
        lock (_gate) { _supervisor = cts; }
        _ = SuperviseAsync(payload, cts.Token);
    }

    private void StopSupervisor()
    {
        // Swap the field out under the lock and operate on the local so a
        // concurrent Start/Stop can't Cancel-after-Dispose or double-dispose.
        CancellationTokenSource? cts;
        lock (_gate) { cts = _supervisor; _supervisor = null; }
        if (cts is null) return;
        try { cts.Cancel(); } catch { }
        cts.Dispose();
    }

    private async Task SuperviseAsync(QrPayload payload, CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                await Task.Delay(SupervisePollMs, token);
                if (StateName != "Connected") return;
                if (await Task.Run(() => ProbePhone(payload.Host, payload.Port)) == Probe.Ok) continue;

                // Brief drop: keep the proxy applied and retry on the bounded schedule.
                LocalLog.Add("Connection lost — reconnecting");
                SetReconnecting(true);
                var recovered = false;
                for (var i = 0; i < ReconnectPolicy.AttemptDelaysMs.Count; i++)
                {
                    await Task.Delay(ReconnectPolicy.AttemptDelaysMs[i], token);
                    if (await Task.Run(() => ProbePhone(payload.Host, payload.Port)) == Probe.Ok)
                    {
                        LocalLog.Add($"Recovered after attempt {i + 1}");
                        recovered = true;
                        break;
                    }
                }
                SetReconnecting(false);
                if (!recovered)
                {
                    // If the user already asked to disconnect, that path owns teardown.
                    if (token.IsCancellationRequested) return;
                    LocalLog.Add("Reconnect budget exhausted");
                    ProxySession.Result rollback;
                    try
                    {
                        rollback = await DisconnectLocked(); // now roll back
                    }
                    catch (Exception ex)
                    {
                        // This is a fire-and-forget task: an exception here used to
                        // vanish as an unobserved task fault, leaving the proxy
                        // applied, the phone gone and the UI still saying
                        // "Connected" — the app lying about the state of the
                        // machine. Surface it as the actionable error instead.
                        LocalLog.Add($"Rollback after connection loss threw: {ex.Message}");
                        Fail("ERR_ROLLBACK_INCOMPLETE");
                        return;
                    }
                    Fail(rollback.Ok ? "ERR_CONNECTION_LOST" : rollback.ErrorCode!);
                    if (rollback.Ok) ShutdownRecoveryHook.Disarm();
                    return;
                }
            }
        }
        catch (OperationCanceledException)
        {
            // Normal on Disconnect/Exit.
        }
        catch (Exception ex)
        {
            // Nothing else observes this task, so an escape would be silent.
            LocalLog.Add($"Reconnect supervisor failed: {ex.Message}");
            Fail("ERR_CONNECTION_LOST");
        }
    }

    /// <summary>SOCKS5 handshake probe; distinguishes an actively refused port from an unreachable host.</summary>
    private static Probe ProbePhone(string host, int port)
    {
        try
        {
            using var client = new TcpClient();
            if (!client.ConnectAsync(host, port).Wait(TimeSpan.FromSeconds(5)))
            {
                return Probe.Unreachable; // timed out — not on the network / phone gone
            }
            var stream = client.GetStream();
            stream.WriteTimeout = 3000;
            stream.ReadTimeout = 3000;
            stream.Write([0x05, 0x01, 0x00]); // VER, 1 method, no-auth
            var reply = new byte[2];
            var read = stream.Read(reply, 0, 2);
            return read == 2 && reply[0] == 0x05 && reply[1] == 0x00 ? Probe.Ok : Probe.Unreachable;
        }
        catch (AggregateException ae) when (ae.InnerException is SocketException se)
        {
            return se.SocketErrorCode == SocketError.ConnectionRefused ? Probe.Refused : Probe.Unreachable;
        }
        catch (SocketException se)
        {
            return se.SocketErrorCode == SocketError.ConnectionRefused ? Probe.Refused : Probe.Unreachable;
        }
        catch (Exception)
        {
            return Probe.Unreachable;
        }
    }

    private void SetTryingCable(bool trying)
    {
        if (TryingCable == trying) return;
        TryingCable = trying;
        StateChanged?.Invoke();
    }

    private void SetReconnecting(bool active)
    {
        lock (_gate) Reconnecting = active;
        StateChanged?.Invoke();
    }

    private void Fail(string code)
    {
        _ = CloseCableAsync();
        lock (_gate)
        {
            Reconnecting = false;
            // "failure" is legal from Preparing/Advertising/Connected; from Idle
            // (e.g. an invalid scan) move Idle -> start first so the error shows.
            if (!ConnectionRules.CanTransition(StateName, "failure") &&
                ConnectionRules.CanTransition(StateName, "start"))
            {
                StateName = ConnectionRules.Target(StateName, "start")!;
            }
            if (ConnectionRules.CanTransition(StateName, "failure"))
            {
                StateName = ConnectionRules.Target(StateName, "failure")!;
                ErrorCode = code;
            }
        }
        StateChanged?.Invoke();
    }

    private bool Dispatch(string @event, QrPayload? payload = null)
    {
        lock (_gate)
        {
            var target = ConnectionRules.Target(StateName, @event);
            if (target is null) return false;
            StateName = target;
            if (payload is not null) Payload = payload;
            if (target is "Idle") { Payload = null; ErrorCode = null; Reconnecting = false; }
            if (@event is "dismiss") ErrorCode = null;
        }
        StateChanged?.Invoke();
        return true;
    }

    private const int SupervisePollMs = 4000;
}
