namespace Relay.Core;

/// <summary>
/// Persian digits for what is read, Latin ones for what is stored or compared. A Persian keyboard
/// types ۴۲, and a phone's code, an address and a port are Latin everywhere.
/// </summary>
public static class Digits
{
    public static string Persian(string text) =>
        string.Concat(text.Select(c => c is >= '0' and <= '9' ? (char)(c - '0' + '۰') : c == '.' ? '٫' : c));

    public static string Latin(string? text) =>
        string.Concat((text ?? string.Empty).Select(c => c switch
        {
            >= '۰' and <= '۹' => (char)(c - '۰' + '0'),
            >= '٠' and <= '٩' => (char)(c - '٠' + '0'),
            '٫' => '.',
            _ => c,
        }));
}
