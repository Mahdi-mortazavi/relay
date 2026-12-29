using System.Diagnostics;

namespace Relay.Core;

/// <summary>
/// Runs Full Mode's tunnel: starts <c>relaywg-client.exe</c>, hands it the
/// configuration, and stops it again.
///
/// The tunnel lives in a child process because creating a WinTun adapter and
/// changing routes needs Administrator, and Relay is a per-user install that
/// never asks for it anywhere else (ADR-0005, ADR-0008). This class is the
/// whole of the app's dealings with that privilege: everything above it works
/// in terms of "connected" and "disconnected".
///
/// Kept out of <c>Relay.App</c> and free of any UI type so it can be tested
/// against a stub process on a machine with no adapter and no elevation. What
/// only a real Windows machine can prove — that the adapter comes up and
/// carries traffic — is proven by the client's own test, on a runner.
/// </summary>
public sealed class WgTunnelSession(WgTunnelSession.IProcessHost processHost)
{
    /// <summary>Error codes are the stable identifiers from docs/errors.md.</summary>
    public sealed record Result(bool Ok, string? ErrorCode = null, string? Detail = null)
    {
        public static readonly Result Success = new(true);
        /// <param name="cause">What was thrown, for the log: the code alone hides it.</param>
        public static Result Fail(string code, Exception? cause = null) => new(false, code, Describe(cause));

        private static string? Describe(Exception? cause) => cause?.GetBaseException() switch
        {
            null => null,
            System.ComponentModel.Win32Exception windows => $"Windows error {windows.NativeErrorCode}",
            var other => other.Message,
        };
    }

    /// <summary>
    /// The child process, behind an interface so the lifecycle can be tested
    /// without one. A test that has to launch a real elevated process to check
    /// "what happens when the person clicks No on the UAC prompt" is a test
    /// nobody can run.
    /// </summary>
    public interface IProcessHost
    {
        /// <summary>
        /// Starts the tunnel process. Throws <see cref="ElevationDeclined"/> if
        /// the person dismissed the UAC prompt.
        /// </summary>
        IProcessHandle Start(string arguments);
    }

    public interface IProcessHandle : IDisposable
    {
        /// <summary>Writes a line to the child's stdin.</summary>
        void WriteLine(string line);

        /// <summary>
        /// Reads one line of the child's stdout. Null means end of stream — the
        /// child is gone. An empty string means "nothing yet"; implementations
        /// must not block indefinitely, because the caller's timeout is only
        /// re-checked between calls.
        /// </summary>
        string? ReadLine();

        /// <summary>Closes stdin, which is how the child is asked to stop.</summary>
        void CloseInput();

        /// <summary>Waits for exit; false if it did not within the timeout.</summary>
        bool WaitForExit(TimeSpan timeout);

        /// <summary>Last resort when it will not leave on its own.</summary>
        void Kill();

        bool HasExited { get; }

        /// <summary>Only meaningful once it has exited.</summary>
        int ExitCode { get; }
    }

    /// <summary>Thrown when the person answered No to the elevation prompt.</summary>
    public sealed class ElevationDeclined(Exception? inner = null)
        : Exception("The elevation prompt was declined", inner);

    /// <summary>
    /// Thrown when Windows refuses to elevate anything from where Relay is
    /// installed, so no prompt is ever shown.
    ///
    /// Seen on a real machine: %LOCALAPPDATA%\Programs was a junction to another
    /// drive, and the elevation broker -- which runs as SYSTEM and resolves the
    /// path itself -- returned ERROR_PATH_NOT_FOUND for every executable behind
    /// it, Relay.App.exe included. The same binary copied outside the junction
    /// elevated normally.
    ///
    /// Its own error because nothing the user could do about a tunnel failure
    /// helps here: the install location is the problem, and no amount of closing
    /// other VPNs will change it.
    /// </summary>
    public sealed class ElevationUnavailable(Exception? inner = null)
        : Exception("Windows would not elevate from this location", inner);

    /// <summary>What the client prints once traffic can flow — i.e. once the peer has handshaked.</summary>
    public const string ReadyLine = "READY";

    /// <summary>
    /// What the client prints when the adapter came up but the peer never
    /// answered. Its own code because the next action differs from a tunnel
    /// that would not start: the QR is stale and needs rescanning, since the
    /// phone mints fresh keys every time sharing restarts.
    /// </summary>
    public const string NoHandshakeLine = "NO-HANDSHAKE";

    /// <summary>Ends the configuration without closing stdin. Must match the client.</summary>
    public const string ConfigTerminator = "END-CONFIG";

    /// <summary>
    /// Prefix of the line that moves the tunnel to the phone's new address.
    /// Must match the client.
    /// </summary>
    public const string EndpointPrefix = "ENDPOINT ";

    /// <summary>What the client takes to stop closing the paths around the tunnel.</summary>
    public const string DisableLeakBlockArgument = "-block-leaks=false";

    /// <summary>Opt out of fail-closed abort when WFP filter installation fails.</summary>
    public const string DisableStrictLeakBlockArgument = "-strict-leak-block=false";

    /// <summary>Exclusion: allow RFC1918 and link-local IPv4 LAN traffic.</summary>
    public const string AllowLanArgument = "-allow-lan";

    /// <summary>Exclusion: allow Relay UI UDP port 47654 discovery/roaming beacons.</summary>
    public const string AllowDiscoveryArgument = "-allow-discovery";

    /// <summary>Exclusion: comma-separated CIDR prefixes permitted outside the tunnel.</summary>
    public const string ExcludeCidrsArgument = "-exclude-cidrs";

    /// <summary>Refuse UDP inside the tunnel, except lookups.</summary>
    public const string BlockUdpArgument = "-block-udp";

    /// <summary>With <see cref="HoldOnLossArgument"/>, persist WFP lockdown across crashes.</summary>
    public const string PersistKillSwitchArgument = "-persist-killswitch";

    /// <summary>Clears any persisted Relay WFP kill-switch filters and exits.</summary>
    public const string ClearKillSwitchArgument = "-clear-killswitch";

    /// <summary>Sent on intentional teardown so a persistent kill switch knows to disarm.</summary>
    public const string DisconnectCommand = "DISCONNECT";

    /// <summary>
    /// Printed by the client when it could not close the paths around the
    /// tunnel. It always can't today — see the long comment in the client — and
    /// the point of carrying it over the pipe rather than to stderr is that the
    /// app must never show "protected" over a tunnel that is not.
    /// </summary>
    public const string LeakProtectionFailedLine = "LEAK-PROTECTION-FAILED";

    /// <summary>
    /// Printed by the client when Windows' filter service is off, so that it could not
    /// look for an earlier kill switch. One that is stored there is back with the service.
    /// </summary>
    public const string LockdownUncheckedLine = "LOCKDOWN-UNCHECKED";

    /// <summary>
    /// The helper's exit code when a kill switch may still be in Windows. Its
    /// other half is <c>exitFiltersLeft</c> in <c>wg/cmd/relaywg-client/main.go</c>.
    /// </summary>
    public const int FiltersLeftExitCode = 3;

    /// <summary>
    /// The helper's exit code when it failed or was cancelled, and removed what it had made.
    /// Its other half is <c>exitCleanFailure</c> in <c>wg/cmd/relaywg-client/main.go</c>.
    /// </summary>
    public const int CleanFailureExitCode = 4;

    /// <summary>
    /// The kill switch (#165): the client keeps the tunnel, and with it the
    /// machine's default route, when the phone stops answering, so nothing
    /// leaves by the Wi-Fi adapter instead. Must match the client's flag.
    /// </summary>
    public const string HoldOnLossArgument = "-hold-on-loss";

    /// <summary>Printed when the phone stops answering. Must match the client.</summary>
    public const string PeerLostLine = "PEER-LOST";

    /// <summary>Printed when the phone answers again. Must match the client.</summary>
    public const string PeerBackLine = "PEER-BACK";

    /// <summary>Printed when the phone says that it has stopped sharing, just before the client ends.</summary>
    public const string PeerStoppedLine = "PEER-STOPPED";

    /// <summary>Printed when the phone's internet takes another way, and names have been forgotten for it.</summary>
    public const string NetworkChangedLine = "NETWORK-CHANGED";

    /// <summary>Optional dual-stack IPv6 tunnel address (e.g. fd13:37::2/128).</summary>
    public const string Address6Argument = "-address6";

    /// <summary>Optional dual-stack IPv6 routes (e.g. ::/0).</summary>
    public const string Routes6Argument = "-routes6";

    /// <summary>Optional dual-stack IPv6 DNS server.</summary>
    public const string Dns6Argument = "-dns6";

    /// <summary>Optional WireGuard-over-TCP loopback/ADB bridge endpoint (e.g. 127.0.0.1:51821).</summary>
    public const string WgTcpBridgeArgument = "-wg-tcp-bridge";

    /// <summary>Ask the client to emit periodic STATS rx=<bytes> tx=<bytes> telemetry lines.</summary>
    public const string EmitStatsArgument = "-emit-stats";

    /// <summary>Prefix of periodic byte-counter telemetry emitted when <see cref="EmitStatsArgument"/> is set.</summary>
    public const string StatsPrefix = "STATS ";

    /// <summary>WireGuard peer counter snapshot reported over the control pipe.</summary>
    public readonly record struct TunnelStatsSnapshot(long RxBytes, long TxBytes);

    /// <summary>Raised when a holding tunnel's peer reports stats over the control pipe.</summary>
    public event Action<TunnelStatsSnapshot>? TunnelStatsChanged;

    /// <summary>Latest byte counters reported by the tunnel child, if available.</summary>
    public TunnelStatsSnapshot? LatestTunnelStats { get; private set; }

    /// <summary>
    /// Raised with true when the phone went quiet and false when it came back. Without
    /// the kill switch the client exits when it stays away, which
    /// <see cref="IsRunning"/> says. Fires on a worker thread.
    /// </summary>
    public event Action<bool>? PeerLostChanged;

    /// <summary>True while the phone is not answering.</summary>
    public bool PeerLost { get; private set; }

    /// <summary>True when the last tunnel ended because the phone stopped sharing.</summary>
    public bool PhoneStopped { get; private set; }

    /// <summary>The phone's internet takes another way. Raised on a worker thread.</summary>
    public event Action? NetworkChanged;

    /// <summary>True when the last connection came up without leak protection.</summary>
    public bool LeakProtectionUnavailable { get; private set; }

    /// <summary>How long to wait for the adapter. Creating one is slow the first time.</summary>
    public static readonly TimeSpan ReadyTimeout = TimeSpan.FromSeconds(45);

    private IProcessHandle? _tunnel;

    /// <summary>The tunnel while it waits for the phone's first answer. It can be led to another address already.</summary>
    private volatile IProcessHandle? _waiting;

    /// <summary>Windows has let the tunnel start, and what is still missing is the phone. Raised on a worker thread.</summary>
    public event Action? WaitingForPhone;
    private bool _persistKillSwitchActive;
    private bool _lockdownUnchecked;

    public bool IsRunning => _tunnel is { HasExited: false };

    /// <summary>
    /// True when the last tunnel to stop was already dead, had to be killed or said
    /// it failed to, so it never undid what outlives it, or when a tunnel that came up
    /// could not look for that. See <see cref="PersistentLockdown"/>.
    /// </summary>
    public bool HelperDied { get; private set; }

    /// <summary>
    /// Brings the tunnel up from the QR's <c>wg</c> block.
    ///
    /// Nothing on this machine is changed before the child starts, and
    /// everything it changes goes away with it (unless persistent kill switch is
    /// explicitly enabled in <paramref name="exclusions"/>), so a failure at any
    /// point needs no registry rollback.
    ///
    /// This waits for the phone, for up to twenty seconds. <paramref name="cancel"/>
    /// ends the wait: the client hears its pipe close and takes everything down.
    /// </summary>
    public Result Connect(
        WgParams wg,
        string host,
        bool blockLeaks = true,
        bool holdOnLoss = false,
        LeakExclusions? exclusions = null,
        string? wgTcpBridgeEndpoint = null,
        bool emitStats = false,
        CancellationToken cancel = default)
    {
        if (IsRunning) return Result.Fail("ERR_WG_ALREADY_RUNNING");
        HelperDied = false;
        PhoneStopped = false;
        _lockdownUnchecked = false;
        if (cancel.IsCancellationRequested) return Result.Fail("ERR_WG_START_FAILED"); // no prompt for nothing

        string config;
        try
        {
            config = WgClientConfig.ToIpc(wg, host);
        }
        catch (ArgumentException)
        {
            return Result.Fail("ERR_QR_INVALID");
        }

        var cleanExclusions = exclusions?.Sanitize();
        var persistKillSwitch = blockLeaks && holdOnLoss && (cleanExclusions?.PersistKillSwitch ?? false);

        IProcessHandle tunnel;
        try
        {
            tunnel = processHost.Start(Arguments(wg, blockLeaks, holdOnLoss, cleanExclusions, wgTcpBridgeEndpoint, emitStats));
        }
        catch (ElevationDeclined ex)
        {
            return Result.Fail("ERR_WG_ELEVATION_DECLINED", ex);
        }
        catch (ElevationUnavailable ex)
        {
            return Result.Fail("ERR_WG_ELEVATION_UNAVAILABLE", ex);
        }
        catch (Exception ex)
        {
            return Result.Fail("ERR_WG_START_FAILED", ex);
        }

        using var hangUp = cancel.Register(tunnel.CloseInput);
        try
        {
            foreach (var line in config.Split('\n', StringSplitOptions.RemoveEmptyEntries))
            {
                tunnel.WriteLine(line);
            }
            tunnel.WriteLine(ConfigTerminator);
        }
        catch (Exception)
        {
            Stop(tunnel, persistKillSwitch);
            return Result.Fail("ERR_WG_START_FAILED");
        }

        string? failure;
        bool unprotected;
        _waiting = tunnel;
        try
        {
            WaitingForPhone?.Invoke();
            failure = WaitForReady(tunnel, out unprotected, cancel);
        }
        finally
        {
            _waiting = null;
        }
        if (failure is not null)
        {
            Stop(tunnel, persistKillSwitch);
            return Result.Fail(failure);
        }

        _tunnel = tunnel;
        _persistKillSwitchActive = persistKillSwitch;
        LeakProtectionUnavailable = unprotected;
        PeerLost = false;
        LatestTunnelStats = null;
        // A disconnect cancels and then looks for a running tunnel. With this look after
        // the tunnel is set, one of the two always sees the other.
        Interlocked.MemoryBarrier();
        if (cancel.IsCancellationRequested)
        {
            Disconnect();
            return Result.Fail("ERR_WG_START_FAILED");
        }
        if (holdOnLoss || emitStats) WatchOutput(tunnel);
        return Result.Success;
    }

    /// <summary>
    /// Listens for the client's PEER-LOST / PEER-BACK and STATS lines.
    ///
    /// Its own thread, because a read on the pipe blocks and this lasts for the
    /// whole session. It ends by itself when the pipe does: Disconnect closes
    /// it, and so does the client exiting.
    /// </summary>
    private void WatchOutput(IProcessHandle tunnel)
    {
        var thread = new Thread(() =>
        {
            try
            {
                while (true)
                {
                    var line = tunnel.ReadLine();
                    if (line is null) return;
                    var trimmed = line.Trim();
                    // Only for the tunnel that is still this session's: a line
                    // from one being torn down must not repaint the next.
                    if (!ReferenceEquals(_tunnel, tunnel)) return;

                    if (trimmed == PeerLostLine)
                    {
                        PeerLost = true;
                        PeerLostChanged?.Invoke(true);
                    }
                    else if (trimmed == PeerBackLine)
                    {
                        PeerLost = false;
                        PeerLostChanged?.Invoke(false);
                    }
                    else if (trimmed == PeerStoppedLine)
                    {
                        PhoneStopped = true;
                    }
                    else if (trimmed == NetworkChangedLine)
                    {
                        NetworkChanged?.Invoke();
                    }
                    else if (TryParseStats(trimmed, out var snapshot))
                    {
                        LatestTunnelStats = snapshot;
                        TunnelStatsChanged?.Invoke(snapshot);
                    }
                }
            }
            catch (Exception)
            {
                // The pipe closing under a blocked read is the ordinary way out.
            }
        })
        {
            IsBackground = true,
            Name = "Relay tunnel output watch",
        };
        thread.Start();
    }

    internal static bool TryParseStats(string line, out TunnelStatsSnapshot snapshot)
    {
        snapshot = default;
        if (!line.StartsWith(StatsPrefix, StringComparison.Ordinal)) return false;

        long? rx = null;
        long? tx = null;
        foreach (var token in line[StatsPrefix.Length..].Split(' ', StringSplitOptions.RemoveEmptyEntries))
        {
            if (token.StartsWith("rx=", StringComparison.Ordinal) &&
                long.TryParse(token[3..], System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out var parsedRx) &&
                parsedRx >= 0)
            {
                rx = parsedRx;
            }
            else if (token.StartsWith("tx=", StringComparison.Ordinal) &&
                long.TryParse(token[3..], System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out var parsedTx) &&
                parsedTx >= 0)
            {
                tx = parsedTx;
            }
        }
        if (rx is null || tx is null) return false;
        snapshot = new TunnelStatsSnapshot(rx.Value, tx.Value);
        return true;
    }

    /// <summary>
    /// Follows the phone to a new address, keeping the tunnel that is already
    /// up (/shared/pairing-beacon.md → "Following a phone that changes
    /// address").
    ///
    /// A phone's address is a DHCP lease and the PC is the WireGuard initiator,
    /// which is the direction WireGuard's own roaming does not cover — so a
    /// renewed lease used to end the session some minutes later, reported as
    /// the phone having gone away.
    ///
    /// Returns false rather than an error code because nothing here is worth
    /// interrupting a working session for: the caller logs it, and if the phone
    /// really has gone then the tunnel dies on its own and
    /// <c>ERR_CONNECTION_LOST</c> says so from the one place that watches.
    /// </summary>
    public bool Roam(string host, int port)
    {
        var tunnel = _tunnel ?? _waiting;
        if (tunnel is null || tunnel.HasExited) return false;

        try
        {
            tunnel.WriteLine($"{EndpointPrefix}{host}:{port}");
            return true;
        }
        catch (Exception)
        {
            // The pipe is also how Disconnect is signalled, so a write failing
            // here is very likely a tunnel that is already going down.
            return false;
        }
    }

    /// <summary>
    /// Takes the tunnel down. Safe to call when nothing is running, and safe to
    /// call twice: it runs on paths that are already unwinding from a failure.
    /// </summary>
    public Result Disconnect()
    {
        var tunnel = _tunnel;
        var sendDisconnect = _persistKillSwitchActive;
        _tunnel = null;
        _persistKillSwitchActive = false;
        PeerLost = false;
        LatestTunnelStats = null;
        HelperDied = tunnel is null;
        if (tunnel is null) return Result.Success;

        var stopped = Stop(tunnel, sendDisconnect);
        HelperDied |= _lockdownUnchecked;
        return stopped ? Result.Success : Result.Fail("ERR_WG_STOP_FAILED");
    }

    /// <summary>
    /// Closing stdin is the ordinary way out; when persistent kill switch is
    /// active, DISCONNECT is sent first so intentional teardown disarms WFP rules.
    /// </summary>
    private bool Stop(IProcessHandle tunnel, bool sendDisconnectCommand)
    {
        try
        {
            HelperDied = true; // until it says otherwise
            var heard = true;
            if (sendDisconnectCommand)
            {
                try { tunnel.WriteLine(DisconnectCommand); } catch { heard = false; }
            }
            tunnel.CloseInput();
            if (tunnel.WaitForExit(TimeSpan.FromSeconds(10)))
            {
                // One that got as far as READY and never heard DISCONNECT leaves in good
                // order, and leaves the persistent kill switch behind.
                HelperDied = tunnel.ExitCode != CleanFailureExitCode && !(tunnel.ExitCode == 0 && heard);
            }
            else
            {
                tunnel.Kill();
                if (!tunnel.WaitForExit(TimeSpan.FromSeconds(5))) return false;
            }
            return true;
        }
        catch (Exception)
        {
            return false;
        }
        finally
        {
            try { tunnel.Dispose(); } catch { /* teardown must not throw */ }
        }
    }

    /// <summary>Null when the tunnel came up; otherwise the error code to surface.</summary>
    private string? WaitForReady(IProcessHandle tunnel, out bool unprotected, CancellationToken cancel)
    {
        unprotected = false;
        var deadline = DateTimeOffset.UtcNow + ReadyTimeout;
        while (DateTimeOffset.UtcNow < deadline)
        {
            // Null means the child's stdout ended: it exited without ever being
            // ready, which is what a refused adapter looks like from here.
            string? line;
            try { line = tunnel.ReadLine(); }
            catch (Exception) when (cancel.IsCancellationRequested) { line = null; } // closed under the read
            if (line is null) return unprotected ? "ERR_WG_LEAK_PROTECTION" : "ERR_WG_START_FAILED";
            var trimmed = line.Trim();
            if (trimmed == LeakProtectionFailedLine)
            {
                unprotected = true;
                continue;
            }
            if (trimmed == LockdownUncheckedLine)
            {
                _lockdownUnchecked = true;
                continue;
            }
            if (trimmed == ReadyLine)
            {
                HelperDied = _lockdownUnchecked;
                return null;
            }
            if (trimmed == NoHandshakeLine) return "ERR_WG_NO_HANDSHAKE";
        }
        return "ERR_WG_START_FAILED";
    }

    /// <summary>
    /// The client's arguments. The DNS server and the tunnel address come from
    /// the payload and the shared contract rather than being repeated here.
    /// </summary>
    public static string Arguments(
        WgParams wg,
        bool blockLeaks = true,
        bool holdOnLoss = false,
        LeakExclusions? exclusions = null,
        string? wgTcpBridgeEndpoint = null,
        bool emitStats = false)
    {
        var address = string.IsNullOrWhiteSpace(wg.ClientAddress)
            ? WgClientConfig.ClientTunnelAddress
            : wg.ClientAddress.Trim();

        var routes4List = new List<string>();
        var routes6List = new List<string>();
        foreach (var raw in wg.AllowedIps.Split(',', StringSplitOptions.RemoveEmptyEntries))
        {
            var route = raw.Trim();
            if (route.Length == 0) continue;
            if (route.Contains(':')) routes6List.Add(route);
            else routes4List.Add(route);
        }

        var arguments = new List<string>
        {
            "-name", "Relay",
            "-address", address,
            "-routes", string.Join(',', routes4List),
        };
        if (!string.IsNullOrWhiteSpace(wg.Dns))
        {
            arguments.Add("-dns");
            arguments.Add(wg.Dns.Trim());
        }
        // Both or neither: an address with no route, or a route with no address,
        // is an IPv4 tunnel (pairing-beacon.md, "Addresses inside the tunnel").
        if (!string.IsNullOrWhiteSpace(wg.ClientIpv6) && routes6List.Count > 0)
        {
            arguments.Add(Address6Argument);
            arguments.Add(wg.ClientIpv6.Trim());
            arguments.Add(Routes6Argument);
            arguments.Add(string.Join(',', routes6List));
            if (!string.IsNullOrWhiteSpace(wg.DnsIpv6))
            {
                arguments.Add(Dns6Argument);
                arguments.Add(wg.DnsIpv6.Trim());
            }
        }
        if (!string.IsNullOrWhiteSpace(wgTcpBridgeEndpoint))
        {
            arguments.Add(WgTcpBridgeArgument);
            arguments.Add(wgTcpBridgeEndpoint.Trim());
        }
        if (emitStats)
        {
            arguments.Add(EmitStatsArgument);
        }
        // Only ever passed to turn it OFF. The client defaults to blocking, so
        // a Relay that somehow forgets to pass anything still fails closed.
        if (!blockLeaks) arguments.Add(DisableLeakBlockArgument);
        if (holdOnLoss) arguments.Add(HoldOnLossArgument);

        if (exclusions is not null)
        {
            var clean = exclusions.Sanitize();
            if (!clean.StrictLeakBlock) arguments.Add(DisableStrictLeakBlockArgument);
            if (holdOnLoss && clean.PersistKillSwitch) arguments.Add(PersistKillSwitchArgument);
            if (!clean.BlockLan) arguments.Add(AllowLanArgument);
            if (clean.AllowDiscovery) arguments.Add(AllowDiscoveryArgument);
            if (blockLeaks && clean.BlockUdp) arguments.Add(BlockUdpArgument);
            if (clean.ExcludeCidrs.Count > 0)
            {
                arguments.Add(ExcludeCidrsArgument);
                arguments.Add(string.Join(',', clean.ExcludeCidrs));
            }
        }
        return string.Join(' ', arguments.Select(Quote));
    }

    /// <summary>
    /// One argument, whatever is in it: the rules CommandLineToArgvW and Go
    /// both read by. Backslashes only matter in front of a quote.
    /// </summary>
    private static string Quote(string argument)
    {
        if (argument.Length > 0 && !argument.Any(c => char.IsWhiteSpace(c) || c == '"')) return argument;
        var escaped = System.Text.RegularExpressions.Regex.Replace(argument, @"(\\*)""", @"$1$1\""");
        return $"\"{System.Text.RegularExpressions.Regex.Replace(escaped, @"(\\+)\z", "$1$1")}\"";
    }
}

/// <summary>
/// The real <see cref="WgTunnelSession.IProcessHost"/>: raises the elevation
/// prompt for the tunnel process and talks to it over a private named pipe.
///
/// The pipe is the whole reason this is not simply a redirected child process.
/// A process started through the elevation prompt cannot have its streams
/// redirected — Windows' <c>runas</c> goes through ShellExecute, which has no
/// way to hand over a handle — so the choice is a pipe or writing the client's
/// private key to a temp file. A key on disk outlives the session, lands in
/// backups, and is readable by anything running as that user afterwards.
///
/// The pipe is created before the prompt is raised and its name is the only
/// thing on the command line, which any process on the machine can read: a name
/// is useless to anyone who cannot open it, and the pipe allows exactly one
/// connection and is closed the moment the tunnel stops.
/// </summary>
public sealed class ElevatedTunnelHost(string executablePath) : WgTunnelSession.IProcessHost
{
    private readonly string _executablePath = !string.IsNullOrEmpty(executablePath)
        ? executablePath
        : throw new ArgumentException("the tunnel client needs a path", nameof(executablePath));

    /// <summary>Windows' code for "the user cancelled the elevation prompt".</summary>
    private const int ErrorCancelled = 1223;

    /// <summary>
    /// What ShellExecute returns when the elevation broker cannot resolve the
    /// executable's path -- notably when it sits behind a junction. The file is
    /// perfectly readable from this process; the broker is what cannot reach it.
    /// </summary>
    private const int ErrorFileNotFound = 2;
    private const int ErrorPathNotFound = 3;

    /// <summary>How long to wait for the elevated child to pick up the pipe.</summary>
    private static readonly TimeSpan ConnectTimeout = TimeSpan.FromSeconds(60);

    /// <summary>What runs the tunnel: a process, or the service of ADR-0022.</summary>
    internal interface IChild : IDisposable
    {
        bool HasExited { get; }
        int ExitCode { get; }
        bool WaitForExit(TimeSpan timeout);
        void Kill();
    }

    private sealed class ProcessChild(Process process) : IChild
    {
        public bool HasExited => process.HasExited;
        public int ExitCode => process.ExitCode;
        public bool WaitForExit(TimeSpan timeout) => process.WaitForExit((int)timeout.TotalMilliseconds);
        public void Kill() => process.Kill(entireProcessTree: true);
        public void Dispose() => process.Dispose();
    }

    /// <summary>The service takes no other shape of name.</summary>
    internal static string NewPipeName() => "relay-wg-" + Guid.NewGuid().ToString("N");

    public WgTunnelSession.IProcessHandle Start(string arguments)
    {
        var name = NewPipeName();
        // One instance, and the elevated child is the only thing that will ever
        // connect. In only means "the app writes"; the client's readiness comes
        // back the other way, so this is duplex.
        var pipe = CreatePipe(name);

        Process process;
        try
        {
            var info = new ProcessStartInfo(_executablePath, $"{arguments} -config-pipe {name}")
            {
                UseShellExecute = true,
                Verb = "runas", // the elevation prompt, for this one process
                CreateNoWindow = true,
                WindowStyle = ProcessWindowStyle.Hidden,
            };
            process = Process.Start(info)
                ?? throw new InvalidOperationException("no process was started");
        }
        catch (System.ComponentModel.Win32Exception ex) when (ex.NativeErrorCode == ErrorCancelled)
        {
            pipe.Dispose();
            throw new WgTunnelSession.ElevationDeclined(ex);
        }
        catch (System.ComponentModel.Win32Exception ex)
            when (ex.NativeErrorCode is ErrorFileNotFound or ErrorPathNotFound)
        {
            pipe.Dispose();
            throw new WgTunnelSession.ElevationUnavailable(ex);
        }
        catch
        {
            pipe.Dispose();
            throw;
        }
        return Talk(new ProcessChild(process), pipe, ConnectTimeout);
    }

    /// <summary>Waits until <paramref name="process"/> has come to the pipe. Both are closed when it does not.</summary>
    internal static WgTunnelSession.IProcessHandle Talk(
        IChild process, System.IO.Pipes.NamedPipeServerStream pipe, TimeSpan patience)
    {
        try
        {
            // Waits for the child, and stops waiting if it dies first — an
            // elevated process that fails immediately would otherwise leave
            // this blocked on a connection that is never coming.
            var connected = pipe.WaitForConnectionAsync();
            var deadline = DateTimeOffset.UtcNow + patience;
            while (!connected.Wait(TimeSpan.FromMilliseconds(250)))
            {
                if (process.HasExited)
                {
                    throw new InvalidOperationException(
                        $"the tunnel process exited with {process.ExitCode} before connecting");
                }
                if (DateTimeOffset.UtcNow > deadline)
                {
                    throw new TimeoutException("the tunnel process never connected");
                }
            }
        }
        catch
        {
            try { if (!process.HasExited) process.Kill(); } catch { }
            pipe.Dispose();
            process.Dispose();
            throw;
        }

        return new Handle(process, pipe);
    }

    /// <summary>
    /// The pipe the client's private key goes through. Windows' default lets every
    /// account on the machine read it, and pipe names can be listed. Administrators
    /// are let in because the elevation prompt can be answered with another account.
    /// </summary>
    public static System.IO.Pipes.NamedPipeServerStream CreatePipe(string name)
    {
        if (!OperatingSystem.IsWindows()) throw new PlatformNotSupportedException();
        var security = new System.IO.Pipes.PipeSecurity();
        using var me = System.Security.Principal.WindowsIdentity.GetCurrent();
        foreach (var who in new[]
        {
            me.User!,
            new(System.Security.Principal.WellKnownSidType.BuiltinAdministratorsSid, null),
        })
        {
            security.AddAccessRule(new(who, System.IO.Pipes.PipeAccessRights.FullControl,
                System.Security.AccessControl.AccessControlType.Allow));
        }
        return System.IO.Pipes.NamedPipeServerStreamAcl.Create(
            name,
            System.IO.Pipes.PipeDirection.InOut,
            maxNumberOfServerInstances: 1,
            System.IO.Pipes.PipeTransmissionMode.Byte,
            System.IO.Pipes.PipeOptions.Asynchronous,
            inBufferSize: 0,
            outBufferSize: 0,
            security);
    }

    /// <summary>
    /// Runs <c>relaywg-client.exe -clear-killswitch</c> elevated to remove any
    /// persisted WFP lockdown filters left behind by an abnormal crash.
    /// </summary>
    public static bool ClearPersistentKillSwitch(string executablePath)
    {
        try
        {
            var info = new ProcessStartInfo(executablePath, WgTunnelSession.ClearKillSwitchArgument)
            {
                UseShellExecute = true,
                Verb = "runas",
                CreateNoWindow = true,
                WindowStyle = ProcessWindowStyle.Hidden,
            };
            using var process = Process.Start(info);
            if (process is null) return false;
            return process.WaitForExit((int)TimeSpan.FromSeconds(15).TotalMilliseconds) && process.ExitCode == 0;
        }
        catch (Exception)
        {
            return false;
        }
    }

    private sealed class Handle : WgTunnelSession.IProcessHandle
    {
        /// <summary>How long a single read may block before the caller's own deadline is re-checked.</summary>
        private const int ReadSliceMs = 1000;

        private readonly IChild _process;
        private readonly System.IO.Pipes.NamedPipeServerStream _pipe;
        private readonly StreamWriter _writer;
        private readonly StreamReader _reader;

        public Handle(IChild process, System.IO.Pipes.NamedPipeServerStream pipe)
        {
            _process = process;
            _pipe = pipe;
            _writer = new StreamWriter(pipe) { AutoFlush = true, NewLine = "\n" };
            _reader = new StreamReader(pipe);
        }

        public bool HasExited => _process.HasExited;

        public int ExitCode => _process.ExitCode;

        public void WriteLine(string line) => _writer.WriteLine(line);

        /// <summary>
        /// Reads a line, or returns empty when the child has simply not spoken
        /// yet. The deadline in <c>WaitForReady</c> is only re-checked between
        /// lines, so a blocking read is an unbounded one: a tunnel process that
        /// connects the pipe and then says nothing used to park this thread
        /// forever — while it held the session lock, which is the same lock
        /// Disconnect and Exit take. That is how a tray menu ends up with two
        /// dead commands and Task Manager as the only way out.
        /// </summary>
        public string? ReadLine()
        {
            try
            {
                _pipe.ReadTimeout = ReadSliceMs;
                return _reader.ReadLine();
            }
            catch (TimeoutException)
            {
                // Empty (not null) so the caller loops and re-checks its own
                // deadline; null means "the child is gone", which is different.
                return string.Empty;
            }
            catch (InvalidOperationException)
            {
                // Some pipe configurations refuse a timeout. Falling back to a
                // blocking read is still better than failing the connect, and
                // the caller's deadline is the backstop for everything else.
                return _reader.ReadLine();
            }
        }

        /// <summary>
        /// Closing the pipe is how the tunnel is told to stop — and because the
        /// pipe dies with this process too, a crash of the app stops the tunnel
        /// just as reliably as a Disconnect does.
        /// </summary>
        public void CloseInput() => _pipe.Dispose();

        public bool WaitForExit(TimeSpan timeout) => _process.WaitForExit(timeout);

        public void Kill() => _process.Kill();

        public void Dispose()
        {
            try { _pipe.Dispose(); } catch { }
            try { _process.Dispose(); } catch { }
        }
    }
}
