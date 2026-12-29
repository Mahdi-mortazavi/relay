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
