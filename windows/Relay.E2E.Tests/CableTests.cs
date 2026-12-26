using System.Diagnostics;
using System.Net.Sockets;
using Relay.Core;
using Xunit;
using Xunit.Abstractions;

namespace Relay.E2E.Tests;

/// <summary>
/// The USB cable (ADR-0014) as the Windows app uses it, against the real adb
/// server and a live phone that is sharing. `.github/scripts/shizuku-e2e.sh` puts
/// the phone under a VPN that this PC cannot get through on the network, taps
/// Allow, and requires each of these by name.
///
///   RELAY_CABLE_PC   wg/cmd/vpnlab, which handshakes and sends a packet
///   RELAY_CABLE_LOG  where its output goes
/// </summary>
[Trait("Category", "Cable")]
public sealed class CableTests(ITestOutputHelper output)
{
    private readonly AdbCable _cable = new();

    [Fact]
    public void ThePcGetsInOverTheCableAndLeavesNoForwardBehind()
    {
        var before = Adb("forward --list");
        var link = Open();
        try
        {
            Assert.True(AdbCable.SameModel(Adb("shell getprop ro.product.model").Trim(), link.Model),
                $"adb's '{link.Model}' was not taken for the phone's own name");

            var pairing = Pair(link);
            Assert.True(pairing.Ok, $"the phone did not pair over the cable: {pairing.ErrorCode}");

            var said = Run(Environment.GetEnvironmentVariable("RELAY_CABLE_PC")!,
                $"cable 127.0.0.1:{link.PairingPort} {link.TunnelEndpoint}");
            File.WriteAllText(Environment.GetEnvironmentVariable("RELAY_CABLE_LOG")!, said);
            Assert.Contains("ANSWERED THROUGH THE VPN", said);
        }
        finally
        {
            _cable.Close(link);
        }
        Assert.Equal(before, Adb("forward --list"));
    }

    [Fact]
    public void WithTheCableOutThePhoneServesNobodyOnLoopback()
    {
        var link = Open();
        try
        {
            Assert.True(Pair(link).Ok, "the phone has to be answering before the cable goes");

            Adb("shell dumpsys battery unplug");
            // Relay looks once a second. A closed port is an immediate end of stream;
            // a phone that merely ignored us would hold the line open.
            Assert.True(WaitUntil(() => ClosesAtOnce(link.TunnelPort)), "the tunnel's port is still served");
            Assert.True(WaitUntil(() => ClosesAtOnce(link.PairingPort)), "the pairing port is still served");
            Assert.Equal("ERR_HOST_UNREACHABLE", Pair(link).ErrorCode);

            Adb("shell dumpsys battery reset");
            Assert.True(WaitUntil(() => !ClosesAtOnce(link.TunnelPort)), "the cable came back and its port did not");
            Assert.True(Pair(link).Ok, "the phone does not pair after the cable came back");
        }
        finally
        {
            Adb("shell dumpsys battery reset");
            _cable.Close(link);
        }
    }

    private AdbCable.Link Open()
    {
        var opened = _cable.Open();
        Assert.True(opened.Link is not null, $"the cable did not open: {opened.ErrorCode}");
        output.WriteLine($"opened {opened.Link}");
        return opened.Link!;
    }

    private static PairingClient.Result Pair(AdbCable.Link link) =>
        new PairingClient().Fetch("127.0.0.1", link.PairingPort, "CABLE-LAB");

    /// <summary>adb accepts for the phone and hangs up when nothing there takes it.</summary>
    private static bool ClosesAtOnce(int port)
    {
        using var client = new TcpClient("127.0.0.1", port) { ReceiveTimeout = 1500 };
        try
        {
            return client.GetStream().Read(new byte[1]) == 0;
        }
        catch (IOException e) when (e.InnerException is SocketException { SocketErrorCode: SocketError.TimedOut or SocketError.WouldBlock })
        {
            return false;
        }
        catch (IOException)
        {
            return true; // reset
        }
    }

    private static bool WaitUntil(Func<bool> done)
    {
        for (var until = DateTime.UtcNow.AddSeconds(8); DateTime.UtcNow < until; Thread.Sleep(300))
            if (done()) return true;
        return false;
    }

    private static string Adb(string arguments) => Run("adb", arguments);

    private static string Run(string program, string arguments)
    {
        using var process = Process.Start(new ProcessStartInfo(program, arguments) { RedirectStandardOutput = true })!;
        var said = process.StandardOutput.ReadToEnd();
        process.WaitForExit();
        return said;
    }
}
