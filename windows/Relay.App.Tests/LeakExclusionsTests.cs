using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

public class LeakExclusionsTests
{
    [Fact]
    public void TheDefaultsLeaveTheLocalNetworkOpenAndNothingElse()
    {
        var d = LeakExclusions.Default;
        // The owner's decision: printers, shares and RDP work as they did in 2.12.
        Assert.False(d.BlockLan);
        // Open on purpose, to one program and one port: pairing-beacon.md says a
        // client MUST keep listening while the tunnel is up, or a phone whose
        // address changes ends the session.
        Assert.True(d.AllowDiscovery);
        Assert.True(d.StrictLeakBlock);
        Assert.False(d.PersistKillSwitch);
        Assert.Empty(d.ExcludeCidrs);
    }

    [Fact]
    public void AMissingFileIsTheDefaultsAndAnUnreadableOneBlocksTheLan()
    {
        var temp = Path.Combine(Path.GetTempPath(), $"relay-excl-{Guid.NewGuid():N}.json");
        try
        {
            Assert.Equal(LeakExclusions.Default, LeakExclusions.LoadOrDefault(temp));

            File.WriteAllText(temp, "{ not valid json");
            var warnings = new List<string>();
            var loaded = LeakExclusions.LoadOrDefault(temp, warnings.Add);

            Assert.True(loaded.StrictLeakBlock);
            Assert.True(loaded.BlockLan);
            Assert.NotEmpty(warnings);
        }
        finally
        {
            try { File.Delete(temp); } catch { }
        }
    }

    [Fact]
    public void OmittingStrictLeakBlockInJsonStillKeepsStrictTrue()
    {
        var temp = Path.Combine(Path.GetTempPath(), $"relay-excl-{Guid.NewGuid():N}.json");
        try
        {
            File.WriteAllText(temp, """{ "blockLan": true }""");
            var loaded = LeakExclusions.LoadOrDefault(temp);

            Assert.True(loaded.BlockLan);
            Assert.True(loaded.StrictLeakBlock);
        }
        finally
        {
            try { File.Delete(temp); } catch { }
        }
    }

    [Fact]
    public void SettingsSavedWithTheRemovedOptionsStillLoad()
    {
        var temp = Path.Combine(Path.GetTempPath(), $"relay-excl-{Guid.NewGuid():N}.json");
        try
        {
            File.WriteAllText(temp, """
                { "allowLan": false, "persistKillSwitch": true,
                  "excludeApps": ["C:\\Tools\\helper.exe"], "excludeCidrs": ["203.0.113.0/24"] }
                """);
            var complaints = new List<string>();
            var loaded = LeakExclusions.LoadOrDefault(temp, complaints.Add);

            Assert.Empty(complaints);
            Assert.True(loaded.PersistKillSwitch);
            Assert.Equal(new[] { "203.0.113.0/24" }, loaded.ExcludeCidrs);
            // "allowLan": false was only ever the default, so it is not a wish to block.
            Assert.False(loaded.BlockLan);
            Assert.DoesNotContain("excludeApps", loaded.ToJson());
        }
        finally
        {
            try { File.Delete(temp); } catch { }
        }
    }

    [Fact]
    public void SanitizeDropsUnsafeAndMalformedEntriesAndNormalizesCidrs()
    {
        var dirty = new LeakExclusions
        {
            AllowDiscovery = true,
            PersistKillSwitch = true,
            ExcludeCidrs =
            [
                "192.168.10.42/24",                          // masked to network
                "0.0.0.0/0",                                 // default route rejected
                "::/0",                                      // default route rejected
                "192.168.1.1",                               // missing prefix
                "not-an-ip/24",                              // invalid ip
                "fd00::5/64",                                // masked to network
            ],
        };

        var warnings = new List<string>();
        var clean = dirty.Sanitize(warnings.Add);

        Assert.Equal(new[] { "192.168.10.0/24", "fd00::/64" }, clean.ExcludeCidrs);
        Assert.True(warnings.Count >= 4);
    }

    [Fact]
    public void SaveRoundTripsSanitizedExclusionsAndReportsWarnings()
    {
        var temp = Path.Combine(Path.GetTempPath(), $"relay-excl-save-{Guid.NewGuid():N}.json");
        try
        {
            var input = new LeakExclusions
            {
                BlockLan = true,
                AllowDiscovery = true,
                PersistKillSwitch = true,
                ExcludeCidrs = ["192.168.1.44/24", "0.0.0.0/0"],
            };

            var (ok, saved, warnings) = LeakExclusions.Save(input, temp);

            Assert.True(ok);
            Assert.Single(warnings);
            Assert.Single(saved.ExcludeCidrs);

            var reloaded = LeakExclusions.LoadOrDefault(temp);
            Assert.True(reloaded.BlockLan);
            Assert.True(reloaded.AllowDiscovery);
            Assert.True(reloaded.PersistKillSwitch);
            Assert.Equal(new[] { "192.168.1.0/24" }, reloaded.ExcludeCidrs);
        }
        finally
        {
            try { File.Delete(temp); } catch { }
            try { File.Delete(temp + ".tmp"); } catch { }
        }
    }

    [Theory]
    [InlineData("10/8")]          // .NET reads 0.0.0.10
    [InlineData("192.168/16")]    // 192.0.0.168
    [InlineData("010.0.0.0/8")]   // octal: 8.0.0.0
    [InlineData("0.0.0.0/1")]     // with 128.0.0.0/1, every address there is
    [InlineData("128.0.0.0/1")]
    [InlineData("8000::/1")]
    [InlineData("fe80::1%5/64")]
    public void ACidrThatWouldOpenSomethingElseIsRefused(string cidr) =>
        Assert.False(LeakExclusions.TryValidateCidr(cidr, out var normalized, out _), $"accepted as {normalized}");

    [Fact]
    public void SplitEntriesHandlesNewlinesCommasAndQuotes()
    {
        var split = LeakExclusions.SplitEntries("\"203.0.113.0/24\",\n  \"fd00::/64\"; 192.168.1.0/24\r\n");
        Assert.Equal(new[] { "203.0.113.0/24", "fd00::/64", "192.168.1.0/24" }, split);
    }
}
