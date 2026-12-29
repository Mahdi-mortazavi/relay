using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Media;
using Relay.App.Services;
using Relay.Core;

namespace Relay.App;

/// <summary>
/// Settings: a list of groups, and a page for each (docs/design/2.14.md, "Settings"). A page is built
/// each time it opens, from what is stored, so it shows what is true and not what it was told once.
/// </summary>
public sealed partial class MainWindow
{
    private enum Page { Groups, Check, General, Connection, Vpn, Privacy, Expert, Help }

    /// <summary>The page on the screen, or null at home.</summary>
    private Page? _page;

    /// <summary>Opened from the main screen, past the list, so Back goes there.</summary>
    private bool _pageFromHome;

    private TextBlock? _pageTitle;
    private TextBlock? _logText;

    /// <summary>What each row does when another option, or the connection, changes.</summary>
    private readonly List<Action> _pageRows = [];

    // ===== Going there and back =====

    private void OnSettingsClick(object sender, RoutedEventArgs e) => OpenPage(Page.Groups);

    private void OnVpnHelpClick(object sender, RoutedEventArgs e) => OpenPage(Page.Vpn);

    private void OnBackClick(object sender, RoutedEventArgs e) => GoBack();

    private void OpenPage(Page page)
    {
        // The camera would go on filming behind the page.
        if (_mode == InputMode.Scanning) StopScanning();
        if (_page is null) _pageFromHome = true;
        else _pageFromHome = false;
        ShowPage(page, back: false);
        _pageTitle!.Focus(FocusState.Programmatic);
    }

    private void GoBack()
    {
        var from = _page;
        var home = from == Page.Groups || _pageFromHome;
        ShowPage(home ? null : Page.Groups, back: true);
        if (!home)
        {
            // Back at the row that opened it. From here on Back leaves Settings.
            PageHost.Children.OfType<Button>().FirstOrDefault(row => row.Tag is Page page && page == from)
                ?.Focus(FocusState.Programmatic);
        }
        else if (from == Page.Groups) SettingsButton.Focus(FocusState.Programmatic);
        else FocusPrimary();
    }

    private void ShowPage(Page? page, bool back)
    {
        _page = page;
        HomeHost.Visibility = Show(page is null);
        PageHost.Visibility = BackButton.Visibility = Show(page is not null);
        SettingsButton.Visibility = Show(page is null);
        RebuildPage(page);
        LayOut();
        Render();
        Scroller.ChangeView(null, 0, null, disableAnimation: true);
        Motion.EnterPage(page is null ? HomeHost : PageHost, back);
    }

    private void RebuildPage(Page? page)
    {
        PageHost.Children.Clear();
        _pageRows.Clear();
        _logText = null;
        _pageTitle = null;
        if (page is null) return;

        _pageTitle = Text("TitleText", Strings.Get(page switch
        {
            Page.Check => "CheckTitle",
            Page.General => "SettingsGeneral",
            Page.Connection => "SettingsConnection",
            Page.Vpn => "SettingsVpn",
            Page.Privacy => "SettingsPrivacy",
            Page.Expert => "SettingsExpert",
            Page.Help => "SettingsHelp",
            _ => "Settings",
        }));
        _pageTitle.Margin = new Thickness(0, 8, 0, 12);
        _pageTitle.IsTabStop = true;
        _pageTitle.UseSystemFocusVisuals = false;
        AutomationProperties.SetHeadingLevel(_pageTitle, AutomationHeadingLevel.Level1);
        PageHost.Children.Add(_pageTitle);
        switch (page)
        {
            case Page.Check: BuildCheck(); break;
            case Page.General: BuildGeneral(); break;
            case Page.Connection: BuildConnection(); break;
            case Page.Vpn: BuildVpnHelp(); break;
            case Page.Privacy: BuildPrivacy(); break;
            case Page.Expert: BuildExpert(); break;
            case Page.Help: BuildHelp(); break;
            default: BuildGroups(); break;
        }
        Typeset(PageHost);
        RefreshPage();
    }

    private void RefreshPage()
    {
        foreach (var refresh in _pageRows) refresh();
    }

    // ===== The pages =====

    private void BuildGroups()
    {
        void Group(Page page, string name, string hint, string glyph)
        {
            var row = Row(Strings.Get(name), Strings.Get(hint), () => OpenPage(page), glyph);
            row.Tag = page;
            PageHost.Children.Add(row);
        }
        Group(Page.Check, "CheckTitle", "CheckHint", "\uE9D9");
        AddRule();
        Group(Page.General, "SettingsGeneral", "SettingsGeneralHint", "\uE713");
        AddRule();
        Group(Page.Connection, "SettingsConnection", "SettingsConnectionHint", "\uE839");
        AddRule();
        Group(Page.Vpn, "SettingsVpn", "SettingsVpnHint", "\uE705");
        AddRule();
        Group(Page.Privacy, "SettingsPrivacy", "SettingsPrivacyHint", "\uE72E");
        PageHost.Children.Add(new Border { Height = 32 });
        Group(Page.Expert, "SettingsExpert", "SettingsExpertHint", "\uE90F");
        AddRule();
        Group(Page.Help, "SettingsHelp", "SettingsHelpHint", "\uE897");
    }

    private void BuildGeneral()
    {
        string?[] languages = [null, "en", "fa"];
        var choice = new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch, MinHeight = 44 };
        foreach (var name in new[] { "LanguageSystem", "LanguageEnglish", "LanguagePersian" })
        {
            choice.Items.Add(Strings.Get(name));
        }
        choice.SelectedIndex = Array.IndexOf(languages, LanguageChoice.Get());
        var option = AddOption("LanguageTitle", null, "LanguageHint", choice, beside: false);
        option.Default(() => Strings.Get("LanguageSystem"));
        option.OnReset = () => choice.SelectedIndex = 0;
        _pageRows.Add(() => option.ShowReset(LanguageChoice.Get() is not null));
        choice.SelectionChanged += (_, _) =>
        {
            var wanted = languages[choice.SelectedIndex];
            if (wanted == LanguageChoice.Get()) return;
            if (LanguageChoice.Set(wanted))
            {
                LocalLog.Add($"Language: {wanted ?? "same as Windows"}");
                option.Say("SettingSaved");
                Strings.Reload();
                return;
            }
            choice.SelectedIndex = Array.IndexOf(languages, LanguageChoice.Get());
            NotSaved(option);
        };

        AddRule();
        AddSwitch("AdvancedStartup", null, "AdvancedStartupHint",
            StartupRegistration.IsEnabled, StartupRegistration.Set, standard: null, reconnect: false);
        AddRule();
        AddSwitch("AdvancedAutoUpdate", null, "AdvancedAutoUpdateHint",
            AutoUpdate.IsEnabled, AutoUpdate.Set, standard: true, reconnect: false);
    }

    private void BuildConnection()
    {
        AddSwitch("AdvancedAllowDiscovery", "AdvancedAllowDiscoveryTerm", "AdvancedAllowDiscoveryHint",
            () => LeakExclusions.LoadOrDefault().AllowDiscovery,
            on => SaveExclusions(now => now with { AllowDiscovery = on }),
            standard: true, needs: NeedsLeakBlock);
        AddRule();
        // Off, it also has to be taken out of Windows, which the person can refuse.
        AddSwitch("AdvancedPermissionOnce", null, "AdvancedPermissionOnceHint",
            PermissionOnce.IsEnabled, PermissionOnce.Set, standard: false, needs: NeedsNoConnection, asksWindows: true);
        AddRule();
        var cable = Row(Strings.Get("ConnectAdb"), Strings.Get("ConnectAdbHint"), ConnectByCableFromPage);
        _pageRows.Add(() => cable.IsEnabled = CanConnect);
        PageHost.Children.Add(cable);
        AddResetPage(() => PermissionOnce.Set(false) & SaveExclusions(now => now with { AllowDiscovery = true }),
            () => !PermissionOnce.IsEnabled() || NeedsNoConnection() is null);
    }

    private void BuildVpnHelp()
    {
        PageHost.Children.Add(Text("BodyText", Strings.Get("VpnIntro")));

        var steps = new List<Expander>();
        void Step(string title, string body, Button? button = null)
        {
            var inside = Lines(Strings.Get(body));
            if (button is not null) inside.Children.Add(button);
            var step = new Expander
            {
                Header = Text("NameText", $"{Strings.Number($"{steps.Count + 1}")}. {Strings.Get(title)}"),
                Content = inside,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                IsExpanded = steps.Count == 0,
            };
            AutomationProperties.SetName(step, Strings.Get(title));
            step.Expanding += (_, _) =>
            {
                foreach (var other in steps.Where(other => other != step)) other.IsExpanded = false;
            };
            if (steps.Count > 0) AddRule();
            steps.Add(step);
            PageHost.Children.Add(step);
        }

        var cable = Wide("OutlinedButton", Strings.Get("ConnectAdb"), ConnectByCableFromPage);
        _pageRows.Add(() => cable.IsEnabled = CanConnect);
        PageHost.Children.Add(new Border { Height = 12 });
        Step("VpnStepLanTitle", "VpnStepLanBody");
        Step("VpnStepCableTitle", "VpnStepCableBody", cable);
        Step("VpnStepPhoneTitle", "VpnStepPhoneBody");

        // Repeats the attempt that failed, once something above has been done.
        var again = Wide("OutlinedButton", Strings.Get("TryAgain"), () =>
        {
            ShowPage(null, back: true);
            ActOnError("TryAgain");
        });
        again.Margin = new Thickness(0, 16, 0, 0);
        _pageRows.Add(() => again.Visibility = Show(_lastAttempt is not null && !MustUndoFirst && ReferenceEquals(_visiblePanel, ErrorPanel)));
        PageHost.Children.Add(again);
    }

    private void BuildPrivacy()
    {
        AddSwitch("AdvancedLeakBlock", "AdvancedLeakBlockTerm", "AdvancedLeakBlockHint",
            LeakProtection.IsEnabled, LeakProtection.Set, standard: true);
        AddRule();
        AddSwitch("AdvancedKillSwitch", "AdvancedKillSwitchTerm", "AdvancedKillSwitchHint",
            KillSwitch.IsEnabled, KillSwitch.Set, standard: false);
        AddRule();
        AddSwitch("AdvancedPersistKillSwitch", "AdvancedPersistKillSwitchTerm", "AdvancedPersistKillSwitchHint",
            () => LeakExclusions.LoadOrDefault().PersistKillSwitch,
            on => SaveExclusions(now => now with { PersistKillSwitch = on }),
            standard: false,
            needs: () => NeedsLeakBlock() ?? (KillSwitch.IsEnabled() ? null : "AdvancedNeedsKillSwitch"));
        AddRule();
        AddSwitch("AdvancedBlockLan", null, "AdvancedBlockLanHint",
            () => LeakExclusions.LoadOrDefault().BlockLan,
            on => SaveExclusions(now => now with { BlockLan = on }),
            standard: false, needs: NeedsLeakBlock);
        AddRule();
        AddSwitch("AdvancedBlockUdp", "AdvancedBlockUdpTerm", "AdvancedBlockUdpHint",
            () => LeakExclusions.LoadOrDefault().BlockUdp,
            on => SaveExclusions(now => now with { BlockUdp = on }),
            standard: false, needs: NeedsLeakBlock);
        AddResetPage(() =>
            LeakProtection.Set(true) & KillSwitch.Set(false) &
            SaveExclusions(now => now with { PersistKillSwitch = false, BlockLan = false, BlockUdp = false }));
    }

    private void BuildExpert()
    {
        AddField("AdvancedExcludeCidrs", "AdvancedExcludeCidrsTerm", "AdvancedExcludeCidrsHint", "SettingNone", lines: true,
            () => string.Join('\n', LeakExclusions.LoadOrDefault().ExcludeCidrs),
            typed =>
            {
                if (!CanRead(LeakExclusions.DefaultFilePath)) return (false, null);
                var (ok, _, warnings) = LeakExclusions.Save(
                    LeakExclusions.LoadOrDefault() with { ExcludeCidrs = LeakExclusions.SplitEntries(typed) }, log: LocalLog.Add);
                return (ok, !ok || warnings.Count == 0 ? null
                    : Strings.Format("AdvancedExclusionsWarnings", Strings.Number($"{warnings.Count}")));
            });
        AddRule();
        AddSwitch("AdvancedIpv6", null, "AdvancedIpv6Hint",
            () => ClientPreferences.LoadOrDefault().EnableIpv6Tunnel,
            on => SavePreferences(now => now with { EnableIpv6Tunnel = on }),
            standard: true);
        AddRule();
        AddField("AdvancedCustomDns", "AdvancedCustomDnsTerm", "AdvancedCustomDnsHint", "AdvancedCustomDnsDefault", lines: false,
            () => ClientPreferences.LoadOrDefault().CustomDnsOverride ?? string.Empty,
            typed => (SavePreferences(now => now with { CustomDnsOverride = typed.Length == 0 ? null : typed }), null),
            wrong: typed => typed.Length == 0 || StrictIp.IsV4(typed) ? null : "AdvancedPrefsDnsInvalid");
        AddResetPage(() =>
            SaveExclusions(now => now with { ExcludeCidrs = [] }) &
            ClientPreferences.Save(new ClientPreferences(), log: LocalLog.Add).Ok);
    }

    private void BuildHelp()
    {
        PageHost.Children.Add(Wide("OutlinedButton", Strings.Get("AdvancedLogsShare"), ShareLogs));
        PageHost.Children.Add(Below(Text("HintText", Strings.Get("AdvancedLogsShareHint")), 8, 16));
        AddRule();

        var clear = Quiet(Strings.Get("AdvancedLogsClear"), LocalLog.Clear);
        PageHost.Children.Add(Below(Sides(Text("NameText", Strings.Get("AdvancedLogs")), clear), 16, 4));
        PageHost.Children.Add(Text("HintText", Strings.Get("AdvancedLogsHint")));
        _logText = Text("CaptionText");
        _logText.FontFamily = (FontFamily)Application.Current.Resources["FontMono"];
        _logText.Foreground = ThemeBrush("Ink2Brush");
        _logText.IsTextSelectionEnabled = true;
        PageHost.Children.Add(Below(new Border
        {
            // English and Latin in both languages: whoever fixes the problem reads it.
            FlowDirection = FlowDirection.LeftToRight,
            Background = ThemeBrush("WellBrush"),
            BorderBrush = ThemeBrush("EdgeBrush"),
            BorderThickness = new Thickness(1),
            CornerRadius = (CornerRadius)Application.Current.Resources["ControlCorner"],
            Child = new ScrollViewer { MaxHeight = 200, Padding = new Thickness(12, 8, 12, 8), Content = _logText },
        }, 8, 16));
        RefreshLogs();

        void Fact(string name, Func<string?> value)
        {
            var text = Text("BodyText");
            text.Foreground = ThemeBrush("InkBrush");
            text.FlowDirection = FlowDirection.LeftToRight;
            text.IsTextSelectionEnabled = true;
            var row = new StackPanel();
            row.Children.Add(new Border { Style = (Style)Application.Current.Resources["Rule"] });
            row.Children.Add(Below(Sides(Text("BodyText", Strings.Get(name)), text), 8, 8));
            // A fact that is not known has no row.
            _pageRows.Add(() =>
            {
                text.Text = value() ?? string.Empty;
                row.Visibility = Show(text.Text.Length > 0);
            });
            PageHost.Children.Add(row);
        }
        Fact("AdvancedAddress", () => _controller.Payload is { } phone ? $"{phone.Host}:{phone.Port}" : null);
        Fact("AdvancedVersion", () => AppVersion.Current);
        AddRule();
        PageHost.Children.Add(Below(Text("NameText", Strings.Get("LicencesTitle")), 12, 0));
        PageHost.Children.Add(Text("HintText", Strings.Get("LicencesHint")));
    }

    // ===== An option =====

    /// <summary>
    /// One option, always in the same order: the plain name with its control, the technical name,
    /// what it is for, what it needs, the default with Reset, and what happened to the last change.
    /// </summary>
    private sealed class Option(TextBlock needs, TextBlock standard, Button reset, TextBlock said)
    {
        /// <summary>Set by whoever can be reset. It says whether that was saved.</summary>
        public Action? OnReset { get; set; }

        public Button ResetButton => reset;

        public void Default(Func<string> value)
        {
            standard.Text = Strings.Format("SettingDefault", value());
            standard.Visibility = Visibility.Visible;
        }

        public void ShowReset(bool differs) => reset.Visibility = Show(differs && OnReset is not null);

        /// <summary>The line under a switch that does nothing now, or null.</summary>
        public void Needs(string? key)
        {
            needs.Text = key is null ? string.Empty : Strings.Get(key);
            needs.Visibility = Show(key is not null);
        }

        public void Say(string? key, string? more = null, bool wrong = false)
        {
            said.Text = string.Join(" ", new[] { key is null ? null : Strings.Get(key), more }.Where(part => part is not null));
            said.Visibility = Show(said.Text.Length > 0);
            said.Foreground = (Brush)Application.Current.Resources[wrong ? "WarnBrush" : "InkBrush"];
            if (said.Text.Length > 0) Announce(said);
        }
    }

    private Option AddOption(string name, string? term, string hint, FrameworkElement control, bool beside)
    {
        var title = Strings.Get(name);
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        words.Children.Add(Silent(Text("NameText", title)));
        if (term is not null) words.Children.Add(Silent(Text("CaptionText", Strings.Get(term))));

        var option = new StackPanel { Spacing = 4, Padding = new Thickness(0, 12, 0, 12) };
        if (beside && !Crowded)
        {
            option.Children.Add(Sides(words, control));
        }
        else
        {
            option.Children.Add(words);
            if (beside) option.Children.Add(control);
        }
        option.Children.Add(Silent(Text("SmallText", Strings.Get(hint))));
        if (!beside) option.Children.Add(Below(control, 4, 4));

        var needs = Text("SmallText");
        needs.Foreground = ThemeBrush("InkBrush");
        needs.Visibility = Visibility.Collapsed;
        var standard = Text("CaptionText");
        standard.Visibility = Visibility.Collapsed;
        standard.VerticalAlignment = VerticalAlignment.Center;
        var reset = Quiet(Strings.Get("SettingReset"), () => { });
        reset.Visibility = Visibility.Collapsed;
        AutomationProperties.SetName(reset, Strings.Format("SettingResetNamed", title));
        var said = Text("SmallText");
        said.Visibility = Visibility.Collapsed;
        AutomationProperties.SetLiveSetting(said, AutomationLiveSetting.Polite);

        option.Children.Add(needs);
        option.Children.Add(Sides(standard, reset));
        option.Children.Add(said);
        PageHost.Children.Add(option);

        AutomationProperties.SetName(control, title);
        AutomationProperties.SetHelpText(control, string.Join(". ",
            new[] { term is null ? null : Strings.Get(term), Strings.Get(hint) }.Where(part => part is not null)));
        var row = new Option(needs, standard, reset, said);
        reset.Click += (_, _) =>
        {
            row.OnReset?.Invoke();
            // The button that was pressed is gone now.
            (control as Control)?.Focus(FocusState.Programmatic);
        };
        return row;
    }

    /// <param name="standard">Its default, or null where Relay has none to give back.</param>
    /// <param name="reconnect">A connection that is up goes on with the old value.</param>
    /// <param name="needs">The line that says what has to be on first, or null when it is.</param>
    /// <param name="asksWindows">Whether saving can wait for a person to answer Windows, which this window must not.</param>
    private void AddSwitch(string name, string? term, string hint, Func<bool> read, Func<bool, bool> save,
        bool? standard, bool reconnect = true, Func<string?>? needs = null, bool asksWindows = false)
    {
        // The words On and Off stand in the line of the default. The switch itself is told by its shape.
        var toggle = new ToggleSwitch
        {
            IsOn = read(), OnContent = string.Empty, OffContent = string.Empty,
            MinWidth = 0, MinHeight = 44,
            // Beside its name it is a target of 44 in a line of 24, and its track ends where the page does.
            Margin = Crowded ? default : new Thickness(0, -10, -12, -10),
        };
        var option = AddOption(name, term, hint, toggle, beside: true);
        option.Default(() => Strings.Get(standard is null ? "AdvancedStartupDefault" : standard.Value ? "SettingOn" : "SettingOff"));

        // The switch can also move because this moved it.
        var moving = false;
        void Move(bool on)
        {
            moving = true;
            toggle.IsOn = on;
            moving = false;
        }
        var saving = false;
        async void Save(bool on)
        {
            bool ok;
            if (asksWindows)
            {
                saving = true;
                RefreshPage();
                ok = await Task.Run(() => save(on));
                saving = false;
            }
            else ok = save(on);
            // Read, not remembered: a refused change puts the switch back to what is in force.
            Move(read());
            if (ok)
            {
                LocalLog.Add($"{name} {(on ? "on" : "off")}");
                Saved(option, reconnect);
            }
            else NotSaved(option);
            RefreshPage();
        }
        toggle.Toggled += (_, _) => { if (!moving) Save(toggle.IsOn); };
        if (standard is { } value) option.OnReset = () => Save(value);
        _pageRows.Add(() =>
        {
            var missing = needs?.Invoke();
            // Disabled, and its stored value kept: on its own it would silently do nothing.
            toggle.IsEnabled = missing is null && !saving;
            option.Needs(missing);
            option.ShowReset(standard is not null && toggle.IsOn != standard && missing is null && !saving);
        });
    }

    /// <param name="save">Whether it was saved, and what else to say about it.</param>
    /// <param name="wrong">What is wrong with what is typed so far, or null.</param>
    private void AddField(string name, string term, string hint, string standard, bool lines, Func<string> read,
        Func<string, (bool Ok, string? More)> save, Func<string, string?>? wrong = null)
    {
        var box = new TextBox
        {
            Text = read(),
            AcceptsReturn = lines,
            MinHeight = lines ? 72 : 44,
            MaxHeight = 160,
            VerticalContentAlignment = VerticalAlignment.Center,
            IsSpellCheckEnabled = false,
            // Addresses run left to right in both languages.
            FlowDirection = FlowDirection.LeftToRight,
            FontFamily = (FontFamily)Application.Current.Resources["FontMono"],
        };
        var option = AddOption(name, term, hint, box, beside: false);
        option.Default(() => Strings.Get(standard));
        Button button = null!; // Save, below, ends in Check, which needs it.
        button = Wide("OutlinedButton", Strings.Get("SettingSave"), () => Save(Typed()));
        AutomationProperties.SetName(button, $"{Strings.Get("SettingSave")}: {Strings.Get(name)}");
        PageHost.Children.Add(Below(button, 0, 12));

        // A TextBox gives its lines back with \r.
        string Typed() => Digits.Latin(box.Text).Replace("\r", "\n").Trim();
        void Check()
        {
            var problem = wrong?.Invoke(Typed());
            button.IsEnabled = problem is null && Typed() != read();
            option.ShowReset(read().Length > 0);
            if (problem is not null) option.Say(problem, wrong: true);
        }
        void Save(string typed)
        {
            var (ok, more) = save(typed);
            if (ok)
            {
                box.Text = read();
                LocalLog.Add($"{name} saved: {(read().Length == 0 ? "default" : read().Replace("\n", ", "))}");
                Saved(option, reconnect: true, more);
            }
            else NotSaved(option); // What was typed stays.
            Check();
        }
        option.OnReset = () => Save(string.Empty);
        box.TextChanging += (_, change) =>
        {
            if (!change.IsContentChanging) return;
            option.Say(null);
            Check();
        };
        _pageRows.Add(Check);
    }

    /// <param name="may">Whether it can be done now.</param>
    private void AddResetPage(Func<bool> reset, Func<bool>? may = null)
    {
        AddRule();
        var said = Text("SmallText");
        said.Foreground = ThemeBrush("InkBrush");
        said.Visibility = Visibility.Collapsed;
        AutomationProperties.SetLiveSetting(said, AutomationLiveSetting.Polite);

        var ask = new Flyout();
        var question = new StackPanel { Spacing = 12, MaxWidth = 260 };
        question.Children.Add(Text("BodyText", Strings.Get("SettingResetPageAsk")));
        question.Children.Add(Wide("OutlinedButton", Strings.Get("SettingReset"), async () =>
        {
            ask.Hide();
            var page = _page;
            // Not on this thread: one of the options may have Windows ask the person.
            PageHost.IsHitTestVisible = false;
            var ok = await Task.Run(reset);
            PageHost.IsHitTestVisible = true;
            LocalLog.Add(ok ? $"{page}: every option back to its default" : "Windows would not save that");
            if (_page != page) return;
            RebuildPage(page);
            if (PageHost.Children.LastOrDefault() is not TextBlock line) return;
            line.Text = Strings.Get(!ok ? "SettingNotSaved" : MayBeInUse ? "SettingSavedReconnect" : "SettingSaved");
            line.Visibility = Visibility.Visible;
            Announce(line);
            Scroller.UpdateLayout();
            // The button that was pressed is another one now.
            PageHost.Children.OfType<Button>().LastOrDefault()?.Focus(FocusState.Programmatic);
            Scroller.ChangeView(null, Scroller.ScrollableHeight, null);
        }));
        Typeset(question);
        ask.Content = question;

        var button = Wide("QuietButton", Strings.Get("SettingResetPage"), () => { });
        button.Margin = new Thickness(0, 8, 0, 0);
        button.Click += (_, _) =>
        {
            question.FlowDirection = Root.FlowDirection;
            ask.ShowAt(button);
        };
        if (may is not null) _pageRows.Add(() => button.IsEnabled = may());
        PageHost.Children.Add(button);
        PageHost.Children.Add(said);
    }

    // ===== What the pages share =====

    /// <summary>These options are read while connecting, so a connection that is up keeps the old ones.</summary>
    private bool MayBeInUse => _controller.StateName is "Connected" or "Preparing" or "Advertising";

    /// <summary>The cable starts a new connection, and there can be only one.</summary>
    private bool CanConnect => !MayBeInUse && !_connecting && !MustUndoFirst;

    /// <summary>This PC's proxy still points at the phone. Another connection would leave it there for good.</summary>
    private bool MustUndoFirst => _controller.ErrorCode == "ERR_ROLLBACK_INCOMPLETE";

    private void Saved(Option option, bool reconnect, string? more = null) =>
        option.Say(reconnect && MayBeInUse ? "SettingSavedReconnect" : "SettingSaved", more);

    private static void NotSaved(Option option)
    {
        LocalLog.Add("Windows would not save that");
        option.Say("SettingNotSaved", wrong: true);
    }

    /// <summary>Taking the permission away ends the tunnel that runs by it.</summary>
    private string? NeedsNoConnection() => MayBeInUse || _connecting ? "AdvancedNeedsNoConnection" : null;

    private static string? NeedsLeakBlock() => LeakProtection.IsEnabled() ? null : "AdvancedNeedsLeakBlock";

    /// <summary>From what is stored, so that what no page shows (strictLeakBlock) is kept.</summary>
    private static bool SaveExclusions(Func<LeakExclusions, LeakExclusions> change) =>
        CanRead(LeakExclusions.DefaultFilePath) &&
        LeakExclusions.Save(change(LeakExclusions.LoadOrDefault()), log: LocalLog.Add).Ok;

    private static bool SavePreferences(Func<ClientPreferences, ClientPreferences> change) =>
        CanRead(ClientPreferences.DefaultPath) &&
        ClientPreferences.Save(change(ClientPreferences.LoadOrDefault()), log: LocalLog.Add).Ok;

    /// <summary>A file held by another program loads as the defaults, and saving those would wipe the rest of it.</summary>
    private static bool CanRead(string path)
    {
        try
        {
            if (File.Exists(path)) File.ReadAllText(path);
            return true;
        }
        catch (Exception ex)
        {
            LocalLog.Add($"Not saved, because {Path.GetFileName(path)} cannot be read: {ex.Message}");
            return false;
        }
    }

    private void ConnectByCableFromPage()
    {
        if (!CanConnect) return;
        _localError = null;
        _controller.DismissError();
        ShowPage(null, back: true);
        OnConnectAdbClick(this, new RoutedEventArgs());
    }

    private void AddRule() =>
        PageHost.Children.Add(new Border { Style = (Style)Application.Current.Resources["Rule"] });

    private static Button Row(string name, string about, Action open, string? glyph = null)
    {
        var row = Wide("RowButton", RowContent(name, about, glyph), open);
        AutomationProperties.SetName(row, name);
        AutomationProperties.SetHelpText(row, about);
        return row;
    }

    private static Button Wide(string style, object content, Action click)
    {
        var button = new Button { Style = (Style)Application.Current.Resources[style], Content = content };
        button.Click += (_, _) => click();
        return button;
    }

    private static Button Quiet(string text, Action click)
    {
        var button = Wide("QuietButton", text, click);
        button.HorizontalAlignment = HorizontalAlignment.Right;
        // Its text ends where the page does, and a target of 44 does not push the lines apart.
        button.Margin = new Thickness(0, -8, -16, -8);
        button.VerticalAlignment = VerticalAlignment.Center;
        return button;
    }

    private static T Below<T>(T element, double above, double under) where T : FrameworkElement
    {
        element.Margin = new Thickness(element.Margin.Left, above, element.Margin.Right, under);
        return element;
    }

    /// <summary>A text of several lines is things to do in order, so each line gets its number.</summary>
    private static StackPanel Lines(string text)
    {
        var lines = text.Split('\n');
        var list = new StackPanel { Spacing = 8 };
        for (var i = 0; i < lines.Length; i++)
        {
            var line = Text("BodyText", lines[i]);
            if (lines.Length == 1)
            {
                list.Children.Add(line);
                continue;
            }
            var row = new Grid { ColumnSpacing = 8 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto, MinWidth = 16 });
            row.ColumnDefinitions.Add(new ColumnDefinition());
            Grid.SetColumn(line, 1);
            row.Children.Add(Text("NameText", Strings.Number($"{i + 1}")));
            row.Children.Add(line);
            list.Children.Add(row);
        }
        return list;
    }

    // ===== The log and the report =====

    private void RefreshLogs()
    {
        if (_logText is null) return;
        var logs = LocalLog.Snapshot();
        _logText.Text = logs.Count == 0
            ? Strings.Get("AdvancedLogsEmpty")
            : string.Join("\n", logs.Reverse().Select(entry =>
                $"{entry.ElapsedSeconds,7:F1}s  {entry.Message}"));
    }

    /// <summary>
    /// Puts the report on the clipboard and opens a GitHub issue with it
    /// already in the body. Two steps rather than one because the clipboard
    /// copy is what saves the report if the browser fails to open, and because
    /// a person who would rather send it somewhere else -- Telegram, mail --
    /// now has it in hand without being routed through GitHub first.
    /// </summary>
    private async void ShareLogs()
    {
        var entries = LocalLog.Snapshot()
            .Select(entry => (entry.ElapsedSeconds, entry.Message))
            .ToList();
        var facts = await Task.Run(_controller.SessionFacts);
        var report = DiagnosticReport.Build(StateSummary(), entries, AppVersion.Current, facts);

        try
        {
            var package = new Windows.ApplicationModel.DataTransfer.DataPackage();
            package.SetText(report);
            Windows.ApplicationModel.DataTransfer.Clipboard.SetContent(package);
            LocalLog.Add("Diagnostic report copied to the clipboard");
        }
        catch (Exception ex)
        {
            // Another program can hold the clipboard. Escaping, this would end the app.
            LocalLog.Add($"Could not copy the report to the clipboard: {ex.Message}");
        }

        await Windows.System.Launcher.LaunchUriAsync(new Uri(DiagnosticReport.IssueUrl(report)));
    }

    /// <summary>One line saying what went wrong, not just which screen is up.</summary>
    private string StateSummary()
    {
        var error = _localError ?? _controller.ErrorCode;
        return error is null ? _controller.StateName : $"Error: {error}";
    }
}
