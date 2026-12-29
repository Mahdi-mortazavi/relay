using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Cryptography;
using Microsoft.Win32;
using Relay.Core;
using Xunit;
using Xunit.Abstractions;

namespace Relay.E2E.Tests;

/// <summary>
/// Whole sessions of the published Windows app with the settings people have, against
/// the endpoint the phone ships (wg/cmd/labphone), on a machine whose own way out is
/// taken over and given back.
///
/// Every test ends by checking that nothing of Relay's is left in Windows. While a
/// session is up the runner cannot reach GitHub, which it tolerates for some minutes.
/// So every wait here has an end, and DisposeAsync always gives the network back.
///
/// Run elevated by the "Windows app sessions" job in e2e.yml, which sets:
///   RELAY_PUBLISHED_APP  the folder with Relay.App.dll, relaywg-client.exe and wintun.dll
///   RELAY_LAB_PHONE      labphone.exe, with wintun.dll beside it
/// </summary>
[Trait("Category", "WindowsAppSession")]
[System.Runtime.Versioning.SupportedOSPlatform("windows")]
public sealed class WindowsAppSessionTests(ITestOutputHelper output) : IAsyncLifetime
{
    private const string PhoneAddress = "192.168.213.2";
    private const int HelperPort = 51822; // helperPort in labphone
    private const string EveryNameIs = "203.0.113.80"; // everyName in labphone
    private const string Settings = @"Software\Relay";
    private const string ProxySettings = @"Software\Microsoft\Windows\CurrentVersion\Internet Settings";

    private static readonly string Folder = Environment.GetEnvironmentVariable("RELAY_PUBLISHED_APP")
        ?? throw new InvalidOperationException("RELAY_PUBLISHED_APP is not set");
    private static readonly string AppData = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Relay");
    private static readonly string Marker = Path.Combine(AppData, "persistent-killswitch.armed");
    private static readonly Assembly App = LoadApp();

    /// <summary>The app's own controller, the one its window drives.</summary>
    private static readonly dynamic Controller =
        Service("AppController").GetProperty("Instance")!.GetValue(null)!;

    private Process _phone = null!;
    private string _routes = "";

    private static Assembly LoadApp()
    {
        // Where the app looks for them: beside the running program, which is this test.
        foreach (var file in new[] { "relaywg-client.exe", "wintun.dll" })
            File.Copy(Path.Combine(Folder, file), Path.Combine(AppContext.BaseDirectory, file), overwrite: true);
        // This project has a Relay.Core of its own, and .NET loads one. The job puts the
        // published one in its place; this is so that nobody has to take that on trust.
        if (!File.ReadAllBytes(typeof(WgTunnelSession).Assembly.Location)
                .AsSpan().SequenceEqual(File.ReadAllBytes(Path.Combine(Folder, "Relay.Core.dll"))))
            throw new InvalidOperationException("this is not the published Relay.Core");
        return Assembly.LoadFrom(Path.Combine(Folder, "Relay.App.dll"));
    }

    private static Type Service(string name) => App.GetType("Relay.App.Services." + name, throwOnError: true)!;

    // --- before and after each test ------------------------------------------

    public async Task InitializeAsync()
    {
        // A new user's settings: none.
        Registry.CurrentUser.DeleteSubKeyTree(Settings, throwOnMissingSubKey: false);
        if (Directory.Exists(AppData)) Directory.Delete(AppData, recursive: true);

        _phone = Process.Start(new ProcessStartInfo(
            Environment.GetEnvironmentVariable("RELAY_LAB_PHONE")
            ?? throw new InvalidOperationException("RELAY_LAB_PHONE is not set"))
        {
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            UseShellExecute = false,
        })!;
        Assert.Equal("OK", await _phone.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(30)));
        await Tell("share");
        await Eventually("the phone answers on its own network", 30, () => Reaches(PhoneAddress, 80));
        Assert.True(await OwnInternet(), "this machine has no internet of its own, so nothing below would mean anything");
        _routes = Routes();
    }

    public async Task DisposeAsync()
    {
        try
        {
            foreach (var entry in (System.Collections.IEnumerable)Service("LocalLog").GetMethod("Snapshot")!.Invoke(null, null)!)
                output.WriteLine(entry.ToString());
            Service("LocalLog").GetMethod("Clear")!.Invoke(null, null);
            await ((Task)Controller.DisconnectAsync()).WaitAsync(TimeSpan.FromSeconds(60));
            Controller.DismissError();
        }
        finally
        {
            foreach (var client in Process.GetProcessesByName("relaywg-client")) client.Kill();
            Run(Path.Combine(AppContext.BaseDirectory, "relaywg-client.exe"), "-clear-killswitch");
            _phone.Kill();
            // The app looks for a phone on a cable when the network fails, and adb leaves
            // its server running. That holds this program's output open after it has ended.
            foreach (var adb in Process.GetProcessesByName("adb")) adb.Kill();
        }
    }

    // --- the tests -----------------------------------------------------------

    [Fact]
    [Trait("Group", "sessions")]
    public async Task ASessionWithDefaultSettingsCarriesEverythingAndLeavesNothing()
    {
        var states = new List<string>();
        // More than the state is announced this way, so only what is another one counts.
        Action note = () => { lock (states) { var now = (string)Controller.StateName; if (states.LastOrDefault() != now) states.Add(now); } };
        var received = 0L;
        var sent = 0L;
        Action<WgTunnelSession.TunnelStatsSnapshot> count = s =>
        {
            Interlocked.Exchange(ref received, s.RxBytes);
            Interlocked.Exchange(ref sent, s.TxBytes);
        };
        Controller.StateChanged += note;
        Controller.TunnelStatsChanged += count;
        try
        {
            await Connect();
            lock (states) Assert.Equal(["Preparing", "Advertising", "Connected"], states);
            Assert.False((bool)Controller.LeakProtectionUnavailable);
            Assert.Contains("Relay: block all non-tunnel traffic", Filters());

            const int size = 4 << 20;
            await Carries("198.51.100.7", 8080, size);
            await Carries("2001:db8::7", 8080, 1 << 16);
            await CarriesUdp("198.51.100.8", 3478);
            await ResolvesThroughThePhone();

            await Eventually("the counters say what was carried", 15,
                () => Task.FromResult(Interlocked.Read(ref received) > size && Interlocked.Read(ref sent) > size));
            var facts = (IReadOnlyList<(string Name, string Value)>)Controller.SessionFacts();
            Assert.Contains(facts, f => f.Name == "Phone" && f.Value.StartsWith("answers inside the tunnel"));
            Assert.Contains(facts, f => f.Name == "Guards" && f.Value.StartsWith("leak protection on, kill switch off"));

            // "Check the connection". The lab's internet answers for every address, but it is no
            // web server that says which country this is.
            var checks = (Task<ConnectionCheck.Readings>)Service("ConnectionProbe").GetMethod("ThroughTheTunnel")!.Invoke(null, null)!;
            var readings = await checks.WaitAsync(TimeSpan.FromSeconds(60));
            output.WriteLine(readings.ToString());
            Assert.True(readings is { PhoneAnswers: true, Names: true, Leaks: false });

            Assert.True(await Reaches(PhoneAddress, 80), "the local network is closed, and by default it stays open");
            await Disconnect();
            await NothingIsLeft();
        }
        finally
        {
            Controller.StateChanged -= note;
            Controller.TunnelStatsChanged -= count;
        }
    }

    /// <summary>Windows prefers a fast adapter, or one somebody gave a low number, and waits for its resolver.</summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task NamesAreQuickWhateverTheOtherAdaptersMetricIs()
    {
        var way = Run("powershell", "-NoProfile -Command \"(Get-NetRoute 0.0.0.0/0 | Sort-Object { $_.RouteMetric + $_.InterfaceMetric })[0].ifIndex\"").Trim();
        void Prefer(string metric)
        {
            foreach (var family in new[] { "ipv4", "ipv6" })
                Assert.Contains("Ok.", Run("netsh", $"interface {family} set interface {way} metric={metric} store=active"));
        }
        try
        {
            Prefer("1");
            await Connect();
            for (var turn = 0; turn < 3; turn++) await ResolvesThroughThePhone();
            await Carries("198.51.100.7", 80, 1 << 16); // and the default route is still the tunnel's
            await Disconnect();
        }
        finally
        {
            Prefer("automatic");
        }
        await NothingIsLeft();
    }

    [Fact]
    [Trait("Group", "sessions")]
    public async Task ReconnectingStraightAwayWorksEveryTime()
    {
        for (var turn = 0; turn < 3; turn++)
        {
            await Connect(); // at once after the last disconnect
            await Carries("198.51.100.7", 80, 1 << 16);
            await Disconnect();
        }
        await NothingIsLeft();
    }

    [Theory]
    [Trait("Group", "sessions")]
    [InlineData(false, false)]
    [InlineData(true, false)] // as soon as there is something to cancel
    [InlineData(false, true)]
    public async Task CancellingAConnectionThatIsNotAnsweredStopsItNow(bool atOnce, bool persistentKillSwitch)
    {
        if (persistentKillSwitch)
        {
            SetSwitch("KillSwitch", true);
            Save(new LeakExclusions { PersistKillSwitch = true });
        }
        await Tell("mute");
        var payload = await Pair();
        var connecting = (Task)Controller.ConnectAsync(payload);
        await Eventually("the tunnel is being set up", 30, () => Task.FromResult(atOnce
            ? Process.GetProcessesByName("relaywg-client").Length > 0
            : Filters().Contains("Relay: ")));
        if (!atOnce) Assert.Equal(persistentKillSwitch, File.Exists(Marker));

        var cancel = Stopwatch.StartNew();
        await ((Task)Controller.DisconnectAsync()).WaitAsync(TimeSpan.FromSeconds(60));
        await connecting.WaitAsync(TimeSpan.FromSeconds(60));
        cancel.Stop();
        output.WriteLine($"cancelled in {cancel.Elapsed.TotalSeconds:F1} s");
        Assert.Equal("Idle", (string)Controller.StateName);
        Assert.Null((string?)Controller.ErrorCode);
        Assert.False(File.Exists(Marker));
        await NothingIsLeft();
        // Left alone, the attempt gives up by itself after twenty seconds.
        Assert.True(cancel.Elapsed < TimeSpan.FromSeconds(8), $"Cancel took {cancel.Elapsed.TotalSeconds:F1} s");

        await Tell("unmute");
        await Connect();
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    /// <summary>
    /// The network has failed and the attempt is looking for a cable, which takes adb some
    /// seconds, when the person cancels and connects again.
    /// </summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task ACancelledAttemptLeavesTheNextOneAlone()
    {
        await Tell("mute");
        var first = (Task)Controller.ConnectAsync(await Pair());
        await Eventually("the tunnel is tried", 30,
            () => Task.FromResult(Process.GetProcessesByName("relaywg-client").Length > 0));
        await Eventually("the network has failed", 40,
            () => Task.FromResult(Process.GetProcessesByName("relaywg-client").Length == 0));
        Assert.False(first.IsCompleted, "the attempt was over before it could be cancelled");
        await Disconnect();
        await Tell("unmute");
        await Connect();
        Assert.False(first.IsCompleted, "the first attempt ended too early to do any harm");

        await first.WaitAsync(TimeSpan.FromSeconds(60));
        await Task.Delay(TimeSpan.FromSeconds(6)); // the app looks at its tunnel every five
        Assert.Equal("Connected", (string)Controller.StateName);
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    [Fact]
    [Trait("Group", "sessions")]
    public async Task AFailedConnectionDoesNotSpoilTheNext()
    {
        await Tell("mute");
        await ((Task)Controller.ConnectAsync(await Pair())).WaitAsync(TimeSpan.FromSeconds(120));
        Assert.Equal("Error", (string)Controller.StateName);
        Assert.Equal("ERR_WG_NO_HANDSHAKE", (string)Controller.ErrorCode);
        await NothingIsLeft();

        await Tell("unmute");
        Controller.DismissError();
        await Connect();
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    /// <summary>The long typed code names no phone, and it used to end at the network's failure.</summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task APhoneWithoutANameIsLookedForOnTheCableToo()
    {
        await Tell("mute");
        await ((Task)Controller.ConnectAsync(await Pair() with { Name = null })).WaitAsync(TimeSpan.FromSeconds(120));
        Assert.Equal("ERR_WG_NO_HANDSHAKE", (string)Controller.ErrorCode);
        Assert.StartsWith("ERR_USB_", (string?)Controller.CableError); // there is no phone on this machine
        await NothingIsLeft();
    }

    [Fact]
    [Trait("Group", "sessions")]
    public async Task BlockingTheLocalNetworkBlocksItAndNotThePhone()
    {
        Save(new LeakExclusions { BlockLan = true });
        await Connect();
        Assert.False(await Reaches(PhoneAddress, 80), "the local network is still open");
        await Carries("198.51.100.7", 80, 1 << 16); // the phone is on that network
        await Disconnect();
        Assert.True(await Reaches(PhoneAddress, 80), "the local network stayed closed");
        await NothingIsLeft();
    }

    [Fact]
    [Trait("Group", "sessions")]
    public async Task APersistentKillSwitchOutlivesItsTunnelAndIsRemoved()
    {
        SetSwitch("KillSwitch", true);
        Save(new LeakExclusions { PersistKillSwitch = true });

        // Disconnect takes it down.
        await Connect();
        await Carries("198.51.100.7", 80, 1 << 16);
        Assert.True(File.Exists(Marker));
        await Disconnect();
        Assert.False(File.Exists(Marker));
        await NothingIsLeft();

        // A tunnel that dies does not, and Disconnect still does.
        await Connect();
        await KillTheTunnel();
        await Disconnect();
        Assert.False(File.Exists(Marker));
        await NothingIsLeft();

        // Neither does an app that dies with it, and the next launch does.
        await Connect();
        await KillTheTunnel();
        var next = NextLaunch();
        Assert.True((bool)next.RecoverIfCrashed());
        Assert.Equal("Idle", (string)next.StateName);
        Assert.False(File.Exists(Marker));
        Controller.DismissError();
        await NothingIsLeft();
    }

    /// <summary>
    /// "Ask for permission only once" (ADR-0022). This runner is never asked, so what is proved
    /// is what runs: the protected copy, by Windows and not by the app, from the second time on.
    /// </summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task APermissionThatIsKeptStartsTheProtectedCopy()
    {
        string Runs() => Process.GetProcessesByName("relaywg-client").Single().MainModule!.FileName;
        var copy = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Relay Tunnel");
        var me = ServiceTunnel.Me()!;
        Process.EnterDebugMode(); // To look at, and to end, what Windows itself runs.
        SetSwitch("PermissionOnce", true);
        try
        {
            await Connect();
            Assert.StartsWith(AppContext.BaseDirectory, Runs());
            Assert.True(ServiceTunnel.Exists(me), "the first connection did not leave the service");
            await Disconnect();
            await NothingIsLeft();

            for (var turn = 0; turn < 2; turn++)
            {
                await Connect();
                Assert.StartsWith(copy, Runs());
                // Its program is not beside the app's, and the app has to hear the phone all the same.
                Assert.Contains("Relay: permit Relay beacon discovery outbound", Filters());
                await Carries("198.51.100.7", 80, 1 << 20);
                await ResolvesThroughThePhone();
                Assert.False(await OwnInternet(), "traffic went around the tunnel");
                await Disconnect();
                await NothingIsLeft();
            }

            // A phone that is cut off is noticed, and followed when its helper stands somewhere else.
            await Connect();
            await Task.Delay(TimeSpan.FromSeconds(8)); // Until the phone has answered on the line.
            await Tell("helper");
            await Eventually("the app says that it is reconnecting", 40, () => Task.FromResult((bool)Controller.Reconnecting));
            await ((Task)Controller.RoamAsync(PhoneAddress, HelperPort)).WaitAsync(TimeSpan.FromSeconds(10));
            await Eventually("the app says that the phone is back", 30, () => Task.FromResult(!(bool)Controller.Reconnecting));
            await Carries("198.51.100.7", 80, 1 << 16);
            await Disconnect();
            await NothingIsLeft();
            await Tell("home");

            // Killed, with a kill switch that outlives it. The service is also what removes that.
            SetSwitch("KillSwitch", true);
            Save(new LeakExclusions { PersistKillSwitch = true });
            await Connect();
            Assert.StartsWith(copy, Runs());
            await KillTheTunnel();
            await Disconnect();
            Assert.False(File.Exists(Marker));
            await NothingIsLeft();
        }
        finally
        {
            await ((Task)Controller.DisconnectAsync()).WaitAsync(TimeSpan.FromSeconds(60));
            SetSwitch("PermissionOnce", false);
        }
        Assert.False(ServiceTunnel.Exists(me));
        Assert.False(Directory.Exists(copy));
    }

    /// <summary>
    /// The phone's helper comes up while this PC is waiting for its first answer. That answer never
    /// comes at the old port, and the attempt used to run out and have to be made again.
    /// </summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task APhoneThatGoesOverToItsHelperIsFollowedWhileConnecting()
    {
        var payload = await Pair();
        await Tell("helper");
        var connecting = (Task)Controller.ConnectAsync(payload);
        await Eventually("only the phone is still missing", 40, () => Task.FromResult(!(bool)Controller.WindowsMayAsk));
        await Task.Delay(TimeSpan.FromSeconds(4));
        Assert.Equal("Preparing", (string)Controller.StateName);
        await ((Task)Controller.RoamAsync(PhoneAddress, HelperPort)).WaitAsync(TimeSpan.FromSeconds(10));
        await connecting.WaitAsync(TimeSpan.FromSeconds(40));
        Assert.Equal("Connected", (string)Controller.StateName);
        Assert.Equal(HelperPort, (int)Controller.Payload.Port);
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    /// <summary>For a VPN on the phone that lets UDP out beside it: nothing but lookups may be sent, and all else goes on.</summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task WithUdpBlockedOnlyLookupsUseIt()
    {
        Save(new LeakExclusions { BlockUdp = true });
        await Connect();
        await Carries("198.51.100.7", 443, 1 << 20);
        await ResolvesThroughThePhone();
        foreach (var address in new[] { "198.51.100.8", "2001:db8::8" })
        {
            await Assert.ThrowsAnyAsync<Exception>(async () =>
            {
                using var client = new UdpClient(address, 3478);
                await client.SendAsync(new byte[20]);
                await client.ReceiveAsync().WaitAsync(TimeSpan.FromSeconds(3));
            });
        }
        // The two ends of the tunnel still talk: that is how a phone that stops is told from one that is lost.
        await Task.Delay(TimeSpan.FromSeconds(8));
        await Tell("unshare");
        await Eventually("the app says that the phone stopped sharing", 15,
            () => Task.FromResult((string)Controller.StateName == "Error"));
        Assert.Equal("ERR_PHONE_STOPPED", (string)Controller.ErrorCode);
        await NothingIsLeft();
        Controller.DismissError();

        Save(new LeakExclusions());
        await Tell("share");
        await Connect();
        await CarriesUdp("198.51.100.8", 3478);
        await Disconnect();
        await NothingIsLeft();
    }

    /// <summary>An excluded range goes around the tunnel, and a killed tunnel leaves no way there behind.</summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task AnExcludedRangeStaysOutsideAndAKilledTunnelLeavesNoRoute()
    {
        Save(new LeakExclusions { ExcludeCidrs = ["1.0.0.0/24"] });
        await Connect();
        Assert.True(await OwnInternet("1.0.0.1"), "the excluded range cannot be reached around the tunnel");
        await Carries("198.51.100.7", 80, 1 << 16); // and the rest is in it
        await ResolvesThroughThePhone();

        Process.GetProcessesByName("relaywg-client").Single().Kill();
        await Eventually("the app notices that its tunnel died", 20,
            () => Task.FromResult((string)Controller.StateName == "Error"));
        await NothingIsLeft();
    }

    /// <summary>What 2.12.0 leaves on disk and in the registry, one of them after a crash in Fast Mode.</summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task TheSettingsOf212StillWork()
    {
        const string applied = "socks=socks5://192.168.43.1:1080";
        Directory.CreateDirectory(AppData);
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var identity = key.ExportPkcs8PrivateKey();
        var identityPath = Path.Combine(AppData, "device-identity.p8");
        File.WriteAllBytes(identityPath, identity);
        File.WriteAllText(Path.Combine(AppData, "proxy-backup.json"),
            $$"""{"Original":{"Enabled":false,"Server":null,"Override":null,"AutoConfigUrl":null},"AppliedServer":"{{applied}}"}""");
        using (var settings = Registry.CurrentUser.CreateSubKey(Settings))
        {
            // None of them what a new user has.
            settings.SetValue("BlockLeaks", 0);
            settings.SetValue("KillSwitch", 1);
            settings.SetValue("AutoUpdate", 0);
            foreach (var (name, on) in new[] { ("LeakProtection", false), ("KillSwitch", true), ("AutoUpdate", false) })
                Assert.Equal(on, (bool)Service(name).GetMethod("IsEnabled")!.Invoke(null, null)!);
            settings.SetValue("BlockLeaks", 1);
        }
        using var proxy = Registry.CurrentUser.CreateSubKey(ProxySettings);
        proxy.SetValue("ProxyEnable", 1);
        proxy.SetValue("ProxyServer", applied);
        try
        {
            Assert.True((bool)NextLaunch().RecoverIfCrashed());
            Assert.Equal(0, proxy.GetValue("ProxyEnable"));
            Assert.Null(proxy.GetValue("ProxyServer"));
        }
        finally
        {
            proxy.SetValue("ProxyEnable", 0);
            proxy.DeleteValue("ProxyServer", throwOnMissingValue: false);
        }

        // The phone knows this PC by its key, so the key has to be the same one.
        var loaded = DeviceIdentity.TryLoadOrCreate(identityPath);
        Assert.Equal(Convert.ToBase64String(key.ExportSubjectPublicKeyInfo()[^65..]), loaded!.PublicKey);
        Assert.Equal(identity, File.ReadAllBytes(identityPath));

        await Connect();
        Assert.Contains("Relay: block all non-tunnel traffic", Filters());
        Assert.Contains((IReadOnlyList<(string Name, string Value)>)Controller.SessionFacts(),
            f => f.Name == "Guards" && f.Value.StartsWith("leak protection on, kill switch on"));
        Assert.True(await Reaches(PhoneAddress, 80), "2.12 had no switch that closes the local network");
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    [Fact]
    [Trait("Group", "phone-dies")]
    public async Task APhoneThatDiesGivesTheInternetBackAndCanBeUsedAgain()
    {
        await Connect();
        // Out of reach for a moment, and the session goes on.
        await Tell("mute");
        Assert.False(await OwnInternet(), "traffic went around the tunnel");
        await Eventually("the app says that it is reconnecting", 40,
            () => Task.FromResult((bool)Controller.Reconnecting));
        await Tell("unmute");
        await Eventually("the same session carries traffic again", 40, () => Reaches("198.51.100.7", 80));
        await Eventually("the app says that the phone is back", 10,
            () => Task.FromResult(!(bool)Controller.Reconnecting));
        Assert.Equal("Connected", (string)Controller.StateName);

        // The person presses Stop on the phone.
        await Tell("unshare");
        await Eventually("the app says that the phone stopped sharing", 15,
            () => Task.FromResult((string)Controller.StateName == "Error"));
        Assert.Equal("ERR_PHONE_STOPPED", (string)Controller.ErrorCode);
        await NothingIsLeft();
        await Tell("share");
        Controller.DismissError();
        await Connect();

        // Its battery runs out, and it says nothing. Not in the first seconds: a phone that
        // has never answered on the line cannot be told from an older Relay (ADR-0019).
        await Carries("198.51.100.7", 80, 1 << 16);
        await Task.Delay(TimeSpan.FromSeconds(8));
        await Tell("mute");
        await Eventually("the app says that it is reconnecting", 40,
            () => Task.FromResult((bool)Controller.Reconnecting));
        await Eventually("the app says that the phone is gone", 105,
            () => Task.FromResult((string)Controller.StateName == "Error"));
        Assert.Equal("ERR_CONNECTION_LOST", (string)Controller.ErrorCode);
        await NothingIsLeft();

        await Tell("unmute");
        await Tell("share"); // with new keys
        Controller.DismissError();
        await Connect();
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    /// <summary>
    /// A VPN comes up on the phone while this PC is connected. Without it a provider can give
    /// a site the address of its block page, and what Windows and the browsers have kept of
    /// that is wrong from then on.
    /// </summary>
    [Fact]
    [Trait("Group", "sessions")]
    public async Task ANameIsLookedUpAgainWhenThePhoneChangesNetwork()
    {
        async Task<string> Site() => (await Dns.GetHostAddressesAsync("site.example.com", AddressFamily.InterNetwork)
            .WaitAsync(TimeSpan.FromSeconds(20))).Single().ToString();
        await Connect();
        // The adapter coming up empties the cache too, a moment later.
        await Task.Delay(TimeSpan.FromSeconds(5));
        Assert.Equal(EveryNameIs, await Site());
        // GitHub's Windows keeps no names at all, and then only the browsers' half is proved here.
        output.WriteLine($"Windows keeps names: {Run("ipconfig", "/displaydns").Contains("site.example.com")}");
        output.WriteLine(Run("reg", @"query HKLM\SYSTEM\CurrentControlSet\Services\Dnscache\Parameters"));

        // What Chrome and Edge listen to before they let go of their own.
        var heard = new TaskCompletionSource();
        NetworkAddressChangedEventHandler note = (_, _) => heard.TrySetResult();
        NetworkChange.NetworkAddressChanged += note;
        try
        {
            await Tell("network");
            await Eventually("the name has its new address", 25, async () => await Site() == "203.0.113.81");
            await heard.Task.WaitAsync(TimeSpan.FromSeconds(25));
            // And that it was this that Windows announced.
            await Eventually("the app heard it from the phone", 5, () => Task.FromResult(
                ((System.Collections.IEnumerable)Service("LocalLog").GetMethod("Snapshot")!.Invoke(null, null)!)
                .Cast<object>().Any(entry => entry.ToString()!.Contains("takes another way now"))));
        }
        finally
        {
            NetworkChange.NetworkAddressChanged -= note;
        }
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    [Fact]
    [Trait("Group", "kill-switch")]
    public async Task TheKillSwitchHoldsTrafficUntilThePhoneIsBack()
    {
        SetSwitch("KillSwitch", true);
        await Connect();
        await Task.Delay(TimeSpan.FromSeconds(8)); // Until the phone has answered on the line.
        await Tell("mute");
        await Eventually("the app says that it is reconnecting", 40,
            () => Task.FromResult((bool)Controller.Reconnecting));
        Assert.Equal("Connected", (string)Controller.StateName);
        Assert.False(await OwnInternet(), "traffic went around the tunnel");

        await Tell("unmute");
        await Eventually("the app says that the phone is back", 90,
            () => Task.FromResult(!(bool)Controller.Reconnecting));
        await Carries("198.51.100.7", 80, 1 << 16);
        await Disconnect();
        await NothingIsLeft();
    }

    // --- what the window does ------------------------------------------------

    /// <summary>PairAsync in MainWindow.Connecting.cs: the exchange, and the payload made from it.</summary>
    private static async Task<QrPayload> Pair()
    {
        var answer = await Task.Run(() =>
            new PairingClient(identity: DeviceIdentity.ForThisPc).Fetch(PhoneAddress, 47655, Environment.MachineName));
        Assert.True(answer.Ok, $"{answer.ErrorCode} {answer.Detail}");
        return new QrPayload
        {
            V = QrPayloadCodec.SupportedVersion,
            Mode = QrPayload.ModeWireguard,
            Host = answer.Host!,
            Port = answer.Port,
            Name = "Lab phone",
            Wg = answer.Wg,
        };
    }

    private static async Task Connect()
    {
        await ((Task)Controller.ConnectAsync(await Pair())).WaitAsync(TimeSpan.FromSeconds(90));
        Assert.Null((string?)Controller.ErrorCode);
        Assert.Equal("Connected", (string)Controller.StateName);
    }

    private static async Task Disconnect()
    {
        await ((Task)Controller.DisconnectAsync()).WaitAsync(TimeSpan.FromSeconds(60));
        Assert.Equal("Idle", (string)Controller.StateName);
    }

    /// <summary>A controller that remembers nothing, over the same files and registry.</summary>
    private static dynamic NextLaunch() => Activator.CreateInstance(Service("AppController"),
        Activator.CreateInstance(Service("WinInetProxyStore")), Activator.CreateInstance(Service("FileBackupStore")))!;

    private static void SetSwitch(string name, bool on) =>
        Assert.True((bool)Service(name).GetMethod("Set")!.Invoke(null, [on])!);

    private static void Save(LeakExclusions exclusions) => Assert.True(LeakExclusions.Save(exclusions).Ok);

    private async Task KillTheTunnel()
    {
        Process.GetProcessesByName("relaywg-client").Single().Kill();
        await Eventually("the app notices that its tunnel died", 20,
            () => Task.FromResult((string)Controller.StateName == "Error"));
        Assert.Equal("ERR_CONNECTION_LOST", (string)Controller.ErrorCode);
        Assert.True((bool)Controller.LockdownLeft);
        Assert.False(await OwnInternet(), "the kill switch went with the tunnel");
    }

    // --- what the machine says -----------------------------------------------

    private async Task NothingIsLeft()
    {
        await Eventually("the tunnel process is gone", 15,
            () => Task.FromResult(Process.GetProcessesByName("relaywg-client").Length == 0));
        await Eventually("the adapter is gone", 15, () => Task.FromResult(
            NetworkInterface.GetAllNetworkInterfaces().All(a => a.Name != "Relay")));
        await Eventually("the routes are as they were", 15, () => Task.FromResult(Routes() == _routes));
        Assert.DoesNotContain("Relay: ", Filters());
        await Eventually("this machine has its own internet back", 30, () => OwnInternet());
    }

    /// <summary>The routing tables, without the list of adapters above them.</summary>
    private static string Routes()
    {
        var table = Run("route", "print");
        return table[table.IndexOf("IPv4 Route Table", StringComparison.Ordinal)..];
    }

    /// <summary>Every filter in Windows' filter engine, by name.</summary>
    private static string Filters()
    {
        var file = Path.Combine(Path.GetTempPath(), $"filters-{Guid.NewGuid():N}.xml");
        try
        {
            Run("netsh", $"wfp show filters file={file}");
            return File.ReadAllText(file); // finds UTF-16 by its mark, which some builds write
        }
        finally
        {
            File.Delete(file);
        }
    }

    private static string Run(string program, string arguments)
    {
        using var process = Process.Start(new ProcessStartInfo(program, arguments)
        {
            RedirectStandardOutput = true,
            UseShellExecute = false,
        })!;
        var said = process.StandardOutput.ReadToEnd();
        Assert.True(process.WaitForExit(30_000), $"{program} did not finish");
        return said;
    }

    /// <summary>A real web server, which the lab phone's internet does not pass for.</summary>
    private static async Task<bool> OwnInternet(string address = "1.1.1.1")
    {
        try
        {
            using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var client = new TcpClient(AddressFamily.InterNetwork);
            await client.ConnectAsync(address, 80, limit.Token);
            await client.GetStream().WriteAsync("HEAD / HTTP/1.0\r\n\r\n"u8.ToArray(), limit.Token);
            var line = await new StreamReader(client.GetStream()).ReadLineAsync(limit.Token);
            return line?.StartsWith("HTTP/") == true;
        }
        catch (Exception e) when (e is SocketException or IOException or OperationCanceledException)
        {
            return false;
        }
    }

    private static async Task<bool> Reaches(string address, int port)
    {
        try
        {
            using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var client = new TcpClient(IPAddress.Parse(address).AddressFamily);
            await client.ConnectAsync(IPAddress.Parse(address), port, limit.Token);
            return await new StreamReader(client.GetStream()).ReadLineAsync(limit.Token) is not null;
        }
        catch (Exception e) when (e is SocketException or IOException or OperationCanceledException)
        {
            return false;
        }
    }

    // --- traffic, from a program that knows nothing of Relay ------------------

    private static async Task Carries(string address, int port, int size)
    {
        using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(60));
        var target = new IPEndPoint(IPAddress.Parse(address), port);
        using var client = new TcpClient(target.AddressFamily);
        await client.ConnectAsync(target, limit.Token);
        var stream = client.GetStream();

        // The phone was asked for this address, so it did come out there.
        var greeting = new byte[$"{target}\n".Length];
        await stream.ReadExactlyAsync(greeting, limit.Token);
        Assert.Equal($"{target}\n", System.Text.Encoding.ASCII.GetString(greeting));

        var up = RandomNumberGenerator.GetBytes(size);
        var down = new byte[size];
        var sending = stream.WriteAsync(up, limit.Token).AsTask();
        await stream.ReadExactlyAsync(down, limit.Token);
        await sending;
        Assert.True(up.AsSpan().SequenceEqual(down), "what came back is not what was sent");
    }

    private static async Task CarriesUdp(string address, int port)
    {
        using var client = new UdpClient(address, port);
        var sent = RandomNumberGenerator.GetBytes(1000);
        for (var turn = 0; ; turn++)
        {
            await client.SendAsync(sent);
            try
            {
                var answer = await client.ReceiveAsync().WaitAsync(TimeSpan.FromSeconds(3));
                Assert.Equal(sent, answer.Buffer);
                return;
            }
            catch (TimeoutException) when (turn < 3)
            {
                // UDP may lose one.
            }
        }
    }

    /// <summary>By name, the way every program does it. The name is new, so no cache can answer.</summary>
    private static async Task ResolvesThroughThePhone()
    {
        var asked = Stopwatch.StartNew();
        var found = await Dns.GetHostAddressesAsync($"{Guid.NewGuid():N}.example.com", AddressFamily.InterNetwork)
            .WaitAsync(TimeSpan.FromSeconds(20));
        Assert.Equal([IPAddress.Parse(EveryNameIs)], found);
        Assert.True(asked.Elapsed < TimeSpan.FromSeconds(3), $"a name took {asked.Elapsed.TotalSeconds:F1} s");
    }

    // --- small things --------------------------------------------------------

    private async Task Tell(string command)
    {
        await _phone.StandardInput.WriteLineAsync(command);
        Assert.Equal("OK", await _phone.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(10)));
    }

    private async Task Eventually(string what, int seconds, Func<Task<bool>> isTrue)
    {
        var waited = Stopwatch.StartNew();
        while (!await isTrue())
        {
            Assert.True(waited.Elapsed < TimeSpan.FromSeconds(seconds), $"not within {seconds} s: {what}");
            await Task.Delay(250);
        }
        output.WriteLine($"{what}: after {waited.Elapsed.TotalSeconds:F1} s");
    }
}
