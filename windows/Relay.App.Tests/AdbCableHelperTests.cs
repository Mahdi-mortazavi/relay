using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// Starting Relay's helper over the cable (ADR-0017), against an adb server that
/// answers as a phone would. `CableTests` does it with a real one.
/// </summary>
public class AdbCableHelperTests
{
    private const string Serial = "R58M123", Path = "/data/app/~~Zx1-_a==/io.relay.app-Qk2==/base.apk";

    private static readonly byte[] Certificate = Encoding.ASCII.GetBytes("Relay's certificate");
    private static readonly string Sha = Convert.ToHexString(SHA256.HashData(Certificate));
    private static readonly JsonElement Contract = SharedContracts.Json("test-vectors.json").RootElement.GetProperty("ownHelper");

    private static string Command(string name) => Contract.GetProperty("commands").GetProperty(name).GetString()!;

    [Fact]
    public void TheCommandsAreTheContracts()
    {
        Assert.Equal(Command("ask"), AdbCable.AskCommand("LAPTOP-7", "192.168.1.14"));
        Assert.Equal(Command("askWithoutHost"), AdbCable.AskCommand("LAPTOP-7", null));
        Assert.Equal(Command("start"), AdbCable.StartCommand(Path));
        Assert.Equal(Command("keptPort"), AdbCable.KeptPortCommand);
        Assert.Equal(Command("keep"), AdbCable.KeepRequest);
    }

    [Fact]
    public void TheAnswersAreReadAsTheContractSays()
    {
        var answers = Contract.GetProperty("answers").EnumerateArray().ToList();
        Assert.NotEmpty(answers);
        foreach (var a in answers)
        {
            var wanted = new AdbCable.HelperAnswer(
                a.GetProperty("answer").GetString()!,
                a.TryGetProperty("host", out var host) ? host.GetString() : null,
                a.TryGetProperty("port", out var port) ? port.GetInt32() : 0,
                a.TryGetProperty("keep", out var keep) && keep.GetBoolean());
            Assert.Equal(wanted, AdbCable.ParseAnswer(a.GetProperty("line").GetString()!));
        }
    }

    [Theory]
    [InlineData("PC;reboot", null, "--arg PCreboot")]
    [InlineData("$(id) `x`", null, "--arg idx")]
    [InlineData("رایانه", null, "--arg PC")]
    [InlineData("--user", null, "--arg user")]
    [InlineData("PC", "1.2.3.4; reboot", "--arg PC")]
    public void NothingInANameOrAnAddressReachesThePhonesShell(string name, string? host, string end) =>
        Assert.EndsWith(end, AdbCable.AskCommand(name, host));

    [Theory]
    [InlineData("package:" + Path + "\r\n", Path)]
    [InlineData("", null)]
    [InlineData("package:/data/app/a/base.apk\npackage:/data/app/a/split_x.apk", null)]
    [InlineData("package:/data/app/a b/base.apk", null)]
    [InlineData("package:/data/app/$(reboot)/base.apk", null)]
    [InlineData("package:/data/app/x;reboot/base.apk", null)]
    [InlineData("Error: java.lang.SecurityException", null)]
    public void OnlyAPlainPathIsUsed(string said, string? path) => Assert.Equal(path, AdbCable.ParseApkPath(said));

    [Fact]
    public void APhoneThatAllowsItIsStartedAndSaysWhereItIs()
    {
        var phone = new Phone(Certificate, "start", "running 192.168.1.14 51822");
        using var adb = phone.Adb();

        var answer = Cable(adb).StartHelper(Serial, "LAPTOP-7", "192.168.1.14");

        Assert.Equal(new AdbCable.HelperAnswer("running", "192.168.1.14", 51822), answer);
        Assert.Equal([Command("path"), Command("owner"), Command("ask"), Command("start"), Command("await")], phone.Ran);
    }

    [Theory]
    [InlineData("running 192.168.1.14 51822", "running")] // already there
    [InlineData("denied", "denied")]
    [InlineData("no", "no")]
    public void NothingIsStartedUnlessThePhoneSaysSo(string said, string answer)
    {
        var phone = new Phone(Certificate, said, "running 192.168.1.14 51822");
        using var adb = phone.Adb();

        Assert.Equal(answer, Cable(adb).StartHelper(Serial, "LAPTOP-7").Answer);
        Assert.Equal([Command("path"), Command("owner"), Command("askWithoutHost")], phone.Ran);
    }

    [Fact]
    public void AHelperThatIsToBeKeptIsStartedAfterThePhoneWasToldToListen()
    {
        var phone = new Phone(Certificate, "start, keep=yes", "running 192.168.1.14 51822");
        using var adb = phone.Adb();
        adb.Forwards[40001] = "tcp:47655";
        adb.Forwards[40002] = "tcp:51821";
        adb.Forwards[40003] = "tcp:8080"; // somebody else's

        Assert.Equal(new AdbCable.HelperAnswer("running", "192.168.1.14", 51822, Keep: true), Cable(adb).StartHelper(Serial, "LAPTOP-7"));

        Assert.Equal(
            [Command("path"), Command("owner"), Command("askWithoutHost"), Command("keptPort"), Command("keep"), "true", Command("start"), Command("await")],
            phone.Ran);
        Assert.Equal("tcp:47655", adb.Forwards[40001]);
        Assert.Equal("tcp:51821", adb.Forwards[40002]);
        Assert.Equal(2, adb.Forwards.Count);
    }

    [Fact]
    public void APhoneThatListensAlreadyIsNotRestarted()
    {
        var phone = new Phone(Certificate, "start, keep=yes", "running 192.168.1.14 51822") { Listens = "5555" };
        using var adb = phone.Adb();
        Assert.True(Cable(adb).StartHelper(Serial, "LAPTOP-7").Keep);
        Assert.DoesNotContain(Command("keep"), phone.Ran);
    }

    [Fact]
    public void AnAppThatOnlyHasRelaysNameIsNeitherAskedNorRun()
    {
        var phone = new Phone(Encoding.ASCII.GetBytes("somebody else's"), "start", "running 192.168.1.14 51822");
        using var adb = phone.Adb();

        Assert.Equal("no", Cable(adb).StartHelper(Serial, "LAPTOP-7").Answer);
        Assert.Equal([Command("path")], phone.Ran);
    }

    [Theory]
    [InlineData("")] // an older Relay
    [InlineData("    [io.relay.app.helper]:\n      Provider{1f2e3d4 com.evil.app/.HelperProvider}\n")]
    [InlineData("    [io.relay.app.helper]:\n      Provider{1f2e3d4 io.relay.app.evil/.HelperProvider}\n")]
    public void AnotherAppsProviderIsNotAsked(string owner)
    {
        var phone = new Phone(Certificate, "running 192.168.1.66 51822", "no") { Owner = owner };
        using var adb = phone.Adb();

        Assert.Equal("no", Cable(adb).StartHelper(Serial, "LAPTOP-7").Answer);
        Assert.Equal([Command("path"), Command("owner")], phone.Ran);
    }

    [Fact]
    public void AHelperThatDoesNotComeUpIsNo()
    {
        var phone = new Phone(Certificate, "start", "no");
        using var adb = phone.Adb();
        Assert.Equal("no", Cable(adb).StartHelper(Serial, "LAPTOP-7").Answer);
    }

    [Fact]
    public void LookingForThePhoneStartsNoServer()
    {
        var starts = 0;
        using var adb = new AdbCableTests.FakeAdb("R58M123 device model:Pixel_7\n");
        var cable = new AdbCable(adb.Port, () => { starts++; return true; });
        Assert.Equal(Serial, cable.FindReady("Pixel 7")?.Serial);
        Assert.Null(cable.FindReady("Pixel 8"));

        adb.Dispose();
        Assert.Null(cable.FindReady("Pixel 7"));
        Assert.Equal("no", cable.StartHelper(Serial, "LAPTOP-7").Answer);
        Assert.Equal(0, starts);
    }

    private static AdbCable Cable(AdbCableTests.FakeAdb adb) => new(adb.Port, look: TimeSpan.FromMilliseconds(1), certificate: Sha);

    /// <summary>A phone whose Relay is signed with <paramref name="certificate"/>.</summary>
    private sealed class Phone(byte[] certificate, string ask, string await)
    {
        /// <summary>Every command but the reading of the APK.</summary>
        public List<string> Ran { get; } = [];

        /// <summary>The port its debugging says it was told to keep.</summary>
        public string Listens { get; init; } = "";

        public string Owner { get; init; } =
            "ContentProvider Authorities:\n  [io.relay.app.helper]:\n    Provider{1f2e3d4 io.relay.app/.net.lan.HelperProvider}\n";

        public AdbCableTests.FakeAdb Adb() => new("R58M123 device model:Pixel_7\n") { Shell = Run, Daemon = Ran.Add };

        private byte[] Run(string command)
        {
            if (command.StartsWith("tail -c ")) return command.EndsWith(" " + Path) ? ApkCertificateTests.Apk((0x7109871a, [certificate])) : [];
            Ran.Add(command);
            if (command == "pm path io.relay.app") return Encoding.ASCII.GetBytes($"package:{Path}\n");
            if (command.StartsWith("dumpsys ")) return Encoding.ASCII.GetBytes(Owner);
            if (command == Command("keptPort")) return Encoding.ASCII.GetBytes(Listens + "\n");
            if (command.Contains("--method ask")) return Bundle(ask);
            return command.Contains("--method await") ? Bundle(await) : [];
        }

        private static byte[] Bundle(string answer) => Encoding.ASCII.GetBytes($"Result: Bundle[{{answer={answer}}}]\n");
    }
}
