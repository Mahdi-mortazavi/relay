using Relay.Core;
using Xunit;
using static Relay.Core.ConnectionCheck;

namespace Relay.App.Tests;

public class ConnectionCheckTests
{
    private static readonly Readings Fine = new()
    {
        Connected = true, PhoneAnswers = true, Internet = true, Exit = new("203.0.113.7", "DE"), Names = true, Leaks = false,
    };

    [Fact]
    public void EverythingThatWorksIsSaidToWork()
    {
        var result = Judge(Fine);
        Assert.All(result.Steps, s => Assert.Equal(Verdict.Good, s.Verdict));
        Assert.Equal(("CheckFoundNothing", Fix.None), (result.Finding, result.Fix));
    }

    public static TheoryData<Readings, string, Fix> Troubles() => new()
    {
        { Fine with { PhoneAnswers = false, Internet = false, Exit = null, Names = null }, "CheckFoundSilent", Fix.Reconnect },
        { Fine with { PhoneAnswers = null, Internet = false, Exit = null, Names = null }, "CheckFoundSilent", Fix.Reconnect },
        { Fine with { Internet = false, Exit = null, Names = null }, "CheckFoundNoInternet", Fix.None },
        // Names fail too when nothing works, and are not what is wrong then.
        { Fine with { Internet = false, Exit = null, Names = false }, "CheckFoundNoInternet", Fix.None },
        { Fine with { Names = false }, "CheckFoundNoNames", Fix.Reconnect },
        { Fine with { Names = false, OwnNameServer = true }, "CheckFoundOwnNameServer", Fix.NameServer },
        { Fine with { Leaks = true, LeakProtection = false }, "CheckFoundLeak", Fix.LeakProtection },
        { Fine with { Leaks = true }, "CheckFoundLeakAnyway", Fix.Reconnect },
        { Fine with { UdpExit = "198.51.100.9" }, "CheckFoundUdp", Fix.BlockUdp },
        { Fine with { UdpExit = "198.51.100.9", LeakProtection = false }, "CheckFoundUdp", Fix.LeakProtection },
        { new() { Network = false }, "CheckFoundNoNetwork", Fix.None },
        { new() { Network = true }, "CheckFoundNoPhone", Fix.None },
        { new() { Network = true, PhoneSeen = true, PhoneBlocked = true }, "CheckFoundBlocked", Fix.VpnHelp },
        { new() { Network = true, PhoneSeen = true }, "CheckFoundReady", Fix.None },
    };

    [Theory]
    [MemberData(nameof(Troubles))]
    public void EachTroubleHasItsOwnAnswer(Readings readings, string finding, Fix fix)
    {
        var result = Judge(readings);
        Assert.Equal((finding, fix), (result.Finding, result.Fix));
    }

    [Fact]
    public void APhoneThatDoesNotAnswerAPingButCarriesTrafficIsNotCalledSilent()
    {
        Assert.Equal("CheckFoundNothing", Judge(Fine with { PhoneAnswers = false }).Finding);
        // And one server that is blocked is not "no internet".
        Assert.Equal("CheckFoundNothing", Judge(Fine with { Exit = null }).Finding);
    }

    /// <summary>"Could not be asked" must never be shown as an answer.</summary>
    [Fact]
    public void WhatWasNotAskedIsNotSaidToBeGood()
    {
        var result = Judge(Fine with { Names = null, Leaks = null });
        Assert.Equal([Verdict.Good, Verdict.Good, Verdict.NotAsked, Verdict.NotAsked], result.Steps.Select(s => s.Verdict));
        Assert.Contains(Judge(new() { Network = false }).Steps, s => s.Verdict == Verdict.NotAsked);
    }

    [Fact]
    public void TheAddressAndTheCountryAreRead()
    {
        Assert.Equal(new Exit("203.0.113.7", "DE"), ParseTrace("fl=1\nh=1.1.1.1\nip=203.0.113.7\nts=1\nloc=DE\nwarp=off\n"));
        Assert.Equal(new Exit("2001:db8::7", null), ParseTrace("ip=2001:db8::7\r\nloc=XX\r\n"));
        Assert.Equal(new Exit("203.0.113.7", null), ParseTrace("ip=203.0.113.7\nloc=T1\n"));
        foreach (var other in new[] { "", "<html>ip=1.2.3.4</html>", "ip=<script>", "loc=DE" }) Assert.Null(ParseTrace(other));
    }

    [Fact]
    public void ANeighbouringAddressIsTheSameVpn()
    {
        Assert.Equal("CheckFoundNothing", Judge(Fine with { UdpExit = "203.0.113.7" }).Finding);
        Assert.Equal("CheckFoundNothing", Judge(Fine with { UdpExit = "203.0.113.200" }).Finding);
        // What cannot be compared is not held against anybody.
        foreach (var other in new[] { null, "", "2001:db8::1" }) Assert.Equal("CheckFoundNothing", Judge(Fine with { UdpExit = other }).Finding);
        Assert.Equal("CheckFoundNothing", Judge(Fine with { Exit = new("2001:db8::7", "DE"), UdpExit = "198.51.100.9" }).Finding);
        Assert.Equal(Verdict.Warn, Judge(Fine with { UdpExit = "198.51.100.9" }).Steps[^1].Verdict);
    }

    [Fact]
    public void TheAddressInAStunAnswerIsRead()
    {
        // RFC 5769, 2.2: the answer a server gives to 192.0.2.1:32853.
        var answer = Convert.FromHexString(
            "0101003c2112a442b7e7a701bc34d686fa87dfae8022000b7465737420766563746f7220" +
            "002000080001a147e112a643000800142b91f599fd9e90c38c7489f92af9ba53f06be7d780280004c07d4c96");
        Assert.Equal("192.0.2.1", StunAddress(answer));
        for (var size = 0; size < 48; size++) Assert.Null(StunAddress(answer.AsSpan(0, size)));
        var endless = answer.ToArray();
        endless[22] = 0xff; // An attribute longer than the message.
        Assert.Null(StunAddress(endless));
    }

    [Fact]
    public void OnlyAnAnswerToOurOwnQuestionCounts()
    {
        var id = Enumerable.Range(1, 12).Select(i => (byte)i).ToArray();
        var request = StunRequest(id);
        Assert.Equal("000100002112a4420102030405060708090a0b0c", Convert.ToHexString(request).ToLowerInvariant());
        Assert.False(IsStunAnswer(request, id));
        var answer = request.ToArray();
        answer[0] = 1;
        answer[1] = 1;
        Assert.True(IsStunAnswer(answer, id));
        Assert.False(IsStunAnswer(answer, new byte[12]));
        Assert.False(IsStunAnswer(answer.AsSpan(0, 19), id));
    }
}
