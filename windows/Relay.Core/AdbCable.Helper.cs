using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;

namespace Relay.Core;

/// <summary>
/// Has the phone start Relay's own helper, which a VPN on the phone does not
/// capture, so that the network works and the cable can come out. Contract:
/// /shared/pairing-beacon.md → "Relay's own helper, started over the cable"; ADR-0017.
/// </summary>
public sealed partial class AdbCable
{
    /// <summary>What the phone said: <c>running</c>, <c>denied</c> or <c>no</c>, and where it runs.</summary>
    /// <param name="Host">The phone's address on the network, only with <c>running</c>.</param>
    public sealed record HelperAnswer(string Answer, string? Host = null, int Port = 0);

    private const string Provider = "content call --uri content://io.relay.app.helper --method ";

    /// <summary>The signing block and the zip's directory are the last 20 KB of a release.</summary>
    private const int TailBytes = 1 << 20;

    /// <summary>Past the minute the person has on the phone.</summary>
    private static readonly TimeSpan PersonPatience = TimeSpan.FromSeconds(75);

    /// <summary>
    /// The phone of this name on the cable, or null. Starts no adb server and does not
    /// wait, so it can be asked whenever a phone says that its VPN blocks it.
    /// </summary>
    public Phone? FindReady(string model)
    {
        try
        {
            return Choose(ParsePhones(Ask("host:devices-l", ReadBlock, start: false)), model).Phone;
        }
        catch (Exception e) when (IsAdbFault(e))
        {
            return null;
        }
    }

    /// <summary>Asks, and starts the helper if the person allows it. Blocks while the phone asks them.</summary>
    /// <param name="host">The address the phone announced, or null when this PC does not know it.</param>
    public HelperAnswer StartHelper(string serial, string pcName, string? host = null)
    {
        try
        {
            var path = ParseApkPath(Shell(serial, "pm path io.relay.app"));
            if (path is null || !ApkCertificate.IsOnly(ReadAll(serial, $"tail -c {TailBytes} {path}", Patience), certificate))
                return new("no");
            if (!ProviderIsRelays(Shell(serial, "dumpsys package io.relay.app"))) return new("no");

            var asked = ParseAnswer(Shell(serial, AskCommand(pcName, host), PersonPatience));
            if (asked.Answer != "start") return asked;
            Shell(serial, StartCommand(path), PersonPatience);
            var started = ParseAnswer(Shell(serial, Provider + "await", PersonPatience));
            return started.Answer == "running" ? started : new("no");
        }
        catch (Exception e) when (IsAdbFault(e))
        {
            return new("no");
        }
    }

    /// <summary>The name goes through the phone's shell, so only what cannot mean anything there is left in it.</summary>
    public static string AskCommand(string pcName, string? host)
    {
        var name = new string(pcName.Where(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_').Take(32).ToArray());
        var command = $"{Provider}ask --arg {(name.Trim('-') is { Length: > 0 } usable ? usable : "PC")}";
        return StrictIp.IsV4(host) ? $"{command} --extra host:s:{host}" : command;
    }

    public static string StartCommand(string apk) =>
        $"CLASSPATH={apk} app_process /system/bin io.relay.app.net.lan.HelperMain start";

    /// <summary>The one APK, or null for none, several, or a path the shell could read as something else.</summary>
    public static string? ParseApkPath(string said)
    {
        var lines = said.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        return lines.Length == 1 && ApkPath().Match(lines[0]) is { Success: true } match ? match.Groups[1].Value : null;
    }

    /// <summary>
    /// An older Relay has no such provider, and then another app can take its name and
    /// send this PC to an address of its own choosing.
    /// </summary>
    public static bool ProviderIsRelays(string dump) => Provides().IsMatch(dump);

    public static HelperAnswer ParseAnswer(string said)
    {
        var match = Answer().Match(said);
        if (!match.Success) return new("no");
        var word = match.Groups[1].Value;
        if (word != "running") return new(word);
        var host = match.Groups[2].Value;
        return StrictIp.IsV4(host) && IsPrivate(IPAddress.Parse(host)) && int.TryParse(match.Groups[3].Value, out var port) && port is > 0 and < 65536
            ? new(word, host, port)
            : new("no");
    }

    private static bool IsPrivate(IPAddress address) =>
        address.GetAddressBytes() is [10, ..] or [172, >= 16 and <= 31, ..] or [192, 168, ..];

    [GeneratedRegex(@"^package:(/[A-Za-z0-9_~=/.+-]+/base\.apk)$")]
    private static partial Regex ApkPath();

    [GeneratedRegex(@"^\s*\[io\.relay\.app\.helper\]:\s+Provider\{[0-9a-f]+ io\.relay\.app/", RegexOptions.Multiline)]
    private static partial Regex Provides();

    [GeneratedRegex(@"\banswer=(start|denied|no|running)(?: ([0-9.]+) ([0-9]{1,5}))?[},]")]
    private static partial Regex Answer();

    private string Shell(string serial, string command, TimeSpan? patience = null) =>
        Encoding.UTF8.GetString(ReadAll(serial, command, patience ?? Patience));

    /// <summary>Runs one command on the phone and returns everything it said. Raw: no terminal changes the bytes.</summary>
    private byte[] ReadAll(string serial, string command, TimeSpan patience)
    {
        using var client = Dial(start: false);
        var stream = client.GetStream();
        stream.ReadTimeout = stream.WriteTimeout = (int)patience.TotalMilliseconds;
        Send(stream, $"host:transport:{serial}");
        Send(stream, $"exec:{command}");
        using var said = new MemoryStream();
        var buffer = new byte[65_536];
        for (int n; (n = stream.Read(buffer)) > 0;)
        {
            said.Write(buffer, 0, n);
            if (said.Length > 2 * TailBytes) throw new InvalidOperationException("the phone said too much");
        }
        return said.ToArray();
    }
}
