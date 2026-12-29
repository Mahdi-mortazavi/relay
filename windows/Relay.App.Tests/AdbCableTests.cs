using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using System.Text;
using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// The USB cable against a stand-in adb server that speaks the real one's
/// protocol. The real server and a live phone are <c>cable-e2e.sh</c>'s job.
/// </summary>
public class AdbCableTests
{
    private const string OnePhone = "R58M123 device product:a30s model:SM_A307FN device:a30s transport_id:1\n";

    private static AdbCable.Phone P(string serial, string state = "device", string? model = "Pixel_7") =>
        new(serial, state, model);

    [Theory]
    [InlineData("ERR_USB_NO_PHONE")]
    [InlineData("ERR_USB_NO_PHONE", "192.168.1.5:5555/device", "adb-R58-x._adb-tls-connect._tcp/device")]
    [InlineData("ERR_USB_NO_PHONE", "R58/offline")]
    [InlineData("ERR_USB_UNAUTHORIZED", "R58/unauthorized")]
    [InlineData("ERR_USB_UNAUTHORIZED", "R58/unauthorized", "emulator-5554/device")]
    [InlineData("ERR_USB_MANY_PHONES", "R58/device", "R59/device")]
    [InlineData(null, "R58/device", "R59/unauthorized", "emulator-5554/device", "192.168.1.5:5555/device")]
    [InlineData(null, "emulator-5554/device")]
    public void ChoosesTheOnePhoneOnACable(string? error, params string[] phones)
    {
        var (phone, code) = AdbCable.Choose(phones.Select(p => p.Split('/')).Select(p => P(p[0], p[1])).ToList());

        Assert.Equal(error, code);
        Assert.Equal(error is null ? phones[0].Split('/')[0] : null, phone?.Serial);
    }

    [Fact]
    public void ANamedPhoneIsTheOnlyOneThatWillDo()
    {
        AdbCable.Phone[] both = [P("A", model: "Pixel_7"), P("B", model: "SM_A307FN")];

        Assert.Equal("B", AdbCable.Choose(both, "SM-A307FN").Phone?.Serial);
        Assert.Equal("ERR_USB_OTHER_PHONE", AdbCable.Choose(both, "Pixel 8").ErrorCode);
    }

    [Theory]
    [InlineData("Pixel 7", "Pixel_7", true)]
    [InlineData("SM-A307FN", "SM_A307FN", true)]
    [InlineData("Pixel 7", "Pixel_7a", false)]
    [InlineData("Pixel 7", null, false)]
    // The beacon cuts a name at 32 characters.
    [InlineData("Android SDK built for x86_64 with", "Android_SDK_built_for_x86_64_with_more", true)]
    public void AModelIsTheSameHoweverAdbWritesIt(string name, string? model, bool same) =>
        Assert.Equal(same, AdbCable.SameModel(name, model));

    [Fact]
    public void OpensBothPortsAndRemovesExactlyThose()
    {
        using var adb = new FakeAdb(OnePhone);
        var cable = new AdbCable(adb.Port, () => throw new Xunit.Sdk.XunitException("a server is already running"));

        var link = cable.Open("SM-A307FN").Link!;

        Assert.Equal(["tcp:47655", "tcp:51821"], adb.Forwards.Values.Order());
        Assert.Equal("tcp:47655", adb.Forwards[link.PairingPort]);
        Assert.Equal("tcp:51821", adb.Forwards[link.TunnelPort]);
        Assert.Equal($"127.0.0.1:{link.TunnelPort}", link.TunnelEndpoint);

        adb.Forwards[9999] = "tcp:8080"; // Android Studio's
        cable.Close(link);
        Assert.Equal([9999], adb.Forwards.Keys);
        cable.Close(link); // the cable took them already: not an error
    }

    [Fact]
    public void AFailedSecondForwardLeavesNothingBehind()
    {
        using var adb = new FakeAdb(OnePhone) { Refuse = "tcp:51821" };

        Assert.Equal("ERR_USB_FORWARD_FAILED", new AdbCable(adb.Port).Open().ErrorCode);
        Assert.Empty(adb.Forwards);
    }

    [Fact]
    public void APulledCableGetsItsPortBack()
    {
        using var adb = new FakeAdb(OnePhone);
        var cable = new AdbCable(adb.Port);
        var link = cable.Open().Link!;

        Assert.False(cable.Restore(link)); // still there
        adb.Forwards.Clear();
        Assert.True(cable.Restore(link));
        Assert.Equal("tcp:51821", adb.Forwards[link.TunnelPort]);
    }

    [Fact]
    public void WithNoServerAndNoAdbItSaysSo()
    {
        Assert.Equal("ERR_USB_NO_ADB", new AdbCable(FreePort(), () => null).Open().ErrorCode);
        Assert.Equal("ERR_USB_FORWARD_FAILED", new AdbCable(FreePort(), () => false).Open().ErrorCode);
    }

    [Fact]
    public void StartsAServerOnlyWhenThereIsNone()
    {
        FakeAdb? started = null;
        var port = FreePort();
        try
        {
            var cable = new AdbCable(port, () => { started = new FakeAdb(OnePhone, port); return true; });
            Assert.NotNull(cable.Open().Link);
        }
        finally
        {
            started?.Dispose();
        }
    }

    [Fact]
    public void AServerThatWasStoppedIsNotStartedAgainToCleanUp()
    {
        var starts = 0;
        var cable = new AdbCable(FreePort(), () => { starts++; return true; });
        var link = new AdbCable.Link("R58M123", null, 1, 2);

        Assert.False(cable.Restore(link));
        cable.Close(link);
        Assert.Equal(0, starts);
    }

    [Fact]
    public void WaitsForAPhoneThatIsStillAppearing()
    {
        using var adb = new FakeAdb("", then: OnePhone);
        Assert.NotNull(new AdbCable(adb.Port, look: TimeSpan.FromMilliseconds(1)).Open().Link);
    }

    private static int FreePort()
    {
        using var probe = new TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        return ((IPEndPoint)probe.LocalEndpoint).Port;
    }

    /// <summary>The adb server's side of the requests Relay makes.</summary>
    internal sealed class FakeAdb : IDisposable
    {
        private readonly TcpListener _listener;
        private readonly Queue<string> _phones;

        public ConcurrentDictionary<int, string> Forwards { get; } = new();
        public string? Refuse { get; init; }

        /// <summary>What the phone's shell says to a command.</summary>
        public Func<string, byte[]>? Shell { get; init; }

        /// <summary>Told what adb's daemon on the phone is asked, which then restarts.</summary>
        public Action<string>? Daemon { get; init; }

        public int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;

        public FakeAdb(string phones, int port = 0, string? then = null)
        {
            _phones = new Queue<string>(then is null ? [phones] : [phones, then]);
            _listener = new TcpListener(IPAddress.Loopback, port);
            _listener.Start();
            new Thread(Serve) { IsBackground = true }.Start();
        }

        private void Serve()
        {
            try
            {
                while (true)
                {
                    using var client = _listener.AcceptTcpClient();
                    var stream = client.GetStream();
                    var request = Read(stream, Convert.ToInt32(Read(stream, 4), 16));
                    if (request == "host:transport:R58M123" && Shell is not null)
                    {
                        stream.Write("OKAY"u8);
                        request = Read(stream, Convert.ToInt32(Read(stream, 4), 16));
                        if (Daemon is not null && request.StartsWith("tcpip:"))
                        {
                            Daemon(request);
                            Forwards.Clear(); // As adb does when the phone goes.
                            stream.Write("OKAYrestarting in TCP mode"u8);
                            continue;
                        }
                        Assert.StartsWith("exec:", request);
                        stream.Write([.. "OKAY"u8, .. Shell(request["exec:".Length..])]);
                        continue;
                    }
                    stream.Write(Encoding.ASCII.GetBytes(Answer(request)));
                }
            }
            catch (Exception e) when (e is SocketException or IOException or InvalidOperationException)
            {
                // Disposed.
            }
        }

        private string Answer(string request)
        {
            static string Block(string s) => $"{s.Length:x4}{s}";
            if (request == "host:devices-l")
                return "OKAY" + Block(_phones.Count > 1 ? _phones.Dequeue() : _phones.Peek());

            if (request == "host:list-forward")
                return "OKAY" + Block(string.Concat(Forwards.Select(f => $"R58M123 tcp:{f.Key} {f.Value}\n")));

            const string forward = "host-serial:R58M123:forward:", kill = "host-serial:R58M123:killforward:tcp:";
            if (request.StartsWith(forward))
            {
                var ends = request[forward.Length..].Split(';');
                if (ends[1] == Refuse) return "OKAYFAIL" + Block("cannot bind listener");
                var asked = int.Parse(ends[0]["tcp:".Length..]);
                var port = asked == 0 ? FreePort() : asked;
                Forwards[port] = ends[1];
                return "OKAYOKAY" + (asked == 0 ? Block(port.ToString()) : "");
            }
            if (request.StartsWith(kill))
                return Forwards.TryRemove(int.Parse(request[kill.Length..]), out _)
                    ? "OKAYOKAY"
                    : "OKAYFAIL" + Block("listener not found");
            return "FAIL" + Block("unknown host service");
        }

        private static string Read(Stream stream, int length)
        {
            var buffer = new byte[length];
            stream.ReadExactly(buffer);
            return Encoding.ASCII.GetString(buffer);
        }

        public void Dispose() => _listener.Stop();
    }
}
