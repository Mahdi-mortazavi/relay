using Relay.Core;
using Xunit;
using Xunit.Abstractions;

namespace Relay.E2E.Tests;

/// <summary>
/// Starting Relay's own helper over the cable (ADR-0017) as the Windows app does it,
/// against the real adb server and a phone that is sharing inside a VPN.
/// `.github/scripts/own-helper-e2e.sh` runs these and then goes in over the network.
///
///   RELAY_CABLE_CERT  the certificate this build of Relay is signed with
/// </summary>
[Trait("Category", "Helper")]
[TestCaseOrderer("Relay.E2E.Tests.ByName", "Relay.E2E.Tests")]
public sealed class HelperTests(ITestOutputHelper output)
{
    [Fact]
    public void APhoneWhoseRelayIsNotAReleaseIsNotAsked()
    {
        // A real APK that is called io.relay.app and is not signed by Relay's key.
        Assert.Equal("no", Start(new AdbCable()).Answer);
    }

    [Fact]
    public void ThePhoneStartsRelaysHelperOnceThePersonAllowsIt()
    {
        var cable = new AdbCable(certificate: Environment.GetEnvironmentVariable("RELAY_CABLE_CERT")!);
        Assert.Equal("no", Start(cable, "192.168.200.200").Answer); // the PC looks for another phone

        var started = Start(cable, "10.0.2.15");
        Assert.Equal(new AdbCable.HelperAnswer("running", "10.0.2.15", 51822), started);
        Assert.Equal(started, Start(cable)); // asked again, it is there
    }

    private AdbCable.HelperAnswer Start(AdbCable cable, string? host = null)
    {
        var watch = System.Diagnostics.Stopwatch.StartNew();
        var answer = cable.StartHelper("emulator-5554", "CABLE-LAB", host);
        output.WriteLine($"{answer} after {watch.Elapsed.TotalSeconds:F1} s");
        return answer;
    }
}

/// <summary>
/// "Keep the helper" is on, and the phone has restarted since, so nothing listens there any
/// more. `.github/scripts/phone-start-e2e.sh` runs this, and then takes the cable away.
/// </summary>
[Trait("Category", "Kept")]
public sealed class KeptHelperTests(ITestOutputHelper output)
{
    [Fact]
    public void ThePhoneIsToldToListenBeforeItsHelperIsStarted()
    {
        var watch = System.Diagnostics.Stopwatch.StartNew();
        var answer = new AdbCable(certificate: Environment.GetEnvironmentVariable("RELAY_CABLE_CERT")!)
            .StartHelper("emulator-5554", "CABLE-LAB");
        output.WriteLine($"{answer} after {watch.Elapsed.TotalSeconds:F1} s");
        Assert.Equal("running", answer.Answer);
        Assert.True(answer.Keep);
    }
}

/// <summary>The refusal first, while there is still nothing running.</summary>
public sealed class ByName : Xunit.Sdk.ITestCaseOrderer
{
    public IEnumerable<T> OrderTestCases<T>(IEnumerable<T> cases) where T : Xunit.Abstractions.ITestCase =>
        cases.OrderBy(c => c.TestMethod.Method.Name, StringComparer.Ordinal);
}
