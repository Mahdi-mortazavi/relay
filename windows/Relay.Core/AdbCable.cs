using System.Diagnostics;
using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Relay.Core;

/// <summary>
/// Reaches a phone over a USB cable with <c>adb forward</c>, for when a VPN on
/// the phone stops this PC on the network. Contract: /shared/pairing-beacon.md →
/// "Over a USB cable"; ADR-0014.
///
/// Speaks to the adb server itself instead of running adb.exe for each step: an
/// adb.exe of another version kills the server that is already running, and with
/// it whatever Android Studio or scrcpy was doing. adb.exe is run only to start a
/// server when there is none. Relay never downloads it.
/// </summary>
/// <param name="serverPort">Where the adb server listens.</param>
/// <param name="startServer">Starts one: false when it would not start, null when there is no adb.</param>
/// <param name="look">How long to wait between looks for a phone that is still appearing.</param>
/// <param name="certificate">SHA-256 of the certificate the phone's Relay must be signed with; the release's.</param>
public sealed partial class AdbCable(
    int serverPort = 5037, Func<bool?>? startServer = null, TimeSpan? look = null, string certificate = ApkCertificate.Relay)
{
    /// <summary>The phone's loopback ports.</summary>
    public const int PhonePairingPort = 47655;
    public const int PhoneTunnelPort = 51821;

    /// <summary>One phone as adb lists it. <paramref name="Model"/> has '_' for whatever is not a letter or digit.</summary>
    public sealed record Phone(string Serial, string State, string? Model);

    /// <summary>An open cable: this PC's ends of the two forwards.</summary>
    public sealed record Link(string Serial, string? Model, int PairingPort, int TunnelPort)
    {
        public string TunnelEndpoint => $"127.0.0.1:{TunnelPort}";
    }

    /// <summary>A link, or a code from docs/errors.md.</summary>
    public sealed record Result(Link? Link, string? ErrorCode);

    private const int Looks = 5;
    private static readonly TimeSpan Patience = TimeSpan.FromSeconds(5);

    private readonly Func<bool?> _startServer = startServer ?? StartServer;
    private readonly TimeSpan _look = look ?? TimeSpan.FromMilliseconds(700);

    /// <summary>
    /// Finds the phone and opens both forwards. With <paramref name="model"/>, only
    /// a phone of that name will do.
    /// </summary>
    public Result Open(string? model = null)
    {
        Phone? phone = null;
        int? pairing = null;
        try
        {
            (phone, var error) = Choose(Phones(), model);
            if (phone is null) return new(null, error);
            pairing = Forward(phone.Serial, 0, PhonePairingPort);
            return new(new Link(phone.Serial, phone.Model, pairing.Value, Forward(phone.Serial, 0, PhoneTunnelPort)), null);
        }
        catch (Exception e) when (IsAdbFault(e))
        {
            if (pairing is { } port) Remove(phone!.Serial, port);
            return new(null, "ERR_USB_FORWARD_FAILED");
        }
        catch (NoAdb)
        {
            return new(null, "ERR_USB_NO_ADB");
        }
    }

    /// <summary>Removes the two forwards, and nothing else. They are already gone if the cable is.</summary>
    public void Close(Link link)
    {
        Remove(link.Serial, link.PairingPort);
        Remove(link.Serial, link.TunnelPort);
    }

    /// <summary>
    /// Makes the tunnel's forward again, on the same port, if pulling the cable
    /// removed it. The tunnel process redials that port by itself.
    /// </summary>
    /// <returns>True when it had gone and is back.</returns>
    public bool Restore(Link link)
    {
        try
        {
            // "serial local remote", a line each.
            var forwards = Ask("host:list-forward", ReadBlock, start: false);
            if (forwards.Split('\n').Any(f => f.StartsWith($"{link.Serial} tcp:{link.TunnelPort} ", StringComparison.Ordinal)))
                return false;
            Forward(link.Serial, link.TunnelPort, PhoneTunnelPort, start: false);
            return true;
        }
        catch (Exception e) when (IsAdbFault(e))
        {
            return false; // still unplugged, or someone stopped adb
        }
    }

    /// <summary>
    /// The one phone to use, or why there is none. Phones adb reaches over the
    /// network are not on a cable, and an emulator only counts without a real phone.
    /// </summary>
    public static (Phone? Phone, string? ErrorCode) Choose(IReadOnlyList<Phone> all, string? model = null)
    {
        var onCable = all.Where(p => !p.Serial.Contains(':') && !p.Serial.Contains("._tcp")).ToList();
        var real = onCable.Where(p => !p.Serial.StartsWith("emulator-", StringComparison.Ordinal)).ToList();
        if (real.Count > 0) onCable = real;

        var ready = onCable.Where(p => p.State == "device").ToList();
        if (ready.Count == 0)
        {
            return (null, onCable.Any(p => p.State is "unauthorized" or "authorizing")
                ? "ERR_USB_UNAUTHORIZED"
                : "ERR_USB_NO_PHONE");
        }
        if (model is not null)
        {
            ready = ready.Where(p => SameModel(model, p.Model)).ToList();
            if (ready.Count == 0) return (null, "ERR_USB_OTHER_PHONE");
        }
        return ready.Count == 1 ? (ready[0], null) : (null, "ERR_USB_MANY_PHONES");
    }

    /// <summary>
    /// Whether a phone's own name and adb's model are the same. The beacon cuts the
    /// name at 32 characters.
    /// </summary>
    public static bool SameModel(string name, string? adbModel)
    {
        if (adbModel is null) return false;
        static string Plain(string s) =>
            new(s.Take(32).Select(c => char.IsAsciiLetterOrDigit(c) ? c : '_').ToArray());
        return Plain(name) == Plain(adbModel);
    }

    /// <summary>Reads the server's <c>devices-l</c> answer.</summary>
    public static IReadOnlyList<Phone> ParsePhones(string answer) => answer
        .Split('\n', StringSplitOptions.RemoveEmptyEntries)
        .Select(line => line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries))
        .Where(words => words.Length >= 2)
        .Select(words => new Phone(words[0], words[1],
            words.FirstOrDefault(w => w.StartsWith("model:", StringComparison.Ordinal))?["model:".Length..]))
        .ToList();

    private IReadOnlyList<Phone> Phones()
    {
        // A server that has just started, or a phone just plugged in, takes a moment.
        for (var i = 1; ; i++)
        {
            var phones = ParsePhones(Ask("host:devices-l", ReadBlock));
            if (i == Looks || phones.Any(p => p.State == "device")) return phones;
            Thread.Sleep(_look);
        }
    }

    /// <summary>Returns the local port, which adb picks when <paramref name="local"/> is 0.</summary>
    private int Forward(string serial, int local, int phone, bool start = true) =>
        Ask($"host-serial:{serial}:forward:tcp:{local};tcp:{phone}", stream =>
        {
            ReadStatus(stream); // the first said the request was understood, this one that it worked
            return local != 0 ? local : int.Parse(ReadBlock(stream), CultureInfo.InvariantCulture);
        }, start);

    private void Remove(string serial, int local)
    {
        try
        {
            Ask($"host-serial:{serial}:killforward:tcp:{local}", stream => { ReadStatus(stream); return 0; }, start: false);
        }
        catch (Exception e) when (IsAdbFault(e))
        {
            // Gone with the cable or with the server.
        }
    }

    // --- the adb server's protocol: four hex digits of length, then the text --------

    /// <summary>Thrown when no server runs and there is no adb to start one.</summary>
    private sealed class NoAdb : Exception;

    private static bool IsAdbFault(Exception e) =>
        e is IOException or SocketException or FormatException or InvalidOperationException;

    private T Ask<T>(string request, Func<Stream, T> read, bool start = true)
    {
        using var client = Dial(start);
        var stream = client.GetStream();
        stream.ReadTimeout = stream.WriteTimeout = (int)Patience.TotalMilliseconds;
        Send(stream, request);
        return read(stream);
    }

    private static void Send(Stream stream, string request)
    {
        stream.Write(Encoding.UTF8.GetBytes($"{Encoding.UTF8.GetByteCount(request):x4}{request}"));
        ReadStatus(stream);
    }

    private TcpClient Dial(bool start)
    {
        try
        {
            return Connect();
        }
        catch (SocketException) when (start)
        {
            if (_startServer() is not { } started) throw new NoAdb();
            if (!started) throw new InvalidOperationException("the adb server did not start");
            return Connect();
        }

        TcpClient Connect()
        {
            var client = new TcpClient(AddressFamily.InterNetwork);
            try
            {
                client.Connect(IPAddress.Loopback, serverPort);
                return client;
            }
            catch
            {
                client.Dispose();
                throw;
            }
        }
    }

    private static void ReadStatus(Stream stream)
    {
        var status = ReadText(stream, 4);
        if (status != "OKAY") throw new InvalidOperationException($"adb said {status} {ReadBlock(stream)}");
    }

    private static string ReadBlock(Stream stream) =>
        ReadText(stream, int.Parse(ReadText(stream, 4), NumberStyles.HexNumber, CultureInfo.InvariantCulture));

    private static string ReadText(Stream stream, int length)
    {
        var buffer = new byte[length];
        stream.ReadExactly(buffer);
        return Encoding.UTF8.GetString(buffer);
    }

    // --- adb.exe -------------------------------------------------------------------

    private static bool? StartServer()
    {
        if (FindAdb() is not { } adb) return null;
        try
        {
            // Nothing is redirected: the server it leaves behind would hold the pipe open.
            using var process = Process.Start(new ProcessStartInfo(adb, "start-server")
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                WorkingDirectory = Path.GetDirectoryName(adb)!,
            });
            return process is not null && process.WaitForExit(15_000) && process.ExitCode == 0;
        }
        catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            return false;
        }
    }

    /// <summary>
    /// adb where people have it: on the path, or in the Android SDK. The path is read
    /// from the registry too, so one installed while Relay runs is found.
    /// </summary>
    private static string? FindAdb()
    {
        static string? Env(string name) => Environment.GetEnvironmentVariable(name);
        var name = OperatingSystem.IsWindows() ? "adb.exe" : "adb";
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var folders = new[]
            {
                Env("PATH"),
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.User),
                Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.Machine),
            }
            .SelectMany(path => (path ?? "").Split(Path.PathSeparator))
            .Append(Path.Combine(local, "Microsoft", "WinGet", "Links"))
            .Concat(new[] { Env("ANDROID_HOME"), Env("ANDROID_SDK_ROOT"), Path.Combine(local, "Android", "Sdk") }
                .Where(sdk => !string.IsNullOrWhiteSpace(sdk))
                .Select(sdk => Path.Combine(sdk!, "platform-tools")));
        return folders
            .Select(folder => Environment.ExpandEnvironmentVariables(folder.Trim().Trim('"')))
            .Where(Path.IsPathFullyQualified) // never whatever folder Relay happens to run in
            .Select(folder => Path.Combine(folder, name))
            .FirstOrDefault(File.Exists);
    }
}
