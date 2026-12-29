using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

public sealed class ServiceTunnelTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"relay-service-{Guid.NewGuid():N}");

    public void Dispose() => Directory.Delete(_folder, true);

    public ServiceTunnelTests() => Directory.CreateDirectory(_folder);

    /// <summary>The client makes the same name: `printf %s SID | sha256sum`.</summary>
    [Fact]
    public void TheNameIsTheOneTheClientGivesIt() =>
        Assert.Equal("RelayTunnel-c169ebe52e9c0ba4", ServiceTunnel.NameFor("S-1-5-21-1-2-3-1001"));

    [Fact]
    public void AnUpdatedTunnelProgramIsNotTheCopyAnyMore()
    {
        string Folder(string name, string client, string driver)
        {
            var folder = Path.Combine(_folder, name);
            Directory.CreateDirectory(folder);
            File.WriteAllText(Path.Combine(folder, "relaywg-client.exe"), client);
            File.WriteAllText(Path.Combine(folder, "wintun.dll"), driver);
            return folder;
        }
        var app = Folder("app", "client 1", "driver");
        Assert.True(ServiceTunnel.SameFiles(app, Folder("same", "client 1", "driver")));
        Assert.False(ServiceTunnel.SameFiles(app, Folder("old", "client 0", "driver")));
        Assert.False(ServiceTunnel.SameFiles(app, Folder("driver", "client 1", "drivel")));
        Assert.False(ServiceTunnel.SameFiles(app, Path.Combine(_folder, "missing")));
    }
}
