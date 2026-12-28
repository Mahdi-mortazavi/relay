using System.Reflection;
using Relay.Core;
using Xunit;
using Xunit.Abstractions;

namespace Relay.E2E.Tests;

/// <summary>
/// The published Windows app's own controller, starting the published tunnel client
/// on a real machine. The app was only ever launched, and the client only ever driven
/// by Go tests, so 2.13.0 shipped an app that could not start a single tunnel.
///
/// Run by the installer job in e2e.yml, elevated, so that the elevation prompt is
/// answered by Windows itself:
///   RELAY_PUBLISHED_APP  the folder with Relay.App.dll, relaywg-client.exe and wintun.dll
/// </summary>
[Trait("Category", "WindowsApp")]
public sealed class WindowsAppTests(ITestOutputHelper output)
{
    [Fact]
    public async Task TheAppStartsItsTunnelClientAndHearsBackFromIt()
    {
        var folder = Environment.GetEnvironmentVariable("RELAY_PUBLISHED_APP")
            ?? throw new InvalidOperationException("RELAY_PUBLISHED_APP is not set");
        // Where the app looks for them: beside the running program, which is this test.
        foreach (var file in new[] { "relaywg-client.exe", "wintun.dll" })
        {
            File.Copy(Path.Combine(folder, file), Path.Combine(AppContext.BaseDirectory, file), overwrite: true);
        }

        var app = Assembly.LoadFrom(Path.Combine(folder, "Relay.App.dll"));
        // The filters would cut the runner off from GitHub while nobody answers.
        app.GetType("Relay.App.Services.LeakProtection", true)!
            .GetMethod("Set")!.Invoke(null, [false]);
        var type = app.GetType("Relay.App.Services.AppController", true)!;
        var controller = type.GetProperty("Instance")!.GetValue(null)!;
        string? Read(string name) => (string?)type.GetProperty(name)!.GetValue(controller);

        await (Task)type.GetMethod("ConnectAsync")!.Invoke(controller, [new QrPayload
        {
            V = 1,
            Mode = QrPayload.ModeWireguard,
            Host = "192.0.2.1", // answers nobody; 127.0.0.1 would mean the USB cable
            Port = 9,
            Transport = QrPayload.TransportLan,
            Wg = new WgParams
            {
                ServerPublicKey = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=",
                ClientPrivateKey = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
                AllowedIps = "10.13.37.0/24", // the runner keeps its own way out
                EndpointPort = 9,
                Dns = "10.13.37.1",
            },
        }])!;

        foreach (var entry in (System.Collections.IEnumerable)app.GetType("Relay.App.Services.LocalLog", true)!
            .GetMethod("Snapshot")!.Invoke(null, null)!)
        {
            output.WriteLine(entry.ToString());
        }
        // Nobody is there to answer. That this is what the app says takes everything
        // else: the client was found and started, it read its configuration from the
        // app's pipe, brought up a real adapter, and answered on the same pipe.
        Assert.Equal("ERR_WG_NO_HANDSHAKE", Read("ErrorCode"));
        Assert.Empty(System.Diagnostics.Process.GetProcessesByName("relaywg-client"));
        // It looked for a phone on a cable too, and the adb server that started keeps this
        // program's output open, which the workflow step waits for.
        foreach (var adb in System.Diagnostics.Process.GetProcessesByName("adb")) adb.Kill();
    }
}
