using System.Globalization;
using Microsoft.Win32;

namespace Relay.App.Services;

/// <summary>The language chosen in Settings: "en", "fa", or null for the same as Windows.</summary>
public static class LanguageChoice
{
    private const string Key = @"Software\Relay";
    private const string ValueName = "Language";

    public static string? Get()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(Key);
            return key?.GetValue(ValueName) is string value and ("en" or "fa") ? value : null;
        }
        catch (Exception)
        {
            return null;
        }
    }

    /// <summary>Returns whether the registry now says what was asked.</summary>
    public static bool Set(string? language)
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(Key, writable: true);
            if (key is null) return false;
            if (language is null) key.DeleteValue(ValueName, throwOnMissingValue: false);
            else key.SetValue(ValueName, language, RegistryValueKind.String);
            return Get() == language;
        }
        catch (Exception)
        {
            return false;
        }
    }

    public static bool IsPersian() =>
        (Get() ?? CultureInfo.CurrentUICulture.TwoLetterISOLanguageName).Equals("fa", StringComparison.OrdinalIgnoreCase);
}
