using System.Buffers.Binary;
using System.Net;

namespace Relay.Core;

/// <summary>
/// "Check the connection": what was found out about each part of the way, and what is wrong with
/// it, in words (docs/adr/0023-check-the-connection.md).
///
/// The asking is the app's. This only judges, so that every answer a person can be given is
/// tested without a phone.
/// </summary>
public static class ConnectionCheck
{
    public enum Verdict { Good, Warn, Bad, NotAsked }

    /// <summary>What a button under the answer can do about it.</summary>
    public enum Fix { None, Reconnect, LeakProtection, NameServer, VpnHelp, BlockUdp }

    /// <param name="Name">What was looked at, as a key of Strings.</param>
    /// <param name="Says">What was found, as a key of Strings.</param>
    public sealed record Step(string Name, Verdict Verdict, string Says);

    /// <param name="Finding">The one thing to know, as a key of Strings.</param>
    public sealed record Result(IReadOnlyList<Step> Steps, string Finding, Fix Fix);

    /// <summary>Where this PC comes out into the internet.</summary>
    /// <param name="Country">Two letters, or null when it was not said.</param>
    public sealed record Exit(string Address, string? Country);

    /// <summary>Everything that was asked. Null is "could not be asked", and never "no".</summary>
    public sealed record Readings
    {
        public bool Connected { get; init; }

        // Without a connection.
        public bool Network { get; init; }
        public bool PhoneSeen { get; init; }
        /// <summary>Every phone that is seen says that its VPN keeps this PC out.</summary>
        public bool PhoneBlocked { get; init; }

        // With one.
        public bool? PhoneAnswers { get; init; }
        /// <summary>Whether some server answered by its number alone.</summary>
        public bool? Internet { get; init; }
        public Exit? Exit { get; init; }
        public bool? Names { get; init; }
        /// <summary>Whether a program could reach a server around the tunnel, as WebRTC in a browser would.</summary>
        public bool? Leaks { get; init; }
        /// <summary>The address a server sees when it is asked over UDP through the phone, as WebRTC asks. Null when none answered.</summary>
        public string? UdpExit { get; init; }
        public bool LeakProtection { get; init; } = true;
        public bool OwnNameServer { get; init; }
    }

    public static Result Judge(Readings r) => r.Connected ? Connected(r) : NotConnected(r);

    private static Result NotConnected(Readings r)
    {
        var network = new Step("CheckNetwork", r.Network ? Verdict.Good : Verdict.Bad, r.Network ? "CheckNetworkGood" : "CheckNetworkBad");
        var phone = !r.Network ? new Step("CheckPhone", Verdict.NotAsked, "CheckNotAsked")
            : !r.PhoneSeen ? new Step("CheckPhone", Verdict.Bad, "CheckPhoneNotSeen")
            : r.PhoneBlocked ? new Step("CheckPhone", Verdict.Warn, "CheckPhoneBlocked")
            : new Step("CheckPhone", Verdict.Good, "CheckPhoneSeen");
        return phone.Says switch
        {
            "CheckNotAsked" => new([network, phone], "CheckFoundNoNetwork", Fix.None),
            "CheckPhoneNotSeen" => new([network, phone], "CheckFoundNoPhone", Fix.None),
            "CheckPhoneBlocked" => new([network, phone], "CheckFoundBlocked", Fix.VpnHelp),
            _ => new([network, phone], "CheckFoundReady", Fix.None),
        };
    }

    private static Result Connected(Readings r)
    {
        // An answer from further on is one from the phone too: some phones do not answer a ping.
        var beyond = r.Exit is not null || r.Internet == true;
        var phone = beyond || r.PhoneAnswers == true;
        var steps = new List<Step>
        {
            phone ? new("CheckPhone", Verdict.Good, "CheckPhoneAnswers")
                : new("CheckPhone", Verdict.Bad, "CheckPhoneSilent"),
        };
        if (!phone)
        {
            steps.Add(new("CheckInternet", Verdict.NotAsked, "CheckNotAsked"));
            steps.Add(new("CheckNames", Verdict.NotAsked, "CheckNotAsked"));
            steps.Add(Leak(r));
            return new(steps, "CheckFoundSilent", Fix.Reconnect);
        }
        steps.Add(beyond ? new("CheckInternet", Verdict.Good, "CheckInternetGood") : new("CheckInternet", Verdict.Bad, "CheckInternetBad"));
        steps.Add(!beyond || r.Names is null ? new("CheckNames", Verdict.NotAsked, "CheckNotAsked")
            : r.Names == true ? new("CheckNames", Verdict.Good, "CheckNamesGood")
            : new("CheckNames", Verdict.Bad, "CheckNamesBad"));
        steps.Add(Leak(r));

        if (!beyond) return new(steps, "CheckFoundNoInternet", Fix.None);
        if (r.Names == false)
            return r.OwnNameServer ? new(steps, "CheckFoundOwnNameServer", Fix.NameServer) : new(steps, "CheckFoundNoNames", Fix.Reconnect);
        if (r.Leaks == true)
            return r.LeakProtection ? new(steps, "CheckFoundLeakAnyway", Fix.Reconnect) : new(steps, "CheckFoundLeak", Fix.LeakProtection);
        if (LeavesElsewhere(r)) return new(steps, "CheckFoundUdp", r.LeakProtection ? Fix.BlockUdp : Fix.LeakProtection);
        return new(steps, "CheckFoundNothing", Fix.None);
    }

    private static Step Leak(Readings r) => r.Leaks switch
    {
        null => new("CheckLeak", Verdict.NotAsked, "CheckNotAsked"),
        true => new("CheckLeak", Verdict.Bad, "CheckLeakBad"),
        false when LeavesElsewhere(r) => new("CheckLeak", Verdict.Warn, "CheckLeakUdp"),
        false => new("CheckLeak", Verdict.Good, "CheckLeakGood"),
    };

    /// <summary>
    /// Whether UDP comes out at another address than the web does. The VPN on the phone does not carry
    /// it then, or not by the same server. Neighbours count as one: a VPN can have several addresses.
    /// </summary>
    internal static bool LeavesElsewhere(Readings r)
    {
        if (r.UdpExit is null || r.Exit is null) return false;
        if (!IPAddress.TryParse(r.UdpExit, out var udp) || !IPAddress.TryParse(r.Exit.Address, out var web)) return false;
        var (a, b) = (udp.GetAddressBytes(), web.GetAddressBytes());
        return a.Length == 4 && b.Length == 4 && !a.AsSpan(0, 3).SequenceEqual(b.AsSpan(0, 3));
    }

    // --- what the servers say -------------------------------------------------------

    /// <summary>Reads <c>/cdn-cgi/trace</c>: a line for each fact, <c>name=value</c>. Null when it is not that.</summary>
    public static Exit? ParseTrace(string text)
    {
        string? Value(string name) => text.Split('\n').Select(line => line.Trim())
            .FirstOrDefault(line => line.StartsWith(name + "=", StringComparison.Ordinal))?[(name.Length + 1)..];
        if (Value("ip") is not { } said || !IPAddress.TryParse(said, out var address)) return null;
        // XX is "unknown" and T1 is Tor, neither of which is a country.
        var country = Value("loc") is { Length: 2 } loc && loc.All(char.IsAsciiLetterUpper) && loc != "XX" ? loc : null;
        return new(address.ToString(), country);
    }

    private const uint Cookie = 0x2112A442;

    /// <summary>What a browser asks a STUN server: "where do you see me?" (RFC 8489).</summary>
    public static byte[] StunRequest(ReadOnlySpan<byte> transaction)
    {
        var request = new byte[20];
        BinaryPrimitives.WriteUInt16BigEndian(request, 0x0001);
        BinaryPrimitives.WriteUInt32BigEndian(request.AsSpan(4), Cookie);
        transaction[..12].CopyTo(request.AsSpan(8));
        return request;
    }

    /// <summary>Whether <paramref name="answer"/> is a STUN server's answer to that request, and not noise.</summary>
    public static bool IsStunAnswer(ReadOnlySpan<byte> answer, ReadOnlySpan<byte> transaction) =>
        answer.Length >= 20 &&
        BinaryPrimitives.ReadUInt16BigEndian(answer) == 0x0101 &&
        BinaryPrimitives.ReadUInt32BigEndian(answer[4..]) == Cookie &&
        answer.Slice(8, 12).SequenceEqual(transaction[..12]);

    /// <summary>The IPv4 address a STUN server says it was asked from (XOR-MAPPED-ADDRESS), or null.</summary>
    public static string? StunAddress(ReadOnlySpan<byte> answer)
    {
        if (answer.Length < 20) return null;
        var end = Math.Min(answer.Length, 20 + BinaryPrimitives.ReadUInt16BigEndian(answer[2..]));
        for (var at = 20; at + 4 <= end;)
        {
            var (kind, size) = (BinaryPrimitives.ReadUInt16BigEndian(answer[at..]), (int)BinaryPrimitives.ReadUInt16BigEndian(answer[(at + 2)..]));
            at += 4;
            if (at + size > end) return null;
            if (kind == 0x0020 && size == 8 && answer[at + 1] == 1)
            {
                var address = new byte[4];
                BinaryPrimitives.WriteUInt32BigEndian(address, BinaryPrimitives.ReadUInt32BigEndian(answer[(at + 4)..]) ^ Cookie);
                return new IPAddress(address).ToString();
            }
            at += (size + 3) & ~3;
        }
        return null;
    }
}
