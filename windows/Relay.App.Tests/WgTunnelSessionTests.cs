using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// The tunnel's lifecycle, against a stub process.
///
/// What a machine with no adapter and no elevation can still prove is most of
/// what goes wrong in practice: that the configuration reaches the child in the
/// form it expects, that a declined elevation prompt is reported as itself
/// rather than as a broken tunnel, that a child which never becomes ready is
/// not left running, and that Disconnect actually stops something. The adapter
/// coming up is proven on a real Windows runner by the client's own test.
/// </summary>
public class WgTunnelSessionTests
{
    private const string ClientPrivate = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
    private const string ServerPublic = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=";

    private static WgParams Params() => new()
    {
        ServerPublicKey = ServerPublic,
        ClientPrivateKey = ClientPrivate,
        AllowedIps = "0.0.0.0/0",
        EndpointPort = 51820,
        Dns = "1.1.1.1",
    };

    private class StubProcess : WgTunnelSession.IProcessHandle
    {
        public readonly List<string> Written = [];
        public Queue<string?> Output = new();
        public bool InputClosed;
        public bool Killed;
        public bool Disposed;
        public bool ExitsOnClose = true;
        private bool _exited;

        public bool HasExited => _exited;
        public int ExitCode { get; init; }
        public virtual void WriteLine(string line) => Written.Add(line);
        public virtual string? ReadLine() => Output.Count > 0 ? Output.Dequeue() : null;
        public virtual void CloseInput()
        {
            InputClosed = true;
            if (ExitsOnClose) _exited = true;
        }
        public bool WaitForExit(TimeSpan timeout) => _exited;
        public void Kill() { Killed = true; _exited = true; }
        public void Dispose() => Disposed = true;
    }

    /// <summary>Says nothing until its input is closed, and then fails the read, as a pipe does.</summary>
    private sealed class SilentProcess : StubProcess
    {
        public readonly ManualResetEventSlim Asked = new();
        private readonly ManualResetEventSlim _closed = new();

        public override void WriteLine(string line)
        {
            if (InputClosed) throw new ObjectDisposedException("pipe");
            base.WriteLine(line);
        }

        public override string? ReadLine()
        {
            Asked.Set();
            _closed.Wait();
            throw new ObjectDisposedException("pipe");
        }

        public override void CloseInput()
        {
            base.CloseInput();
            _closed.Set();
        }
    }

    private sealed class ReadyThenCancelled(CancellationTokenSource cancel) : StubProcess
    {
        public override string? ReadLine()
        {
            cancel.Cancel();
            return WgTunnelSession.ReadyLine;
        }
    }

    private sealed class StubHost(StubProcess process) : WgTunnelSession.IProcessHost
    {
        public string? Arguments;
        public int Starts;
        public Exception? ThrowOnStart;

        public WgTunnelSession.IProcessHandle Start(string arguments)
        {
            Starts++;
            Arguments = arguments;
            if (ThrowOnStart is not null) throw ThrowOnStart;
            return process;
        }
    }

    private static StubProcess ReadyProcess()
    {
        var process = new StubProcess();
        process.Output.Enqueue("READY");
        return process;
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void AClientThatCouldNotLookForAnEarlierKillSwitchHasNotRemovedIt(bool unchecked_)
    {
        var process = new StubProcess();
        if (unchecked_) process.Output.Enqueue("LOCKDOWN-UNCHECKED");
        process.Output.Enqueue("READY");
        var session = new WgTunnelSession(new StubHost(process));

        Assert.True(session.Connect(Params(), "192.168.1.13", blockLeaks: false).Ok);
        Assert.Equal(unchecked_, session.HelperDied);

        Assert.True(session.Disconnect().Ok);
        Assert.Equal(unchecked_, session.HelperDied);
    }

    [Fact]
    public void RoamTellsTheChildThePhonesNewAddress()
    {
        var process = ReadyProcess();
        var session = new WgTunnelSession(new StubHost(process));
        Assert.True(session.Connect(Params(), "192.168.1.13").Ok);

        Assert.True(session.Roam("192.168.1.14", 51820));

        // One line, after the configuration, in the form the client parses. A
        // phone's address is a DHCP lease, and the PC is the WireGuard
        // initiator — the direction WireGuard's own roaming does not cover.
        Assert.Equal(
            WgTunnelSession.EndpointPrefix + "192.168.1.14:51820", process.Written[^1]);
    }

    /// <summary>A phone that goes over to its helper gives no first answer at the port it was dialled at.</summary>
    [Fact]
    public void RoamReachesATunnelThatWaitsForThePhone()
    {
        var process = new SilentProcess();
        var session = new WgTunnelSession(new StubHost(process));
        var waiting = 0;
        session.WaitingForPhone += () => waiting++;
        using var cancel = new CancellationTokenSource();
        var connecting = Task.Run(() => session.Connect(Params(), "192.168.1.13", cancel: cancel.Token));
        Assert.True(process.Asked.Wait(TimeSpan.FromSeconds(10)));

        Assert.Equal(1, waiting);
        Assert.True(session.Roam("192.168.1.13", 51822));
        Assert.Equal([WgTunnelSession.ConfigTerminator, "ENDPOINT 192.168.1.13:51822"], process.Written[^2..]);

        cancel.Cancel();
        Assert.False(connecting.Result.Ok);
        Assert.False(session.Roam("192.168.1.13", 51823));
    }

    [Fact]
    public void UdpIsOnlyBlockedWhenAskedForAndWithTheOtherFilters()
    {
        var with = new LeakExclusions { BlockUdp = true };
        Assert.Contains("-block-udp", WgTunnelSession.Arguments(Params(), exclusions: with));
        Assert.DoesNotContain("-block-udp", WgTunnelSession.Arguments(Params(), exclusions: new()));
        Assert.DoesNotContain("-block-udp", WgTunnelSession.Arguments(Params(), blockLeaks: false, exclusions: with));
    }

    [Fact]
    public void RoamDoesNothingWhenNoTunnelIsRunning()
    {
        var session = new WgTunnelSession(new StubHost(ReadyProcess()));

        // Nothing to move, and nothing to write to. Reported rather than thrown:
        // this runs off a beacon, on a timer, and a phone that disconnected a
        // moment ago is ordinary rather than exceptional.
        Assert.False(session.Roam("192.168.1.14", 51820));
    }

    [Fact]
    public void RoamStopsAfterTheTunnelIsDisconnected()
    {
        var process = ReadyProcess();
        var session = new WgTunnelSession(new StubHost(process));
        session.Connect(Params(), "192.168.1.13");
        var beforeDisconnect = process.Written.Count;

        Assert.True(session.Disconnect().Ok);

        Assert.False(session.Roam("192.168.1.14", 51820));
        Assert.Equal(beforeDisconnect, process.Written.Count);
    }

    [Fact]
    public void BlocksThePathsAroundTheTunnelUnlessToldNotTo()
    {
        var host = new StubHost(ReadyProcess());

        new WgTunnelSession(host).Connect(Params(), "192.168.43.1");

        // The client already defaults to blocking. The point of asserting the
        // absence here is that the app must never be the thing that turns it
        // off by accident: a leak is the failure a user reported, and it only
        // showed on a shared Wi-Fi, where nobody thinks to look.
        Assert.DoesNotContain(WgTunnelSession.DisableLeakBlockArgument, host.Arguments);
    }

    [Fact]
    public void PassesTheOptOutOnlyWhenAskedTo()
    {
        var host = new StubHost(ReadyProcess());

        new WgTunnelSession(host).Connect(Params(), "192.168.43.1", blockLeaks: false);

        Assert.Contains(WgTunnelSession.DisableLeakBlockArgument, host.Arguments);
    }

    [Fact]
    public void ReportsWhenTheTunnelCameUpWithoutLeakProtection()
    {
        // The failure that must never be silent. A window showing "protected"
        // over a tunnel that is not is worse than the leak it claims to fix,
        // because it stops the person looking.
        var process = new StubProcess();
        process.Output.Enqueue(WgTunnelSession.LeakProtectionFailedLine);
        process.Output.Enqueue("READY");
        var session = new WgTunnelSession(new StubHost(process));

        Assert.True(session.Connect(Params(), "192.168.43.1").Ok);

        Assert.True(session.LeakProtectionUnavailable);
    }

    [Fact]
    public void DoesNotClaimAnUnprotectedTunnelWhenTheClientSaidNothing()
    {
        var session = new WgTunnelSession(new StubHost(ReadyProcess()));

        Assert.True(session.Connect(Params(), "192.168.43.1").Ok);

        Assert.False(session.LeakProtectionUnavailable);
    }

    [Fact]
    public void ConnectHandsTheChildTheIpcConfigurationAndTheTerminator()
    {
        var process = ReadyProcess();
        var session = new WgTunnelSession(new StubHost(process));

        Assert.True(session.Connect(Params(), "192.168.43.1").Ok);

        // The dialect the client's WireGuard actually reads — hex keys, flat
        // key=value — not the readable INI. The phone shipped four releases
        // with that exact confusion.
        Assert.Contains(process.Written, line => line.StartsWith("private_key=", StringComparison.Ordinal));
        Assert.Contains(process.Written, line => line == "endpoint=192.168.43.1:51820");
        Assert.DoesNotContain(process.Written, line => line.Contains("[Interface]", StringComparison.Ordinal));

        // Without the terminator the child waits forever for a configuration it
        // has already been given.
        Assert.Equal(WgTunnelSession.ConfigTerminator, process.Written[^1]);
    }

    [Fact]
    public void TheChildIsToldWhereToRouteAndWhatToCallItself()
    {
        var host = new StubHost(ReadyProcess());
        new WgTunnelSession(host).Connect(Params(), "192.168.43.1");

        Assert.Contains("-address 10.13.37.2/32", host.Arguments);
        Assert.Contains("-routes 0.0.0.0/0", host.Arguments);
        Assert.Contains("-dns 1.1.1.1", host.Arguments);
    }

    [Fact]
    public void ADeclinedElevationPromptSaysSo()
    {
        // "Could not start the tunnel" would send someone looking at their
        // network for something they did on purpose two seconds earlier.
        var host = new StubHost(new StubProcess()) { ThrowOnStart = new WgTunnelSession.ElevationDeclined(new System.ComponentModel.Win32Exception(1223)) };
        var result = new WgTunnelSession(host).Connect(Params(), "192.168.43.1");

        Assert.False(result.Ok);
        Assert.Equal("ERR_WG_ELEVATION_DECLINED", result.ErrorCode);
        Assert.Equal("Windows error 1223", result.Detail);
    }

    [Fact]
    public void APeerThatNeverAnswersIsReportedAsAStaleQrNotAsABrokenTunnel()
    {
        // The failure a person actually hits: the phone mints fresh WireGuard
        // keys every time sharing restarts, so a QR scanned a few minutes ago
        // names keys the endpoint no longer has. The adapter still comes up —
        // nothing about it depends on the peer — so this used to be reported as
        // success, and the app said "Connected (Full Mode)" over a tunnel that
        // could not carry a byte. Rescanning is the fix, so the error has to say
        // that rather than send someone to close their other VPN.
        var process = new StubProcess();
        process.Output.Enqueue(WgTunnelSession.NoHandshakeLine);
        var session = new WgTunnelSession(new StubHost(process));

        var result = session.Connect(Params(), "192.168.43.1");

        Assert.False(result.Ok);
        Assert.Equal("ERR_WG_NO_HANDSHAKE", result.ErrorCode);
        Assert.True(process.InputClosed || process.Killed);
        Assert.False(session.IsRunning);
    }

    [Fact]
    public void AnInstallLocationWindowsWontElevateFromSaysSo()
    {
        // Found on a real machine: %LOCALAPPDATA%\Programs was a junction to
        // another drive, and the elevation broker -- which runs as SYSTEM and
        // resolves the path itself -- returned ERROR_PATH_NOT_FOUND for every
        // executable behind it. No prompt was ever shown, and the app blamed
        // the tunnel: "close any other VPN, then try again". Nothing about that
        // is true or actionable, and someone could close every VPN they own
        // without ever getting closer.
        var host = new StubHost(new StubProcess())
        {
            ThrowOnStart = new WgTunnelSession.ElevationUnavailable(),
        };
        var result = new WgTunnelSession(host).Connect(Params(), "192.168.43.1");

        Assert.False(result.Ok);
        Assert.Equal("ERR_WG_ELEVATION_UNAVAILABLE", result.ErrorCode);
    }

    [Fact]
    public void AChildThatNeverBecomesReadyIsNotLeftRunning()
    {
        // The dangerous shape: a tunnel process alive with an adapter up, while
        // the app believes nothing happened and shows an error.
        var process = new StubProcess(); // no READY, stdout ends
        var host = new StubHost(process);
        var session = new WgTunnelSession(host);

        var result = session.Connect(Params(), "192.168.43.1");

        Assert.False(result.Ok);
        Assert.Equal("ERR_WG_START_FAILED", result.ErrorCode);
        Assert.True(process.InputClosed || process.Killed);
        Assert.False(session.IsRunning);
    }

    [Fact]
    public void AnUnusablePayloadIsRefusedBeforeAnythingIsStarted()
    {
        var host = new StubHost(ReadyProcess());
        var broken = Params() with { AllowedIps = "" };

        var result = new WgTunnelSession(host).Connect(broken, "192.168.43.1");

        Assert.Equal("ERR_QR_INVALID", result.ErrorCode);
        Assert.Equal(0, host.Starts); // nothing was elevated for a QR that cannot work
    }

    [Fact]
    public void DisconnectClosesTheChildAndIsSafeToRepeat()
    {
        var process = ReadyProcess();
        var session = new WgTunnelSession(new StubHost(process));
        session.Connect(Params(), "192.168.43.1");

        Assert.True(session.IsRunning);
        Assert.True(session.Disconnect().Ok);
        Assert.True(process.InputClosed);
        Assert.False(session.IsRunning);

        // Teardown runs on paths that are already unwinding from a failure.
        Assert.True(session.Disconnect().Ok);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)] // it was quicker to leave than this was to look
    public async Task CancellingHangsUpOnAChildThatIsStillWaitingForThePhone(bool leavesAtOnce)
    {
        var process = new SilentProcess { ExitsOnClose = leavesAtOnce, ExitCode = WgTunnelSession.CleanFailureExitCode };
        var session = new WgTunnelSession(new StubHost(process));
        using var cancel = new CancellationTokenSource();
        var connecting = Task.Run(() => session.Connect(Params(), "192.168.43.1", cancel: cancel.Token));
        Assert.True(process.Asked.Wait(TimeSpan.FromSeconds(10)));

        cancel.Cancel();

        Assert.False((await connecting.WaitAsync(TimeSpan.FromSeconds(10))).Ok);
        Assert.False(session.IsRunning);
        Assert.True(process.Disposed);
        // It was told to stop and it did, so it took its filters with it. One that
        // had to be killed did not.
        Assert.Equal(!leavesAtOnce, session.HelperDied);
    }

    [Theory]
    [InlineData(WgTunnelSession.CleanFailureExitCode, false)] // it heard, and took the filters down
    [InlineData(0, true)] // it was READY already: a closed pipe is a crash to it, and they stay
    [InlineData(1, true)] // killed from Task Manager at that moment
    [InlineData(WgTunnelSession.FiltersLeftExitCode, true)]
    public async Task CancellingRemembersAKillSwitchThatOutlivedTheChild(int exitCode, bool left)
    {
        var process = new SilentProcess { ExitCode = exitCode };
        var session = new WgTunnelSession(new StubHost(process));
        using var cancel = new CancellationTokenSource();
        var connecting = Task.Run(() => session.Connect(Params(), "192.168.43.1", holdOnLoss: true,
            exclusions: new LeakExclusions { PersistKillSwitch = true }, cancel: cancel.Token));
        Assert.True(process.Asked.Wait(TimeSpan.FromSeconds(10)));

        cancel.Cancel();

        Assert.False((await connecting.WaitAsync(TimeSpan.FromSeconds(10))).Ok);
        Assert.Equal(left, session.HelperDied);
    }

    [Fact]
    public void ACancelThatCrossesReadyLeavesNoTunnelBehind()
    {
        using var cancel = new CancellationTokenSource();
        var process = new ReadyThenCancelled(cancel);
        var session = new WgTunnelSession(new StubHost(process));

        Assert.False(session.Connect(Params(), "192.168.43.1", cancel: cancel.Token).Ok);

        Assert.False(session.IsRunning);
        Assert.True(process.Disposed);
    }

    [Fact]
    public void AnAttemptCancelledBeforeItStartedRaisesNoPrompt()
    {
        var host = new StubHost(ReadyProcess());

        Assert.False(new WgTunnelSession(host).Connect(Params(), "192.168.43.1", cancel: new CancellationToken(true)).Ok);

        Assert.Equal(0, host.Starts);
    }

    [Fact]
    public void AChildThatWillNotLeaveIsKilled()
    {
        // The adapter goes with the process, so a wedged child is a machine
        // still routing through a tunnel nobody is driving.
        var process = ReadyProcess();
        process.ExitsOnClose = false;
        var session = new WgTunnelSession(new StubHost(process));
        session.Connect(Params(), "192.168.43.1");

        Assert.True(session.Disconnect().Ok);
        Assert.True(process.Killed);
    }

    [Fact]
    public void ASecondConnectDoesNotStartASecondTunnel()
    {
        var host = new StubHost(ReadyProcess());
        var session = new WgTunnelSession(host);
        session.Connect(Params(), "192.168.43.1");

        var second = session.Connect(Params(), "192.168.43.1");

        Assert.False(second.Ok);
        Assert.Equal(1, host.Starts);
    }

    [Fact]
    public void TheKillSwitchIsOffUnlessAskedForAndPassedWhenItIs()
    {
        // Off by default: holding a dead tunnel blocks the machine's internet,
        // which is what someone who turned it on wants and nobody else does.
        var off = new StubHost(ReadyProcess());
        new WgTunnelSession(off).Connect(Params(), "192.168.1.13");
        Assert.DoesNotContain(WgTunnelSession.HoldOnLossArgument, off.Arguments);

        var on = new StubHost(ReadyProcess());
        new WgTunnelSession(on).Connect(Params(), "192.168.1.13", holdOnLoss: true);
        Assert.Contains(WgTunnelSession.HoldOnLossArgument, on.Arguments);
    }

    [Fact]
    public void AHoldingTunnelReportsThePhoneGoingAndComingBack()
    {
        var process = ReadyProcess();
        process.Output.Enqueue(WgTunnelSession.PeerLostLine);
        process.Output.Enqueue(WgTunnelSession.PeerBackLine);
        var session = new WgTunnelSession(new StubHost(process));

        var seen = new List<bool>();
        using var done = new ManualResetEventSlim();
        session.PeerLostChanged += lost =>
        {
            lock (seen)
            {
                seen.Add(lost);
                if (seen.Count == 2) done.Set();
            }
        };

        Assert.True(session.Connect(Params(), "192.168.1.13", holdOnLoss: true).Ok);
        Assert.True(done.Wait(TimeSpan.FromSeconds(5)), "the peer lines were never reported");

        // In order: gone, then back. The tunnel itself never stopped, which is
        // the whole of the kill switch -- the machine's route stayed on it.
        Assert.Equal(new List<bool> { true, false }, seen);
        Assert.False(session.PeerLost);
        Assert.True(session.IsRunning);
    }

    [Fact]
    public void WhatThePhoneSaysAboutTheSessionIsHeard()
    {
        var process = ReadyProcess();
        process.Output.Enqueue(WgTunnelSession.NetworkChangedLine);
        process.Output.Enqueue(WgTunnelSession.PeerStoppedLine);
        var session = new WgTunnelSession(new StubHost(process));
        using var changed = new ManualResetEventSlim();
        session.NetworkChanged += changed.Set;

        Assert.True(session.Connect(Params(), "192.168.1.13", emitStats: true).Ok);
        Assert.True(changed.Wait(TimeSpan.FromSeconds(5)), "the change of network was never reported");
        Assert.True(SpinWait.SpinUntil(() => session.PhoneStopped, TimeSpan.FromSeconds(5)), "the goodbye was not heard");
    }

    [Fact]
    public void ExclusionsAreForwardedOnlyWhenEnabled()
    {
        var host = new StubHost(ReadyProcess());
        var excl = new LeakExclusions
        {
            AllowDiscovery = true,
            StrictLeakBlock = false,
            PersistKillSwitch = true,
            ExcludeCidrs = ["198.51.100.12/24"],
        };

        var args = WgTunnelSession.Arguments(Params(), blockLeaks: true, holdOnLoss: true, exclusions: excl);

        Assert.Contains(WgTunnelSession.AllowLanArgument, args);
        Assert.Contains(WgTunnelSession.AllowDiscoveryArgument, args);
        Assert.Contains(WgTunnelSession.DisableStrictLeakBlockArgument, args);
        Assert.Contains(WgTunnelSession.PersistKillSwitchArgument, args);
        Assert.Contains("-exclude-cidrs 198.51.100.0/24", args);

        var blocked = WgTunnelSession.Arguments(Params(), exclusions: excl with { BlockLan = true });
        Assert.DoesNotContain(WgTunnelSession.AllowLanArgument, blocked);
        _ = host;
    }

    [Fact]
    public void PersistentKillSwitchSendsDisconnectBeforeClosingPipeOnIntentionalStop()
    {
        var process = ReadyProcess();
        var session = new WgTunnelSession(new StubHost(process));
        var excl = new LeakExclusions { PersistKillSwitch = true };

        Assert.True(session.Connect(Params(), "192.168.1.13", blockLeaks: true, holdOnLoss: true, exclusions: excl).Ok);
        Assert.True(session.Disconnect().Ok);

        Assert.Equal(WgTunnelSession.DisconnectCommand, process.Written[^1]);
        Assert.True(process.InputClosed);
    }

    [Fact]
    public void RefusingToRunUnprotectedIsReportedAsThat()
    {
        // "Close any other VPN" would be advice about something else entirely.
        var process = new StubProcess { Output = new([WgTunnelSession.LeakProtectionFailedLine]) };

        var result = new WgTunnelSession(new StubHost(process)).Connect(Params(), "192.168.1.13");

        Assert.Equal("ERR_WG_LEAK_PROTECTION", result.ErrorCode);
    }

    [Fact]
    public void ARejectedConfigurationSaysNothingAboutTheLastHelper()
    {
        var session = new WgTunnelSession(new StubHost(ReadyProcess()));
        Assert.True(session.Disconnect().Ok);
        Assert.True(session.HelperDied);

        Assert.Equal("ERR_QR_INVALID", session.Connect(Params() with { ServerPublicKey = "x" }, "192.168.1.13").ErrorCode);
        Assert.False(session.HelperDied);
    }

    [Fact]
    public void OnlyThisPersonAndAdministratorsCanOpenThePipeTheKeyGoesThrough()
    {
        if (!OperatingSystem.IsWindows()) return;
        using var pipe = ElevatedTunnelHost.CreatePipe("relay-test-" + Guid.NewGuid().ToString("N"));

        using var me = System.Security.Principal.WindowsIdentity.GetCurrent();
        var allowed = new List<string>();
        foreach (System.Security.AccessControl.AuthorizationRule rule in System.IO.Pipes.PipesAclExtensions
            .GetAccessControl(pipe).GetAccessRules(true, true, typeof(System.Security.Principal.SecurityIdentifier)))
        {
            allowed.Add(rule.IdentityReference.Value);
        }
        Assert.Equal(new[] { me.User!.Value, "S-1-5-32-544" }.Order(), allowed.Order());
    }

    [Fact]
    public void AHelperThatDiedByItselfIsNotTakenForACleanStop()
    {
        var process = ReadyProcess();
        var session = new WgTunnelSession(new StubHost(process));
        Assert.True(session.Connect(Params(), "192.168.1.13").Ok);
        Assert.True(session.Disconnect().Ok);
        Assert.False(session.HelperDied);

        // Nothing left to stop: whatever it installed, it did not remove.
        Assert.True(session.Disconnect().Ok);
        Assert.True(session.HelperDied);
    }

    [Theory]
    [InlineData(0, false)]
    [InlineData(WgTunnelSession.CleanFailureExitCode, false)]
    [InlineData(1, true)] // killed: it never said that they are gone
    [InlineData(WgTunnelSession.FiltersLeftExitCode, true)]
    public void AHelperThatCouldNotRemoveItsFiltersIsNotTakenForACleanStop(int exitCode, bool left)
    {
        var process = new StubProcess { Output = new([WgTunnelSession.ReadyLine]), ExitCode = exitCode };
        var session = new WgTunnelSession(new StubHost(process));
        Assert.True(session.Connect(Params(), "192.168.1.13").Ok);
        Assert.True(session.Disconnect().Ok);
        Assert.Equal(left, session.HelperDied);
    }

    private static readonly System.Text.Json.JsonElement Addressing =
        SharedContracts.Json("test-vectors.json").RootElement.GetProperty("wgAddressing");

    private static WgParams WithAddressing(System.Text.Json.JsonElement wg)
    {
        string? Text(string name) => wg.TryGetProperty(name, out var value) ? value.GetString() : null;
        return Params() with
        {
            AllowedIps = Text("allowedIps")!,
            Dns = Text("dns")!,
            ClientAddress = Text("clientAddress"),
            ClientIpv6 = Text("clientIpv6"),
            DnsIpv6 = Text("dnsIpv6"),
        };
    }

    [Fact]
    public void TheTunnelIsAddressedTheWayTheContractSays()
    {
        foreach (var vector in Addressing.GetProperty("valid").EnumerateArray())
        {
            var process = new StubProcess { Output = new(["READY"]) };
            var host = new StubHost(process);
            var name = vector.GetProperty("description").GetString();

            Assert.True(new WgTunnelSession(host).Connect(WithAddressing(vector.GetProperty("wg")), "192.168.1.13").Ok, name);

            var arguments = host.Arguments!.Split(' ');
            string? After(string flag) => arguments.SkipWhile(a => a != flag).Skip(1).FirstOrDefault();
            Assert.Equal(vector.GetProperty("address").GetString(), After("-address"));
            Assert.Equal(vector.GetProperty("routes").GetString(), After("-routes"));
            Assert.Equal(vector.GetProperty("routes6").GetString(), After("-routes6"));
            Assert.Equal(After("-routes6") is null, After("-address6") is null);
        }
    }

    [Fact]
    public void AnAddressingFieldThatIsNotAnAddressNeverReachesTheElevatedProcess()
    {
        foreach (var vector in Addressing.GetProperty("invalid").EnumerateArray())
        {
            var host = new StubHost(new StubProcess { Output = new(["READY"]) });
            var result = new WgTunnelSession(host).Connect(WithAddressing(vector.GetProperty("wg")), "192.168.1.13");

            var name = vector.GetProperty("description").GetString();
            Assert.True(result.ErrorCode == "ERR_QR_INVALID", $"{name}: {result.ErrorCode ?? "accepted"}");
            Assert.True(host.Arguments is null, $"{name}: the helper was started");
        }
    }

    [Fact]
    public void AnArgumentWithAQuoteInItStaysOneArgument()
    {
        var args = WgTunnelSession.Arguments(Params(), wgTcpBridgeEndpoint: "a\" -x \"b\\");

        Assert.EndsWith("-wg-tcp-bridge \"a\\\" -x \\\"b\\\\\"", args);
    }

    [Fact]
    public void DualStackAndAdbBridgeArgumentsAreForwardedCleanly()
    {
        var wg = Params() with
        {
            ClientAddress = "10.13.37.3/32",
            ClientIpv6 = "fd13:37::3/128",
            DnsIpv6 = "fd13:37::1",
            AllowedIps = "0.0.0.0/0, ::/0",
        };

        var args = WgTunnelSession.Arguments(
            wg,
            blockLeaks: true,
            holdOnLoss: true,
            wgTcpBridgeEndpoint: "127.0.0.1:51821",
            emitStats: true);

        Assert.Contains("-address 10.13.37.3/32", args);
        Assert.Contains("-routes 0.0.0.0/0", args);
        Assert.DoesNotContain("-routes 0.0.0.0/0,::/0", args);
        Assert.Contains("-address6 fd13:37::3/128", args);
        Assert.Contains("-routes6 ::/0", args);
        Assert.Contains("-dns6 fd13:37::1", args);
        Assert.Contains("-wg-tcp-bridge 127.0.0.1:51821", args);
        Assert.Contains("-emit-stats", args);
    }

    [Fact]
    public void TunnelStatsLinesAreParsedAndRaisedOverPipe()
    {
        var process = ReadyProcess();
        process.Output.Enqueue("STATS rx=1234 tx=5678");
        var session = new WgTunnelSession(new StubHost(process));

        WgTunnelSession.TunnelStatsSnapshot? received = null;
        using var done = new ManualResetEventSlim();
        session.TunnelStatsChanged += snap =>
        {
            received = snap;
            done.Set();
        };

        Assert.True(session.Connect(Params(), "192.168.1.13", emitStats: true).Ok);
        Assert.True(done.Wait(TimeSpan.FromSeconds(5)), "STATS line was never reported");
        Assert.Equal(new WgTunnelSession.TunnelStatsSnapshot(1234, 5678), received);
        Assert.Equal(received, session.LatestTunnelStats);
    }
}
