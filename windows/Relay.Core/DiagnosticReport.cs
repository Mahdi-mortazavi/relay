using System.Text;

namespace Relay.Core;

/// <summary>
/// Turns "it doesn't work" into something a developer can act on.
///
/// Built as text the person can read before they send it. Nothing is uploaded
/// from here and no service token is embedded: a token shipped inside an app is
/// a token anyone can extract, and a silent upload would break the promise the
/// log has always made — that it stays on this machine unless its owner decides
/// otherwise. Where it goes is the person's choice: the clipboard, or a GitHub
/// issue with the body already filled in.
///
/// Lives in Core rather than beside the log it formats, because it is string
/// building with no UI in it, and the tests run against Core alone. Taking the
/// log as (seconds, message) pairs keeps it from depending on the app project
/// for a type it only reads two fields from.
/// </summary>
public static class DiagnosticReport
{
    private const int BodyLimit = 6000;
    private const string LogRule = "----------------------------------------------------";
    private const string IssuesUrl = "https://github.com/Mahdi-mortazavi/relay/issues";

    /// <summary>Assembles the report from what this machine knows.</summary>
    public static string Build(
        string stateSummary,
        IReadOnlyList<(double Seconds, string Message)> entries,
        // Passed in rather than read from the executing assembly, which after
        // this class moved into Core would report Core's version instead of the
        // app's -- a wrong number in a bug report is worse than none.
        string appVersion = "unknown",
        IReadOnlyList<(string Name, string Value)>? facts = null)
    {
        var report = new StringBuilder();
        report.AppendLine("Relay diagnostic report");
        report.AppendLine("=======================");
        report.AppendLine();
        report.AppendLine($"App:      {appVersion}");
        report.AppendLine($"Windows:  {Environment.OSVersion.VersionString}");
        report.AppendLine($"Arch:     {System.Runtime.InteropServices.RuntimeInformation.ProcessArchitecture}");
        report.AppendLine($"64-bit:   {Environment.Is64BitOperatingSystem}");
        report.AppendLine($"State:    {stateSummary}");
        foreach (var (name, value) in facts ?? [])
        {
            report.AppendLine($"{name + ":",-9} {value}");
        }
        report.AppendLine();
        report.AppendLine("Log (most recent last, times in seconds since launch)");
        report.AppendLine(LogRule);
        if (entries.Count == 0)
        {
            report.AppendLine("(empty)");
        }
        else
        {
            foreach (var entry in entries)
            {
                report.AppendLine($"{entry.Seconds,8:F2}  {entry.Message}");
            }
        }
        report.AppendLine();
        report.AppendLine("This report was assembled on this machine and shared by hand.");
        report.AppendLine("It contains no account data and nothing was uploaded automatically.");
        return report.ToString();
    }

    /// <summary>
    /// A GitHub issue with the report in the body. Truncated to fit a URL —
    /// browsers and servers both give up somewhere past 8k, and a link that
    /// silently fails to open is worse than a report missing its oldest lines.
    /// The newest lines explain the failure, so the front of the log is what goes.
    /// What stands above the log is the state of both ends, and stays.
    /// </summary>
    public static string IssueUrl(string report)
    {
        var body = report;
        if (report.Length > BodyLimit)
        {
            var log = report.IndexOf(LogRule, StringComparison.Ordinal) + LogRule.Length;
            var head = log < BodyLimit / 2 ? report[..log] + "\n" : "";
            body = head + "(earlier lines trimmed to fit)\n" + report[^(BodyLimit - head.Length)..];
        }
        return $"{IssuesUrl}/new?title={Encode("Connection problem")}&body={Encode(body)}";
    }

    private static string Encode(string text) => Uri.EscapeDataString(text);
}
