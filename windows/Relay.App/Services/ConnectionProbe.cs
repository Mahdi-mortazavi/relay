using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using Relay.Core;

namespace Relay.App.Services;

/// <summary>
/// Asks what <see cref="ConnectionCheck"/> judges. The only place in Relay that asks anybody on
/// the internet something for its own sake, and only when the person presses the button
/// (docs/adr/0023-check-the-connection.md).
/// </summary>
public static class ConnectionProbe
{
    /// <summary>Asked by number, so that it can answer while names do not work.</summary>
    private const string Trace = "https://1.1.1.1/cdn-cgi/trace";
    private static readonly string[] Others = ["9.9.9.9", "8.8.8.8"];
    private const string SomeName = "www.cloudflare.com";
    private const string StunServer = "stun.cloudflare.com";
    private const int StunPort = 3478;

    private static readonly TimeSpan Patience = TimeSpan.FromSeconds(6);

    public static async Task<ConnectionCheck.Readings> WithoutAConnection(IReadOnlyList<LanDiscovery.Device> phones) => new()
    {
        Network = await Task.Run(() => Adapters().Any()),
        PhoneSeen = phones.Count > 0,
        PhoneBlocked = phones.Count > 0 && phones.All(p => p.RepliesBlocked),
    };

    public static async Task<ConnectionCheck.Readings> ThroughTheTunnel()
    {
        var phone = Task.Run(PhoneAnswers);
        var exit = Exit();
        var others = Task.WhenAll(Others.Select(Reaches));
        var names = Task.Run(NamesWork);
        await Task.WhenAll(phone, exit, others, names);
        var stun = await names ? await Task.Run(StunServerAddress) : null;
        return new()
        {
            Connected = true,
            PhoneAnswers = await phone,
            Exit = await exit,
            Internet = (await exit) is not null || (await others).Any(reached => reached),
            Names = await names,
            // They need the server's address, so they are asked last.
            Leaks = stun is null ? null : await Task.Run(() => Leaks(stun)),
            UdpExit = stun is null ? null : await Task.Run(() => Ask(stun, null)),
            LeakProtection = LeakProtection.IsEnabled(),
            OwnNameServer = ClientPreferences.LoadOrDefault().CustomDnsOverride is not null,
        };
    }

    private static bool? PhoneAnswers()
    {
        try
        {
            using var ping = new Ping();
            for (var i = 0; i < 2; i++)
            {
                if (ping.Send(WgClientConfig.ServerTunnelAddress, 2000).Status == IPStatus.Success) return true;
            }
            return false;
        }
        catch (Exception)
        {
            return null;
        }
    }

    private static async Task<ConnectionCheck.Exit?> Exit()
    {
        try
        {
            // No proxy: the question is where the tunnel comes out.
            using var client = new HttpClient(new SocketsHttpHandler { UseProxy = false, AllowAutoRedirect = false })
            {
                Timeout = Patience, MaxResponseContentBufferSize = 16 << 10,
            };
            return ConnectionCheck.ParseTrace(await client.GetStringAsync(Trace));
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException or InvalidOperationException)
        {
            return null;
        }
    }

    private static async Task<bool> Reaches(string address)
    {
        try
        {
            using var client = new TcpClient(AddressFamily.InterNetwork);
            using var limit = new CancellationTokenSource(Patience);
            await client.ConnectAsync(IPAddress.Parse(address), 443, limit.Token);
            return true;
        }
        catch (Exception e) when (e is SocketException or OperationCanceledException)
        {
            return false;
        }
    }

    private const ushort AddressRecord = 1;
    private const uint BypassCache = 0x8;

    [DllImport("dnsapi.dll", CharSet = CharSet.Unicode, EntryPoint = "DnsQuery_W")]
    private static extern int DnsQuery(string name, ushort type, uint options, IntPtr extra, out IntPtr records, IntPtr reserved);

    [DllImport("dnsapi.dll")]
    private static extern void DnsRecordListFree(IntPtr records, int freeType);

    /// <summary>As every program on this PC asks, and past what Windows remembers.</summary>
    private static bool NamesWork()
    {
        var status = DnsQuery(SomeName, AddressRecord, BypassCache, IntPtr.Zero, out var records, IntPtr.Zero);
        if (records != IntPtr.Zero) DnsRecordListFree(records, 1);
        return status == 0;
    }

    /// <summary>
    /// Whether a program can get an answer from the internet by an adapter of this PC's own. A web
    /// page asks a browser for exactly this over WebRTC, and what it learns is this PC's own address.
    /// </summary>
    private static bool Leaks(IPEndPoint server) => Adapters().AsParallel().Any(adapter => Ask(server, adapter) is not null);

    private static IPEndPoint? StunServerAddress()
    {
        try
        {
            return new(Dns.GetHostAddresses(StunServer, AddressFamily.InterNetwork).First(), StunPort);
        }
        catch (Exception e) when (e is SocketException or InvalidOperationException)
        {
            return null;
        }
    }

    private const SocketOptionName OnlyThisAdapter = (SocketOptionName)31; // IP_UNICAST_IF

    /// <summary>
    /// Where the server says it was asked from, by <paramref name="adapter"/> or, without one, by the
    /// way Windows takes, which is the phone. Empty when it answered and did not say; null when it did not answer.
    /// </summary>
    private static string? Ask(IPEndPoint server, (int Index, IPAddress Address)? adapter)
    {
        try
        {
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp) { ReceiveTimeout = 1500 };
            if (adapter is { } only)
            {
                socket.SetSocketOption(SocketOptionLevel.IP, OnlyThisAdapter, IPAddress.HostToNetworkOrder(only.Index));
                socket.Bind(new IPEndPoint(only.Address, 0));
            }
            var id = RandomNumberGenerator.GetBytes(12);
            var answer = new byte[1500];
            for (var i = 0; i < 2; i++)
            {
                socket.SendTo(ConnectionCheck.StunRequest(id), server);
                try
                {
                    var said = answer.AsSpan(0, socket.Receive(answer));
                    if (ConnectionCheck.IsStunAnswer(said, id)) return ConnectionCheck.StunAddress(said) ?? string.Empty;
                }
                catch (SocketException e) when (e.SocketErrorCode == SocketError.TimedOut)
                {
                    // Once more: a datagram may be lost.
                }
            }
            return null;
        }
        catch (SocketException)
        {
            return null; // Refused on the way out, which is what leak protection does.
        }
    }

    /// <summary>This PC's own ways to a network. The tunnel's adapter has no gateway, and neither have the ones programs make.</summary>
    private static IEnumerable<(int Index, IPAddress Address)> Adapters()
    {
        foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (adapter.OperationalStatus != OperationalStatus.Up || adapter.Name == "Relay" ||
                adapter.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
            var ip = adapter.GetIPProperties();
            if (!ip.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork)) continue;
            var address = ip.UnicastAddresses.FirstOrDefault(a => a.Address.AddressFamily == AddressFamily.InterNetwork)?.Address;
            if (address is null) continue;
            yield return (ip.GetIPv4Properties().Index, address);
        }
    }
}
