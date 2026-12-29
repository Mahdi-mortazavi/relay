using Microsoft.Win32;
using Relay.Core;

namespace Relay.App.Services;

/// <summary>
/// Whether Windows is asked for permission once rather than at every connection
/// (docs/adr/0022-permission-once.md). Off by default: with it on, a program of this person's
/// can start a Relay tunnel without anybody being asked.
///
/// Turning it on takes effect at the next connection, whose question then leaves the service
/// behind. Turning it off removes that, and stays on if the person refuses.
/// </summary>
public static class PermissionOnce
{
    private const string Key = @"Software\Relay";
    private const string ValueName = "PermissionOnce";

    public static bool IsEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(Key);
            return key?.GetValue(ValueName) is int value && value != 0;
        }
        catch (Exception)
        {
            return false;
        }
    }

    /// <summary>Returns whether what was asked is now so.</summary>
    public static bool Set(bool enabled)
    {
        try
        {
            if (!enabled && !RemoveService()) return false;
            using var key = Registry.CurrentUser.CreateSubKey(Key, writable: true);
            if (key is null) return false;
            key.SetValue(ValueName, enabled ? 1 : 0, RegistryValueKind.DWord);
            return IsEnabled() == enabled;
        }
        catch (Exception)
        {
            return false;
        }
    }

    /// <summary>True when there is no service, or none any more.</summary>
    public static bool RemoveService() =>
        ServiceTunnel.Me() is not { } me || ServiceTunnel.Remove(AppController.TunnelExecutablePath, me);
}
