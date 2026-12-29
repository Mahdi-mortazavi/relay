using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Relay.App.Services;
using Relay.Core;

namespace Relay.App;

/// <summary>
/// The compact popover near the tray. It behaves like a macOS menu-bar
/// popover: the tray icon shows it (brought to the real foreground), and it
/// hides itself when it loses focus. The UI is a projection of AppController
/// state plus a local input mode (scanning / code entry).
///
/// Two departures from that model, both because Windows is not macOS. It appears
/// in Alt-Tab, because Windows 11 hides new tray icons in the overflow and a
/// person who cannot find the icon has no way back at all. And it does not
/// auto-hide while connected, because that is exactly when someone comes looking
/// for it -- to see the state, or to disconnect.
/// </summary>
public sealed partial class MainWindow : Window
{
    private readonly AppController _controller = AppController.Instance;

    /// <summary>
    /// Listens for phones announcing themselves, so a two-digit code can be
    /// resolved to an address. Started once and left running: discovery has to
    /// already know about a phone by the time someone finishes typing, and a
    /// listener that starts when the box opens would find nothing for a second.
    /// </summary>
    private readonly LanDiscovery _discovery = new();

    private enum InputMode { None, Scanning, Code, Pairing }
    private InputMode _mode = InputMode.None;
    private string? _localError;

    /// <summary>Why the USB cable could not stand in, said under an error about the network.</summary>
    private string? _cableError;

    /// <summary>Where a helper on the phone takes the tunnel (ADR-0013, "Ports").</summary>
    private const int HelperTunnelPort = 51822;

    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _helpTimer;

    private FrameworkElement? _visiblePanel;
    private string? _errorAction;
    private string? _errorSecond;

    /// <summary>What the busy screen says, as keys, so that a change of language can say it again.</summary>
    private (string Title, string Detail) _busy = ("BusyConnecting", "BusyDetail");

    /// <summary>Live counters for the connected screen, read from the adapter.</summary>
    private readonly TunnelStats _stats = new();

    public MainWindow()
    {
        InitializeComponent();
        ConfigureAppWindow();
        ApplyStrings();
        LayOut();

        _controller.StateChanged += () => DispatcherQueue.TryEnqueue(OnStateChanged);
        _controller.TunnelStatsChanged += snap => DispatcherQueue.TryEnqueue(() => OnPipeTunnelStats(snap));
        LocalLog.Changed += () => DispatcherQueue.TryEnqueue(RefreshLogs);
        // Discovery runs on its own socket thread; everything it touches here
        // is UI, so it is marshalled rather than handled where it arrives.
        _discovery.DevicesChanged += _ => DispatcherQueue.TryEnqueue(OnDevicesChanged);
        _helpTimer = DispatcherQueue.CreateTimer();
        _helpTimer.Interval = TimeSpan.FromSeconds(5);
        _helpTimer.Tick += (_, _) =>
        {
            HelpBlockedPhone();
            EndBlockedSession();
        };
        _helpTimer.Start();
        // Later, and not now: the choice is made in a box of the page this builds again.
        Strings.Changed += () => DispatcherQueue.TryEnqueue(OnLanguageChanged);
        SystemPreferences.OnTextScaleChanged(() => DispatcherQueue.TryEnqueue(LayOut));
        AttachPressFeedback();
        AttachKeyboard();

        // Start listening straight away. Someone types two digits in about a
        // second, and a listener that only starts when the code box opens would
        // still be empty when they finish -- they would be told no phone is
        // there while the phone is shouting on the wire.
        try
        {
            _discovery.Start();
            _discoveryListening = true;
        }
        catch (Exception ex)
        {
            // Another program on 47654, or a policy that forbids the bind.
            // Pairing by QR and by the eight-character code both still work, so
            // this is not a dialog — but it was only a log line, and that was
            // the mistake: the person sat in front of an empty list being told
            // to start sharing on a phone that already was. The fallbacks only
            // help someone who knows to reach for them. PopulateIdleList says so.
            _discoveryListening = false;
            LocalLog.Add($"Device discovery unavailable: {ex.Message}");
        }

        Render();
    }

    private void ApplyStrings()
    {
        Title = Strings.Get("AppName");
        Root.FlowDirection = Strings.IsPersian ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        TitleText.Text = Strings.Get("AppName");
        IdleHelpButton.Content = Strings.Get("ErrVpnHelpKnown");
        ScanButton.Content = Strings.Get("ScanQr");
        CheckButton.Content = Strings.Get("CheckTitle");
        ScanRow.Content = RowContent(Strings.Get("ScanQr"));
        EnterCodeButton.Content = RowContent(Strings.Get("EnterCode"));
        ConnectAdbButton.Content = RowContent(Strings.Get("ConnectAdb"), Strings.Get("ConnectAdbHint"));
        AutomationProperties.SetName(ScanRow, Strings.Get("ScanQr"));
        AutomationProperties.SetName(EnterCodeButton, Strings.Get("EnterCode"));
        AutomationProperties.SetName(ConnectAdbButton, Strings.Get("ConnectAdb"));
        AutomationProperties.SetHelpText(ConnectAdbButton, Strings.Get("ConnectAdbHint"));
        ScanHintText.Text = Strings.Get("ScanAiming");
        ScanCancelButton.Content = Strings.Get("Cancel");
        AutomationProperties.SetName(CodeBox, Strings.Get("EnterCode"));
        CodeModeLink.Content = Strings.Get(_longCode ? "CodeUseShort" : "CodeUseLong");
        FoundHeader.Text = Strings.Get("CodeNearby");
        CodeConnectButton.Content = Strings.Get("Connect");
        CodeCancelButton.Content = Strings.Get("Cancel");
        BusyCancelButton.Content = Strings.Get("Cancel");
        DisconnectButton.Content = Strings.Get("Disconnect");
        ErrorDismissButton.Content = Strings.Get("Dismiss");
        StatDownLabel.Text = Strings.Get("StatDown");
        StatUpLabel.Text = Strings.Get("StatUp");
        StatLatencyLabel.Text = Strings.Get("StatLatency");
        StatDurationLabel.Text = Strings.Get("StatConnectedFor");
        // Glyph-only buttons carry no text, so without a name they announce
        // nothing at all: a screen reader reaches the header and finds a row of
        // unnamed buttons. The tooltip also does the explaining that "close does
        // not quit" needs, in the one place a person will look for it.
        Describe(BackButton, Strings.Get("SettingsBack"));
        Describe(SettingsButton, Strings.Get("Settings"), $"{Strings.Get("Settings")} (Ctrl+,)");
        Describe(MinimiseButton, Strings.Get("WindowMinimise"));
        Describe(CloseButton, Strings.Get("WindowClose"), Strings.Get("WindowCloseHint"));

        Typeset(Root);
        // A number that changes every second must not make its line jump. Estedad's own tabular
        // digits stand so far apart that a number falls into pieces, so Persian keeps the others.
        foreach (var number in new[] { StatDownRate, StatUpRate, StatLatency, StatDuration, StatTotals })
        {
            Typography.SetNumeralAlignment(number, Strings.IsPersian
                ? FontNumeralAlignment.Normal : FontNumeralAlignment.Tabular);
        }
    }

    private static void Describe(Button button, string name, string? tip = null)
    {
        AutomationProperties.SetName(button, name);
        ToolTipService.SetToolTip(button, tip ?? name);
    }

    /// <summary>Everything on the screen again, in the other language. The connection is not touched.</summary>
    private void OnLanguageChanged()
    {
        ApplyStrings();
        if (_mode == InputMode.Code)
        {
            PopulateFoundList();
            EvaluateCode(mayConnect: false);
        }
        Render();
        if (_statsTimer is not null) ShowStats();
        if (_page is { } page)
        {
            RebuildPage(page);
            // The box the language was chosen in is another one now, and the focus went with the old one.
            PageHost.UpdateLayout();
            PageHost.Children.OfType<StackPanel>().SelectMany(option => option.Children).OfType<ComboBox>()
                .FirstOrDefault()?.Focus(FocusState.Programmatic);
        }
    }

    /// <summary>
    /// Resolves a token from the design system, falling back to a literal only
    /// if the dictionary somehow is not loaded — this app is unpackaged and a
    /// missing resource must never be able to fault the window.
    /// </summary>
    private Microsoft.UI.Xaml.Media.Brush ThemeBrush(string key)
    {
        if (Root.Resources.TryGetValue(key, out var local) &&
            local is Microsoft.UI.Xaml.Media.Brush b1) return b1;
        if (Application.Current.Resources.TryGetValue(key, out var app) &&
            app is Microsoft.UI.Xaml.Media.Brush b2) return b2;

        // A missing token degrades to something visible and plainly unstyled. A
        // table of colours here once made a broken theme render as a correct one.
        LocalLog.Add($"Theme resource missing: {key}");
        return new Microsoft.UI.Xaml.Media.SolidColorBrush(Windows.UI.Color.FromArgb(0x5C, 0xFF, 0xFF, 0xFF));
    }

    private void Render()
    {
        var state = _controller.StateName;
        var reconnecting = _controller.Reconnecting && state == "Connected";
        // A local input error (bad scan/code, camera) is a first-class Render
        // state, so a later Render can't erase it.
        var error = _localError ?? (state == "Error" ? _controller.ErrorCode ?? string.Empty : null);

        // Float only while it is behaving like a popover. Once connected it
        // stays put instead of auto-hiding, and a small always-on-top panel
        // parked over everything you do is the kind of thing people close and
        // then cannot find again.
        if (_presenter is not null)
        {
            var transient = state != "Connected";
            if (_presenter.IsAlwaysOnTop != transient) _presenter.IsAlwaysOnTop = transient;
        }

        ShowOnly(
            error is not null ? ErrorPanel
            : state == "Connected" ? ConnectedPanel
            : state is "Preparing" or "Advertising" ? BusyPanel
            : _mode switch
            {
                InputMode.Scanning => ScanPanel,
                InputMode.Code => CodePanel,
                // Asking the phone happens before the controller has any state
                // of its own, so this is the one busy screen the window owns.
                InputMode.Pairing => BusyPanel,
                _ => IdlePanel,
            });

        // Refresh the phones on the idle screen whenever it is the screen being
        // shown, so it is never a stale list from the last time it was open.
        if (ReferenceEquals(_visiblePanel, IdlePanel)) PopulateIdleList();

        if (state == "Connected") StartStats(); else StopStats();

        var word = Strings.Get(
            error is not null ? "StatusError"
            : reconnecting ? "Reconnecting"
            : _mode == InputMode.Pairing || _controller.TryingCable ? "StatusConnecting"
            : state switch
            {
                "Connected" => "StatusConnected",
                "Preparing" or "Advertising" => "StatusConnecting",
                _ => "StatusIdle",
            });
        if (StatusChipText.Text != word)
        {
            StatusChipText.Text = word;
            Announce(StatusChipText);
        }

        if (state == "Connected" && _controller.Payload is { } payload) ShowConnection(payload, reconnecting);
        if (_controller.TryingCable) _busy = ("BusyCable", "BusyCableAgain");
        else if (state == "Preparing") _busy = ("BusyConnecting", _controller.WindowsMayAsk ? "BusyDetail" : "BusyPhone");
        BusyText.Text = Strings.Get(_busy.Title);
        // The name the phone is shown, so the two screens can be checked
        // against each other (P-15). PairingClient sends this same name.
        BusyDetailText.Text = Strings.Format(_busy.Detail, Environment.MachineName);
        if (error is not null) ApplyError(error);

        ShowSpan();
        // The camera takes the Span's place: there is no room for both.
        Stage.Visibility = Show(!ReferenceEquals(_visiblePanel, ScanPanel));
        Footer.Visibility = Show(_page is null && ReferenceEquals(_visiblePanel, ConnectedPanel));
        RefreshPage();
        ResizeToContent();
    }

    /// <summary>Both copies of the Span, from what is really so.</summary>
    private void ShowSpan()
    {
        var state = _controller.StateName;
        var span = SpanState.Of(
            state,
            _localError ?? (state == "Error" ? _controller.ErrorCode ?? string.Empty : null),
            _controller.Reconnecting,
            _mode == InputMode.Pairing || _controller.TryingCable,
            _discovery.Devices.Where(d => d.CanPairByCode).Select(d => d.RepliesBlocked).ToList());
        BigSpan.Show(span);
        SmallSpan.Show(span);
    }

    private void ShowConnection(QrPayload payload, bool reconnecting)
    {
        ConnectedText.Text = reconnecting
            ? Strings.Get("Reconnecting")
            : string.Format(Strings.Get("ConnectedVia"), OnOneLine(payload.Name ?? payload.Host));

        var features = new List<string>();
        // How, when the phone told us: a person who plugged a cable in should
        // be able to see that it is the one being used, rather than inferring
        // it from the speed.
        var link = payload.Transport switch
        {
            QrPayload.TransportAdb => "LinkAdb",
            QrPayload.TransportWifiDirect => "LinkWifiDirect",
            _ => _discovery.LinkStringKeyFor(payload.Host),
        };
        if (link is not null) features.Add(Strings.Get(link));
        // The phone's own ports are others, so this one says who carries the tunnel.
        if (payload.Transport != QrPayload.TransportAdb && payload.Port == HelperTunnelPort)
        {
            features.Add(Strings.Get("FeatureHelper"));
        }
        if (!string.IsNullOrWhiteSpace(payload.Wg?.ClientIpv6) &&
            ClientPreferences.LoadOrDefault().EnableIpv6Tunnel)
        {
            features.Add(Strings.Get("FeatureIpv6"));
        }
        if (!string.IsNullOrWhiteSpace(payload.Wg?.DohUrl)) features.Add(Strings.Get("FeatureDoh"));
        ConnectedFeaturesText.Text = string.Join(" · ", features);
        ConnectedFeaturesText.Visibility = Show(features.Count > 0);
    }

    /// <summary>A short name such as "Pixel 8" goes to the next line whole.</summary>
    private static string OnOneLine(string name) => name.Length <= 12 ? name.Replace(' ', '\u00A0') : name;

    /// <summary>
    /// Swaps the visible panel, at once: the Span above it draws the change, and nothing moves on
    /// opening a screen. No fade also means that no two screens can overlap (#188).
    /// </summary>
    private void ShowOnly(FrameworkElement panel)
    {
        if (ReferenceEquals(_visiblePanel, panel)) return;
        // So that the same error, back after another try, is announced again.
        if (ReferenceEquals(_visiblePanel, ErrorPanel)) ErrorTitle.Text = string.Empty;
        _visiblePanel = panel;
        foreach (var other in AllPanels) other.Visibility = Show(ReferenceEquals(other, panel));
        LayOut();
        if (_page is null) Scroller.ChangeView(null, 0, null, disableAnimation: true);
    }

    private FrameworkElement[] AllPanels => new FrameworkElement[]
        { IdlePanel, ScanPanel, CodePanel, BusyPanel, ConnectedPanel, ErrorPanel };

    /// <summary>
    /// Errors get a name and a next step, not one block of prose. The primary
    /// action is the thing that most often fixes it, so recovering does not
    /// mean going back to the start and working out what to press.
    /// </summary>
    private void ApplyError(string code)
    {
        var (title, body, primary) = ErrorWords.For(code);
        _errorAction = primary;
        _errorSecond = _controller.LockdownLeft && primary != "EnterCode" ? "EnterCode" : ErrorWords.Second(code);
        var before = (ErrorTitle.Text, ErrorText.Text);
        ErrorTitle.Text = Strings.Get(title);
        ErrorText.Text = (_localError is not null ? _cableError : _controller.CableError) is { } cable
            ? $"{Strings.Get(body)}\n\n{Strings.Format("CableTriedToo", Strings.Get(ErrorWords.For(cable).Body))}"
            : Strings.Get(body);
        ErrorPrimaryButton.Content = primary is null ? string.Empty : Strings.Get(primary);
        ErrorPrimaryButton.Visibility = Show(primary is not null);
        ErrorSecondButton.Content = _errorSecond is null ? string.Empty : Strings.Get(_errorSecond);
        ErrorSecondButton.Visibility = Show(_errorSecond is not null);
        LayOut();
        if (before != (ErrorTitle.Text, ErrorText.Text)) Announce(ErrorTitle);
    }

    /// <summary>
    /// Tells Narrator a live region changed. Nothing announced a state
    /// change before (P-24): "Connected" and every error arrived silently.
    /// </summary>
    private static void Announce(FrameworkElement element)
    {
        try
        {
            var peer = FrameworkElementAutomationPeer.FromElement(element)
                ?? FrameworkElementAutomationPeer.CreatePeerForElement(element);
            peer?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
        }
        catch (Exception)
        {
            // Accessibility plumbing must never be why the window fails.
        }
    }

    private static Visibility Show(bool visible) => visible ? Visibility.Visible : Visibility.Collapsed;

    /// <summary>
    /// Renders, and keeps the two things that outlive the window in step with
    /// the state: whether we are still probing, and which phone we are allowed
    /// to follow.
    /// </summary>
    private void OnStateChanged()
    {
        if (_controller.StateName != "Connected")
        {
            // The session that drew this code is over. Keeping it would let the
            // next phone to draw the same two digits look like ours.
            _pairedCode = null;
        }
        if (_controller.StateName is not ("Preparing" or "Advertising")) _diallingCode = null;
        UpdateProbing();
        // A phone that moved before the tunnel could be told is followed as soon as it can be.
        FollowIfMoved();
        Render();
    }

    /// <summary>The recovery the error itself suggests, so there is always a way forward.</summary>
    private void OnErrorPrimaryClick(object sender, RoutedEventArgs e) => ActOnError(_errorAction);

    private void OnErrorSecondClick(object sender, RoutedEventArgs e) => ActOnError(_errorSecond);

    private async void ActOnError(string? action)
    {
        if (action is "ErrVpnHelp" or "ErrVpnHelpKnown")
        {
            // The error stays behind the page, so Back returns to it.
            OpenPage(Page.Vpn);
            return;
        }
        _localError = null;
        switch (action)
        {
            case "ScanQr":
                _controller.DismissError();
                OnScanClick(this, new RoutedEventArgs());
                break;
            case "EnterCode":
            case "EnterCodeInstead":
                _controller.DismissError();
                OnEnterCodeClick(this, new RoutedEventArgs());
                break;
            case "Disconnect":
                await DisconnectFromErrorAsync();
                break;
            default:
                _controller.DismissError();
                _mode = InputMode.None;
                Render();
                if (action == "TryAgain" && _lastAttempt is { } again) await again();
                break;
        }
    }

    /// <summary>Backs out of scanning, code entry, or a local error — whichever is up.</summary>
    private void OnCancelClick(object sender, RoutedEventArgs e)
    {
        // Escape reaches here from the error surface too, and a cancel that
        // leaves the error still on screen is a key that appears to do nothing.
        _localError = null;
        AbandonAttempt();
        StopScanning();
        SayIfStillLocked();
    }

    /// <summary>
    /// Cancels an in-flight connection attempt. "stop" is a legal transition out
    /// of both Preparing and Advertising, and ConnectAsync already unwinds a
    /// proxy it applied if the state moved underneath it — so this genuinely
    /// aborts the attempt rather than only hiding the progress ring.
    /// </summary>
    private async void OnBusyCancelClick(object sender, RoutedEventArgs e)
    {
        _localError = null;
        _mode = InputMode.None;
        AbandonAttempt();
        // While the phone is asking there is no session yet, so the disconnect
        // changes no state and nothing else would take the busy screen down.
        Render();
        await _controller.DisconnectAsync();
    }

    private async void OnDisconnectClick(object sender, RoutedEventArgs e) =>
        await _controller.DisconnectAsync();

    private async void OnDismissClick(object sender, RoutedEventArgs e)
    {
        // For a failed rollback the action is "retry the disconnect", not dismiss.
        // The same when a dead tunnel left the kill switch on: giving the session
        // up has to give this PC its internet back.
        if ((_localError is null && _controller.ErrorCode == "ERR_ROLLBACK_INCOMPLETE") || _controller.LockdownLeft)
        {
            _localError = null;
            await DisconnectFromErrorAsync();
            return;
        }
        _localError = null;
        _controller.DismissError();
        Render();
    }

    /// <summary>An error of the window's own has no session behind it, so no state change redraws it.</summary>
    private async Task DisconnectFromErrorAsync()
    {
        await _controller.DisconnectAsync();
        if (!SayIfStillLocked()) Render();
    }

    /// <summary>The idle screen does not say why this PC has no internet, so it is not shown instead.</summary>
    private bool SayIfStillLocked()
    {
        if (_controller.StateName != "Idle" || !_controller.LockdownLeft) return false;
        ShowLocalError("ERR_WG_LOCKDOWN_LEFT");
        return true;
    }

    private void ShowLocalError(string code, string? cableError = null)
    {
        _localError = code;
        _cableError = cableError;
        LocalLog.Add(cableError is null ? $"Showed {code}" : $"Showed {code}, and {cableError} for the cable");
        _mode = InputMode.None;
        Render();
    }
}
