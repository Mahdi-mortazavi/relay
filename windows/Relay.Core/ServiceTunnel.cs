using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;

namespace Relay.Core;

/// <summary>
/// The tunnel service that a person who asked for "permission only once" has
/// (docs/adr/0022-permission-once.md). It runs a copy of the tunnel program that only an
/// administrator can change, and only this account may start it.
///
/// Its other half is <c>wg/cmd/relaywg-client/service_windows.go</c>.
/// </summary>
public static class ServiceTunnel
{
    /// <summary>First on the pipe: what would otherwise stand on the command line.</summary>
    public const string ArgumentsPrefix = "ARGUMENTS ";

    /// <summary>Leaves the service behind, for the account that follows.</summary>
    public const string KeepPermissionArgument = "-keep-permission";

    private const string RemoveArgument = "-remove-service";
    private static readonly string[] Files = ["relaywg-client.exe", "wintun.dll"];

    /// <summary>Must match serviceName in the client.</summary>
    public static string NameFor(string sid) =>
        "RelayTunnel-" + Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(sid))[..8]).ToLowerInvariant();

    /// <summary>The account this app runs as, or null when Windows does not say.</summary>
    public static string? Me()
    {
        if (!OperatingSystem.IsWindows()) return null;
        using var me = WindowsIdentity.GetCurrent();
        return me.User?.Value;
    }

    public static string DirectoryFor(string sid) => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Relay Tunnel", NameFor(sid));

    public static bool Exists(string sid)
    {
        using var service = Open(sid, QueryStatus);
        return !service.IsInvalid;
    }

    /// <summary>
    /// Whether it would run what this app would. An update that brought another tunnel
    /// program has to ask once more, because only an administrator can replace the copy.
    /// </summary>
    public static bool IsReady(string executablePath, string sid) =>
        Exists(sid) && SameFiles(Path.GetDirectoryName(executablePath)!, DirectoryFor(sid));

    public static bool SameFiles(string app, string copy)
    {
        try
        {
            return Files.All(file =>
            {
                using var mine = File.OpenRead(Path.Combine(app, file));
                using var its = File.OpenRead(Path.Combine(copy, file));
                return mine.Length == its.Length && SHA256.HashData(mine).AsSpan().SequenceEqual(SHA256.HashData(its));
            });
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    /// <summary>Starts it, with the name of the pipe it is to come to.</summary>
    internal static ElevatedTunnelHost.IChild Start(string sid, string pipe)
    {
        var service = Open(sid, StartRight | StopRight | QueryStatus);
        try
        {
            if (service.IsInvalid) throw new Win32Exception();
            // The one before may be on its last steps.
            for (var until = DateTimeOffset.UtcNow + TimeSpan.FromSeconds(5); ; Thread.Sleep(100))
            {
                if (StartServiceW(service, 1, [pipe])) return new Child(service);
                var error = Marshal.GetLastPInvokeError();
                if (error != AlreadyRunning || DateTimeOffset.UtcNow > until) throw new Win32Exception(error);
            }
        }
        catch
        {
            service.Dispose();
            throw;
        }
    }

    /// <summary>Takes the service and its copy away, which needs permission a last time. True when it is gone.</summary>
    public static bool Remove(string executablePath, string sid)
    {
        if (!Exists(sid)) return true;
        try
        {
            using var process = Process.Start(new ProcessStartInfo(executablePath, $"{RemoveArgument} {sid}")
            {
                UseShellExecute = true,
                Verb = "runas",
                CreateNoWindow = true,
                WindowStyle = ProcessWindowStyle.Hidden,
            });
            process?.WaitForExit((int)TimeSpan.FromSeconds(40).TotalMilliseconds);
        }
        catch (Win32Exception)
        {
            // Refused, most likely.
        }
        return !Exists(sid);
    }

    // --- the service, as a process that can be waited for ---------------------------

    private sealed class Child(ServiceHandle service) : ElevatedTunnelHost.IChild
    {
        public bool HasExited => Status().State == Stopped;

        public int ExitCode
        {
            get
            {
                var status = Status();
                return (int)(status.Win32ExitCode == SpecificError ? status.ServiceSpecificExitCode : status.Win32ExitCode);
            }
        }

        public bool WaitForExit(TimeSpan timeout)
        {
            for (var until = DateTimeOffset.UtcNow + timeout; !HasExited; Thread.Sleep(50))
            {
                if (DateTimeOffset.UtcNow > until) return false;
            }
            return true;
        }

        /// <summary>Asks Windows to stop it. A process of its own could be ended; this one is not ours to end.</summary>
        public void Kill() => ControlService(service, StopControl, out _);

        public void Dispose() => service.Dispose();

        private StatusProcess Status()
        {
            if (!QueryServiceStatusEx(service, 0, out var status, Marshal.SizeOf<StatusProcess>(), out _)) throw new Win32Exception();
            return status;
        }
    }

    private const uint QueryStatus = 0x0004, StartRight = 0x0010, StopRight = 0x0020, Connect = 0x0001;
    private const uint Stopped = 1, StopControl = 1, SpecificError = 1066;
    private const int AlreadyRunning = 1056;

    private static ServiceHandle Open(string sid, uint access)
    {
        using var manager = OpenSCManagerW(null, null, Connect);
        return manager.IsInvalid ? manager : OpenServiceW(manager, NameFor(sid), access);
    }

    internal sealed class ServiceHandle() : SafeHandle(IntPtr.Zero, ownsHandle: true)
    {
        public override bool IsInvalid => handle == IntPtr.Zero;
        protected override bool ReleaseHandle() => CloseServiceHandle(handle);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct StatusProcess
    {
        public uint ServiceType, State, ControlsAccepted, Win32ExitCode, ServiceSpecificExitCode, CheckPoint, WaitHint, ProcessId, Flags;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PlainStatus
    {
        public uint ServiceType, State, ControlsAccepted, Win32ExitCode, ServiceSpecificExitCode, CheckPoint, WaitHint;
    }

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern ServiceHandle OpenSCManagerW(string? machine, string? database, uint access);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern ServiceHandle OpenServiceW(ServiceHandle manager, string name, uint access);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool StartServiceW(ServiceHandle service, int count, [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] args);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool QueryServiceStatusEx(ServiceHandle service, int level, out StatusProcess status, int size, out int needed);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ControlService(ServiceHandle service, uint control, out PlainStatus status);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseServiceHandle(IntPtr handle);
}

/// <summary>
/// Starts the tunnel through the service when the person asked to be asked only once and it is
/// there, and through the elevation prompt otherwise. That prompt then leaves the service behind.
/// </summary>
public sealed class TunnelHost(string executablePath, Func<bool> onlyOnce, Action<string> log) : WgTunnelSession.IProcessHost
{
    private readonly ElevatedTunnelHost _asking = new(executablePath);

    public WgTunnelSession.IProcessHandle Start(string arguments)
    {
        if (!onlyOnce() || ServiceTunnel.Me() is not { } me) return _asking.Start(arguments);
        if (ServiceTunnel.IsReady(executablePath, me))
        {
            try
            {
                return StartService(me, arguments);
            }
            catch (Exception e) when (e is Win32Exception or IOException or InvalidOperationException or TimeoutException)
            {
                log($"The tunnel service did not start, so Windows asks for permission: {e.Message}");
            }
        }
        return _asking.Start($"{arguments} {ServiceTunnel.KeepPermissionArgument} {me}");
    }

    /// <summary>Removes a kill switch that a crash left, without a question when the service is there.</summary>
    public bool ClearPersistentKillSwitch()
    {
        if (onlyOnce() && ServiceTunnel.Me() is { } me && ServiceTunnel.IsReady(executablePath, me))
        {
            try
            {
                using var service = StartService(me, WgTunnelSession.ClearKillSwitchArgument);
                if (service.WaitForExit(TimeSpan.FromSeconds(15)) && service.ExitCode == 0) return true;
            }
            catch (Exception e) when (e is Win32Exception or IOException or InvalidOperationException or TimeoutException)
            {
                log($"The tunnel service did not start, so Windows asks for permission: {e.Message}");
            }
        }
        return ElevatedTunnelHost.ClearPersistentKillSwitch(executablePath);
    }

    private static WgTunnelSession.IProcessHandle StartService(string me, string arguments)
    {
        var name = ElevatedTunnelHost.NewPipeName();
        var pipe = ElevatedTunnelHost.CreatePipe(name);
        ElevatedTunnelHost.IChild service;
        try
        {
            service = ServiceTunnel.Start(me, name);
        }
        catch
        {
            pipe.Dispose();
            throw;
        }
        var tunnel = ElevatedTunnelHost.Talk(service, pipe, TimeSpan.FromSeconds(15));
        tunnel.WriteLine(ServiceTunnel.ArgumentsPrefix + arguments);
        return tunnel;
    }
}
