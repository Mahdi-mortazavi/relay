using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Relay.App.Services;
using Relay.Core;

namespace Relay.App;

/// <summary>
/// The compact glass popover near the tray. It behaves like a macOS menu-bar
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
    private bool _pulsing;

    /// <summary>Live counters for the connected screen, read from the adapter.</summary>
    private readonly TunnelStats _stats = new();

    public MainWindow()
    {
        InitializeComponent();
        ApplyMaterial();
        Title = Strings.Get("AppName");
        ConfigureAppWindow();
        ApplyStrings();

        _controller.StateChanged += () => DispatcherQueue.TryEnqueue(OnStateChanged);
        _controller.TunnelStatsChanged += snap => DispatcherQueue.TryEnqueue(() => OnPipeTunnelStats(snap));
        LocalLog.Changed += () => DispatcherQueue.TryEnqueue(RefreshLogs);
        // Discovery runs on its own socket thread; everything it touches here
        // is UI, so it is marshalled rather than handled where it arrives.
        _discovery.DevicesChanged += _ => DispatcherQueue.TryEnqueue(OnDevicesChanged);
        _helpTimer = DispatcherQueue.CreateTimer();
        _helpTimer.Interval = TimeSpan.FromSeconds(5);
        _helpTimer.Tick += (_, _) => HelpBlockedPhone();
        _helpTimer.Start();
        Root.ActualThemeChanged += (_, _) => Render();
        AttachPressFeedback();
        AttachKeyboard();
        RefreshLogs();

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
        TitleText.Text = Strings.Get("AppName");
        IdleHeadline.Text = Strings.Get("IdleHeadline");
        IdleBody.Text = Strings.Get("IdleBody");
        ScanButton.Content = Strings.Get("ScanQr");
        EnterCodeButton.Content = Strings.Get("EnterCode");
        ConnectAdbButton.Content = Strings.Get("ConnectAdb");
        ToolTipService.SetToolTip(ConnectAdbButton, Strings.Get("ConnectAdbHint"));
        ScanHintText.Text = Strings.Get("ScanAiming");
        ScanCancelButton.Content = Strings.Get("Cancel");
        CodeHintText.Text = Strings.Get("CodeHint");
        CodeModeLink.Content = Strings.Get("CodeUseLong");
        FoundHeader.Text = Strings.Get("CodeNearby");
        CodeConnectButton.Content = Strings.Get("Connect");
        CodeCancelButton.Content = Strings.Get("Cancel");
        BusyText.Text = Strings.Get("BusyConnecting");
        BusyDetailText.Text = Strings.Get("BusyDetail");
        BusyCancelButton.Content = Strings.Get("Cancel");
        DisconnectButton.Content = Strings.Get("Disconnect");
        ErrorDismissButton.Content = Strings.Get("Dismiss");
        AdvancedHeader.Text = Strings.Get("Advanced");
        AdvancedVersionLabel.Text = Strings.Get("AdvancedVersion");
        AdvancedVersionValue.Text = AppVersion.Current;
        AdvancedAddressLabel.Text = Strings.Get("AdvancedAddress");
        AdvancedLogsLabel.Text = Strings.Get("AdvancedLogs");
        // Glyph-only buttons carry no text, so without these two they announce
        // nothing at all: a screen reader reaches the header and finds a pair of
        // unnamed buttons. The tooltip also does the explaining that "close does
        // not quit" needs, in the one place a person will look for it.
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(
            MinimiseButton, Strings.Get("WindowMinimise"));
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(
            CloseButton, Strings.Get("WindowClose"));
        ToolTipService.SetToolTip(MinimiseButton, Strings.Get("WindowMinimise"));
        ToolTipService.SetToolTip(CloseButton, Strings.Get("WindowCloseHint"));

        AdvancedLeakLabel.Text = Strings.Get("AdvancedLeakBlock");
        AdvancedLeakToggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedLeakToggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedLeakToggle, Strings.Get("AdvancedLeakBlockHint"));
        SyncLeakToggle();
        AdvancedKillSwitchLabel.Text = Strings.Get("AdvancedKillSwitch");
        AdvancedKillSwitchToggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedKillSwitchToggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedKillSwitchToggle, Strings.Get("AdvancedKillSwitchHint"));
        SyncKillSwitchToggle();
        AdvancedBlockLanLabel.Text = Strings.Get("AdvancedBlockLan");
        AdvancedBlockLanToggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedBlockLanToggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedBlockLanToggle, Strings.Get("AdvancedBlockLanHint"));
        AdvancedAllowDiscoveryLabel.Text = Strings.Get("AdvancedAllowDiscovery");
        AdvancedAllowDiscoveryToggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedAllowDiscoveryToggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedAllowDiscoveryToggle, Strings.Get("AdvancedAllowDiscoveryHint"));
        AdvancedPersistKillSwitchLabel.Text = Strings.Get("AdvancedPersistKillSwitch");
        AdvancedPersistKillSwitchToggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedPersistKillSwitchToggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedPersistKillSwitchToggle, Strings.Get("AdvancedPersistKillSwitchHint"));
        AdvancedExcludeCidrsLabel.Text = Strings.Get("AdvancedExcludeCidrs");
        ToolTipService.SetToolTip(AdvancedExcludeCidrsBox, Strings.Get("AdvancedExcludeCidrsHint"));
        AdvancedSaveExclusionsButton.Content = Strings.Get("AdvancedExclusionsSave");
        SyncExclusionsControls();
        AdvancedIpv6Label.Text = Strings.Get("AdvancedIpv6");
        AdvancedIpv6Toggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedIpv6Toggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedIpv6Toggle, Strings.Get("AdvancedIpv6Hint"));
        AdvancedCustomDnsLabel.Text = Strings.Get("AdvancedCustomDns");
        ToolTipService.SetToolTip(AdvancedCustomDnsBox, Strings.Get("AdvancedCustomDnsHint"));
        AdvancedSavePrefsButton.Content = Strings.Get("AdvancedPrefsSave");
        SyncPreferencesControls();
        AdvancedAutoUpdateLabel.Text = Strings.Get("AdvancedAutoUpdate");
        AdvancedAutoUpdateToggle.OnContent = Strings.Get("AdvancedLeakBlockOn");
        AdvancedAutoUpdateToggle.OffContent = Strings.Get("AdvancedLeakBlockOff");
        ToolTipService.SetToolTip(AdvancedAutoUpdateToggle, Strings.Get("AdvancedAutoUpdateHint"));
        SyncAutoUpdateToggle();
        AdvancedStartupLabel.Text = Strings.Get("AdvancedStartup");
        AdvancedStartupToggle.OnContent = Strings.Get("AdvancedStartupOn");
        AdvancedStartupToggle.OffContent = Strings.Get("AdvancedStartupOff");
        SyncStartupToggle();
        AdvancedLogsClear.Content = Strings.Get("AdvancedLogsClear");
        AdvancedLogsShare.Content = Strings.Get("AdvancedLogsShare");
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

        // No per-key colour table here any more.
        //
        // There used to be one, and it was a third copy of the palette: the
        // accent existed as #45D6B8 in shared/design-tokens.json, #4ADFBF in
        // Styles/Tokens.xaml, and (0xFF,0x4A,0xDF,0xBF) again in this switch.
        // Every one of those five keys is defined in Tokens.xaml, so the table
        // could only ever be reached by an app whose resources failed to merge —
        // and in that app it made a broken theme render as a correct one, which
        // is how a drifted value survives being looked at.
        //
        // A missing token now degrades to something visible and plainly
        // unstyled, except for the one key that is a window background: a
        // translucent fallback there would leave the desktop showing through.
        LocalLog.Add($"Theme resource missing: {key}");
        return new Microsoft.UI.Xaml.Media.SolidColorBrush(
            key == "WindowSolidBrush"
                ? Windows.UI.Color.FromArgb(0xFF, 0x12, 0x16, 0x1D)
                : Windows.UI.Color.FromArgb(0x5C, 0xFF, 0xFF, 0xFF));
    }

    private void Render()
    {
        // A local input error (bad scan/code, camera) is a first-class Render
        // state, so a later Render (e.g. from a theme change) can't erase it.
        if (_localError is not null)
        {
            ShowOnly(ErrorPanel);
            ApplyError(_localError);
            SetStatusChip("DangerBrush", Strings.Get("StatusError"));
            return;
        }

        var state = _controller.StateName;
        var reconnecting = _controller.Reconnecting && state == "Connected";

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
            state == "Idle" && _mode == InputMode.Scanning ? ScanPanel
            : state == "Idle" && _mode == InputMode.Code ? CodePanel
            // Asking the phone happens before the controller has any state
            // of its own, so this is the one busy screen the window owns.
            : state == "Idle" && _mode == InputMode.Pairing ? BusyPanel
            : state == "Idle" ? IdlePanel
            : state is "Preparing" or "Advertising" ? BusyPanel
            : state == "Connected" ? ConnectedPanel
            : state == "Error" ? ErrorPanel
            : IdlePanel);

        // Refresh the phones on the idle screen whenever it is the screen being
        // shown, so it is never a stale list from the last time it was open.
        if (ReferenceEquals(_visiblePanel, IdlePanel)) PopulateIdleList();

        if (state == "Connected") StartStats(); else StopStats();

        SetStatusChip(
            reconnecting ? "WarningBrush"
            : state switch
            {
                "Connected" => "AccentBrush",
                "Error" => "DangerBrush",
                "Preparing" or "Advertising" => "LabelSecondary",
                _ => "LabelQuaternary",
            },
            reconnecting ? Strings.Get("Reconnecting")
            : state switch
            {
                "Connected" => Strings.Get("StatusConnected"),
                "Preparing" or "Advertising" => Strings.Get("StatusConnecting"),
                // The dot was red and the word said "Not connected" (P-05).
                "Error" => Strings.Get("StatusError"),
                _ => Strings.Get("StatusIdle"),
            });

        if (state == "Connected" && _controller.Payload is { } payload)
        {
            ConnectedText.Text = string.Format(Strings.Get("ConnectedVia"), payload.Name ?? payload.Host);
            // The address line says how, when the phone told us: a person who
            // plugged a cable in should be able to see that it is the one being
            // used, rather than inferring it from the speed.
            var link = payload.Transport switch
            {
                QrPayload.TransportAdb => "LinkAdb",
                QrPayload.TransportWifiDirect => "LinkWifiDirect",
                _ => _discovery.LinkStringKeyFor(payload.Host),
            };
            ConnectedDetailText.Text = payload.Transport == QrPayload.TransportAdb
                ? Strings.Get("LinkAdb") // its address is this PC's own
                : link is null
                ? $"{payload.Host}:{payload.Port}"
                : $"{payload.Host}:{payload.Port} · {Strings.Get(link)}";
            var features = new List<string>();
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
            if (!string.IsNullOrWhiteSpace(payload.Wg?.DohUrl))
            {
                features.Add(Strings.Get("FeatureDoh"));
            }
            if (features.Count > 0)
            {
                ConnectedFeaturesText.Text = string.Join(" · ", features);
                ConnectedFeaturesText.Visibility = Visibility.Visible;
            }
            else
            {
                ConnectedFeaturesText.Text = string.Empty;
                ConnectedFeaturesText.Visibility = Visibility.Collapsed;
            }
            ReconnectingText.Text = Strings.Get("Reconnecting");
            ReconnectingBanner.Visibility = Show(reconnecting);
            ConnectedDot.Fill = ThemeBrush(reconnecting ? "WarningBrush" : "AccentBrush");
            // The halo breathes only while the link is healthy; during a
            // reconnect it holds still, so "working on it" and "working" are
            // not signalled by the same movement. Started once on entry rather
            // than on every Render: restarting a looping animation snaps it back
            // to its first keyframe, which reads as a stutter every time an
            // unrelated state notification arrives.
            SetPulsing(!reconnecting);
        }
        if (_controller.TryingCable)
        {
            BusyText.Text = Strings.Get("BusyCable");
            BusyDetailText.Text = Strings.Get("BusyCableAgain");
        }
        else if (state == "Preparing")
        {
            BusyText.Text = Strings.Get("BusyConnecting");
            BusyDetailText.Text = Strings.Get("BusyDetail");
        }
        if (state == "Error") ApplyError(_controller.ErrorCode ?? string.Empty);

        AdvancedAddressValue.Text = _controller.Payload is { } p ? $"{p.Host}:{p.Port}" : "—";
    }

    /// <summary>
    /// Swaps the visible panel, animating the change. The outgoing panel fades
    /// before the incoming one rises, so the two never overlap into a smear —
    /// and when the target is already showing, nothing animates at all, which
    /// is what stops a routine Render (a theme change, a log line) from
    /// re-playing the entrance under the user.
    /// </summary>
    private void ShowOnly(FrameworkElement panel)
    {
        if (ReferenceEquals(_visiblePanel, panel)) return;

        var outgoing = _visiblePanel;
        _visiblePanel = panel;

        foreach (var other in AllPanels)
        {
            if (!ReferenceEquals(other, panel) && !ReferenceEquals(other, outgoing))
            {
                other.Visibility = Visibility.Collapsed;
            }
        }

        if (!ReferenceEquals(panel, ConnectedPanel)) SetPulsing(false);

        // Measure *after* the swap, not alongside it: the outgoing panel is
        // still laid out during its fade, so resizing now would size the window
        // to the screen the user is leaving.
        if (outgoing is not null)
        {
            Motion.ExitPanel(outgoing, () =>
            {
                // Another change can come during this fade, and its own fade can end
                // first. What is wanted now is what gets shown, and only once: two
                // screens were drawn on top of each other here (#188).
                if (_visiblePanel!.Visibility == Visibility.Visible) return;
                Motion.EnterPanel(_visiblePanel);
                ResizeToContent();
            });
        }
        else
        {
            Motion.EnterPanel(panel);
            ResizeToContent();
        }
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
        ErrorTitle.Text = Strings.Get(title);
        ErrorText.Text = (_localError is not null ? _cableError : _controller.CableError) is { } cable
            ? $"{Strings.Get(body)}\n\n{Strings.Format("CableTriedToo", Strings.Get(ErrorWords.For(cable).Body))}"
            : Strings.Get(body);
        ErrorPrimaryButton.Content = primary is null ? string.Empty : Strings.Get(primary);
        ErrorPrimaryButton.Visibility = Show(primary is not null);
        ErrorCodeButton.Content = Strings.Get("EnterCode");
        ErrorCodeButton.Visibility = Show(_controller.LockdownLeft && primary != "EnterCode");
        ErrorDismissButton.Content = Strings.Get("Dismiss");
        Announce(ErrorTitle);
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

    private void SetPulsing(bool on)
    {
        if (on == _pulsing) return;
        _pulsing = on;
        if (on) Motion.StartPulse(ConnectedHalo, 0.5); else Motion.StopPulse(ConnectedHalo);
    }

    private void SetStatusChip(string brushKey, string label)
    {
        StatusDot.Fill = ThemeBrush(brushKey);
        if (StatusChipText.Text == label) return;
        StatusChipText.Text = label;
        Announce(StatusChipText);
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
        UpdateProbing();
        Render();
    }

    /// <summary>The recovery the error itself suggests, so there is always a way forward.</summary>
    private async void OnErrorPrimaryClick(object sender, RoutedEventArgs e)
    {
        var action = _errorAction;
        _localError = null;
        switch (action)
        {
            case "ScanQr":
                _controller.DismissError();
                OnScanClick(sender, e);
                break;
            case "EnterCode":
            case "EnterCodeInstead":
                _controller.DismissError();
                OnEnterCodeClick(sender, e);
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

    private void OnErrorCodeClick(object sender, RoutedEventArgs e)
    {
        _controller.DismissError();
        OnEnterCodeClick(sender, e);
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
