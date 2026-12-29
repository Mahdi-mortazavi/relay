using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Relay.App.Services;
using Relay.Core;
using static Relay.Core.ConnectionCheck;

namespace Relay.App;

/// <summary>
/// "Check the connection" (docs/adr/0023-check-the-connection.md). Nobody is asked anything
/// before the button is pressed, and what is found stays on this page.
/// </summary>
public sealed partial class MainWindow
{
    private StackPanel? _checkFound;
    private Button? _checkButton;

    /// <summary>Counts the checks, so that a late answer is not shown on a page that was left.</summary>
    private int _checks;

    private void OnCheckClick(object sender, RoutedEventArgs e) => OpenPage(Page.Check);

    private void BuildCheck()
    {
        _checks++;
        PageHost.Children.Add(Below(Text("BodyText", Strings.Get("CheckIntro")), 0, 8));
        PageHost.Children.Add(Below(Text("HintText", Strings.Get("CheckAsks")), 0, 16));
        _checkButton = Wide("FilledButton", Strings.Get("CheckStart"), Check);
        PageHost.Children.Add(_checkButton);
        _checkFound = new StackPanel { Margin = new Thickness(0, 16, 0, 0) };
        AutomationProperties.SetLiveSetting(_checkFound, AutomationLiveSetting.Polite);
        PageHost.Children.Add(_checkFound);
    }

    private async void Check()
    {
        var turn = ++_checks;
        _checkButton!.IsEnabled = false;
        _checkButton.Content = Strings.Get("CheckRunning");
        _checkFound!.Children.Clear();
        Readings? readings = null;
        try
        {
            readings = _controller.StateName == "Connected"
                ? await ConnectionProbe.ThroughTheTunnel()
                : await ConnectionProbe.WithoutAConnection(_discovery.Devices);
        }
        catch (Exception ex)
        {
            LocalLog.Add($"The check could not be made: {ex.GetBaseException().Message}");
        }
        if (turn != _checks || _page != Page.Check) return;
        if (readings is not null)
        {
            ShowCheck(Judge(readings), readings.Exit, readings.UdpExit);
        }
        else
        {
            var failed = Text("NameText", Strings.Get("CheckFailed"));
            _checkFound.Children.Add(failed);
            Typeset(_checkFound);
            Announce(failed);
        }
        _checkButton.IsEnabled = true;
        _checkButton.Content = Strings.Get("CheckAgain");
    }

    private void ShowCheck(Result result, Exit? exit, string? udpExit = null)
    {
        // Which part failed, and never the address: a report is posted where everybody reads it.
        LocalLog.Add($"Connection check: {result.Finding["Check".Length..]} " +
            $"({string.Join(", ", result.Steps.Select(s => $"{s.Name["Check".Length..]} {s.Verdict}"))})");

        var found = _checkFound!.Children;
        found.Clear();
        var finding = Text("NameText", Strings.Get(result.Finding));
        found.Add(Below(finding, 0, 12));
        if (result.Fix != Fix.None)
        {
            static (string Label, Action Act) To(string label, Action act) => (label, act);
            var (label, act) = result.Fix switch
            {
                Fix.VpnHelp => To("ErrVpnHelpKnown", () => OpenPage(Page.Vpn)),
                Fix.LeakProtection => To("CheckFixLeak", () => Repair(() => LeakProtection.Set(true))),
                Fix.BlockUdp => To("CheckFixUdp", () => Repair(() => SaveExclusions(now => now with { BlockUdp = true }))),
                Fix.NameServer => To("CheckFixNames", () => Repair(() => SavePreferences(now => now with { CustomDnsOverride = null }))),
                _ => To("CheckFixReconnect", () => Repair(() => true)),
            };
            // Without an attempt to repeat there is nothing that "Reconnect" could do.
            if (result.Fix == Fix.VpnHelp || _lastAttempt is not null) found.Add(Below(Wide("OutlinedButton", Strings.Get(label), act), 0, 16));
            if (result.Fix != Fix.VpnHelp && _lastAttempt is not null && KillSwitch.IsEnabled())
            {
                found.Add(Below(Text("HintText", Strings.Get("CheckFixOpens")), 0, 16));
            }
        }
        foreach (var step in result.Steps)
        {
            found.Add(new Border { Style = (Style)Application.Current.Resources["Rule"] });
            found.Add(StepRow(step));
        }
        if (exit is not null)
        {
            found.Add(new Border { Style = (Style)Application.Current.Resources["Rule"] });
            found.Add(FactLine("CheckAddress", exit.Address, technical: true));
            if (result.Finding == "CheckFoundUdp")
            {
                found.Add(new Border { Style = (Style)Application.Current.Resources["Rule"] });
                found.Add(FactLine("CheckUdpAddress", udpExit!, technical: true));
            }
            if (exit.Country is { } code)
            {
                found.Add(new Border { Style = (Style)Application.Current.Resources["Rule"] });
                found.Add(FactLine("CheckCountry", CountryName(code), technical: false));
            }
            found.Add(Text("HintText", Strings.Get("CheckSeen")));
        }
        Typeset(_checkFound);
        Announce(finding);
        LayOut();
    }

    private Grid StepRow(Step step)
    {
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        words.Children.Add(Text("NameText", Strings.Get(step.Name)));
        words.Children.Add(Text("HintText", Strings.Get(step.Says)));
        var (glyph, brush) = step.Verdict switch
        {
            Verdict.Good => ("\uE73E", "AccentBrush"),
            Verdict.Warn => ("\uE7BA", "WarnBrush"),
            Verdict.Bad => ("\uE711", "BadBrush"),
            _ => ("\uE738", "MutedBrush"),
        };
        // The line under the name says it in words. This is for the eye only.
        var row = Sides(words, Silent(new FontIcon { Glyph = glyph, FontSize = 16, Foreground = ThemeBrush(brush) }));
        row.Padding = new Thickness(0, 12, 0, 12);
        return row;
    }

    /// <summary>One under the other: an IPv6 address is wider than what is left beside its name.</summary>
    private static StackPanel FactLine(string name, string value, bool technical)
    {
        var said = Text("BodyText", value);
        said.IsTextSelectionEnabled = true;
        said.TextWrapping = TextWrapping.Wrap;
        if (technical)
        {
            said.FlowDirection = FlowDirection.LeftToRight;
            said.HorizontalAlignment = HorizontalAlignment.Left;
        }
        var row = new StackPanel { Padding = new Thickness(0, 12, 0, 12) };
        row.Children.Add(Text("NameText", Strings.Get(name)));
        row.Children.Add(said);
        return row;
    }

    [DllImport("icu.dll", CharSet = CharSet.Unicode, CallingConvention = CallingConvention.Cdecl)]
    private static extern int uloc_getDisplayCountry(
        [MarshalAs(UnmanagedType.LPStr)] string locale, [MarshalAs(UnmanagedType.LPStr)] string language,
        [Out] char[] name, int size, out int error);

    /// <summary>In the app's language, which need not be Windows' own. .NET only knows Windows' and the country's.</summary>
    private static string CountryName(string code)
    {
        try
        {
            var name = new char[128];
            var length = uloc_getDisplayCountry($"und_{code}", Strings.IsPersian ? "fa" : "en", name, name.Length, out var error);
            // Below zero are only remarks.
            if (error <= 0 && length > 0 && length < name.Length) return new string(name, 0, length);
        }
        catch (Exception ex) when (ex is DllNotFoundException or EntryPointNotFoundException)
        {
            // Windows before 1903.
        }
        return code;
    }

    /// <summary>Puts right what can be, and connects again, because all of it is read while connecting.</summary>
    private async void Repair(Func<bool> change)
    {
        if (_lastAttempt is not { } again) return;
        if (!change())
        {
            _checkFound!.Children.Insert(0, Below(Text("BodyText", Strings.Get("SettingNotSaved")), 0, 12));
            return;
        }
        LocalLog.Add("Connecting again from the check");
        ShowPage(null, back: true);
        await _controller.DisconnectAsync();
        // What did not come down is on the screen now, with what to do about it.
        if (MustUndoFirst || _controller.ErrorCode is "ERR_WG_STOP_FAILED" or "ERR_WG_LOCKDOWN_LEFT") return;
        _localError = null;
        _controller.DismissError();
        await again();
    }
}
