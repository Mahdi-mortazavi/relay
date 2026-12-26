using System.Globalization;
using System.Net;
using System.Text.RegularExpressions;

namespace Relay.Core;

/// <summary>
/// Addresses written in full, and nothing else.
///
/// <see cref="IPAddress.TryParse(string, out IPAddress)"/> also takes the
/// legacy inet_aton forms: "192.168" is 192.0.0.168 and "010.0.0.0" is 8.0.0.0.
/// An exclusion or a resolver typed that way would silently become somebody
/// else's public address.
/// </summary>
public static partial class StrictIp
{
    [GeneratedRegex(@"\A((25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\.){3}(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\z")]
    private static partial Regex V4();

    // Also keeps out zones, brackets and anything that means something on a command line.
    [GeneratedRegex(@"\A[0-9A-Fa-f:.]+\z")]
    private static partial Regex V6Characters();

    public static bool IsV4(string? text) => text is not null && V4().IsMatch(text);

    public static bool IsV6(string? text) =>
        text is not null && text.Contains(':') && V6Characters().IsMatch(text) && IPAddress.TryParse(text, out _);

    /// <summary>An <c>address/length</c> pair with both halves written in full.</summary>
    public static bool TryPrefix(string? text, out bool isV6)
    {
        isV6 = false;
        var parts = (text ?? "").Split('/');
        if (parts.Length != 2) return false;
        isV6 = IsV6(parts[0]);
        return (isV6 || IsV4(parts[0]))
            && int.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out var length)
            && length <= (isV6 ? 128 : 32);
    }
}
