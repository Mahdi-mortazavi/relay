using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Relay.App.Services;
using Relay.Core;
using Windows.Graphics.Imaging;

namespace Relay.App;

/// <summary>Finding a phone: the camera, the typed code, and the list of phones announcing themselves.</summary>
public sealed partial class MainWindow
{
    private CameraQrScanner? _scanner;
    private long _lastPreviewTicks;

    /// <summary>
    /// True while the code box is asking for the fallback code
    /// instead of the two digits the phone normally shows.
    /// </summary>
    private bool _longCode;

    /// <summary>
    /// Whether the discovery socket actually came up. False means two digits
    /// cannot work on this PC at all, and the empty list has to say so rather
    /// than blaming the phone. See <see cref="DiscoveryHealth"/>.
    /// </summary>
    private bool _discoveryListening;

    /// <summary>
    /// Probe while someone is looking, and while a tunnel is up.
    ///
    /// The second half is not for the pairing screen. It is how the tunnel
    /// learns the phone has changed address: Windows Firewall drops
    /// unsolicited inbound UDP to an unelevated app, and Relay's installer is
    /// per-user so it cannot add a rule, which means the beacons announcing the
    /// new lease do not arrive unless this end has sent something first. Stop
    /// probing on hide and the roaming fix works only with the window open,
    /// which is the case it is least needed in.
    ///
    /// ponytail: one small datagram per interface per second, and only while a
    /// tunnel it would otherwise lose is running. Give discovery a slower
    /// interval for this if a battery ever complains.
    /// </summary>
    private void UpdateProbing()
    {
        try { _discovery.SetProbing(_shown || _controller.StateName == "Connected"); }
        catch (Exception ex) { LocalLog.Add($"Probe failed: {ex.Message}"); }
    }

    private async void OnScanClick(object sender, RoutedEventArgs e)
    {
        _localError = null;
        _mode = InputMode.Scanning;
        Render();
        _scanner = new CameraQrScanner();
        _scanner.PreviewFrame += OnPreviewFrame;
        _scanner.Decoded += OnQrDecoded;
        try
        {
            await _scanner.StartAsync();
        }
        catch (Exception)
        {
            StopScanning();
            ShowLocalError("ERR_CAMERA_DENIED");
        }
    }

    private void OnPreviewFrame(SoftwareBitmap bitmap)
    {
        // ~10 fps is plenty for framing a QR; drop the rest.
        var now = Environment.TickCount64;
        if (now - _lastPreviewTicks < 100)
        {
            bitmap.Dispose();
            return;
        }
        _lastPreviewTicks = now;

        // A DispatcherQueueHandler returns void, so this lambda is an async void
        // running ten times a second for the whole scan: SetBitmapAsync is a
        // WinRT call that throws while the XAML core is tearing down, and an
        // escape would reach App.UnhandledException and kill the process
        // mid-scan. The old frame is also disposed *after* the new one is in
        // place, rather than from a stale local that two interleaved callbacks
        // could both read as null (which leaked the unmanaged bitmap).
        var queued = DispatcherQueue.TryEnqueue(async () =>
        {
            try
            {
                using (bitmap)
                {
                    if (_mode != InputMode.Scanning) return;
                    var source = new SoftwareBitmapSource();
                    await source.SetBitmapAsync(bitmap);
                    var previous = PreviewImage.Source as SoftwareBitmapSource;
                    PreviewImage.Source = source;
                    previous?.Dispose();
                }
            }
            catch (Exception ex)
            {
                LocalLog.Add($"Preview frame dropped: {ex.Message}");
            }
        });
        // The queue refuses work once it is shutting down; that frame still owns
        // an unmanaged bitmap nobody else will free.
        if (!queued) bitmap.Dispose();
    }

    private void OnQrDecoded(string text)
    {
        DispatcherQueue.TryEnqueue(async () =>
        {
            if (_mode != InputMode.Scanning) return;
            StopScanning();

            var decoded = QrPayloadCodec.Decode(text);
            if (!decoded.IsOk)
            {
                ShowLocalError(decoded.Reason == "unknown-version" ? "ERR_QR_NEWER_VERSION" : "ERR_QR_INVALID");
                return;
            }
            _localError = null;
            var payload = decoded.Payload!;
            _lastAttempt = () => _controller.ConnectAsync(payload);
            await _controller.ConnectAsync(payload);
        });
    }

    private void StopScanning()
    {
        _mode = InputMode.None;
        _scanner?.Dispose();
        _scanner = null;
        PreviewImage.Source = null;
        Render();
    }

    private void OnEnterCodeClick(object sender, RoutedEventArgs e)
    {
        _localError = null;
        _mode = InputMode.Code;
        _longCode = false;
        _connecting = false;
        CodeBox.Text = string.Empty;
        ApplyCodeMode();
        // Ask straight away rather than waiting out a probe tick: the phone can
        // answer before the box has finished animating in, and a list that
        // fills a second after the user starts typing has already lost them.
        try { _discovery.Probe(); } catch (Exception ex) { LocalLog.Add($"Probe failed: {ex.Message}"); }
        PopulateFoundList();
        Render();
        CodeBox.Focus(FocusState.Programmatic);
    }

    /// <summary>
    /// Switches between the two digits the phone normally shows and the eight
    /// characters it falls back to when it could not announce itself at all.
    /// </summary>
    private void OnCodeModeClick(object sender, RoutedEventArgs e)
    {
        _longCode = !_longCode;
        CodeBox.Text = string.Empty;
        ApplyCodeMode();
        CodeBox.Focus(FocusState.Programmatic);
    }

    /// <summary>
    /// Shapes the box to the code it is asking for. The width of the box is
    /// itself an instruction — a nine-character field says "type nine
    /// characters" more loudly than any caption under it.
    /// </summary>
    private void ApplyCodeMode()
    {
        CodeBox.MaxLength = _longCode ? TypedCode.ExtendedLength + 1 : LanDiscovery.CodeLength;
        CodeBox.PlaceholderText = _longCode ? "XXXX-XXXX / XXXXX-XXXXX" : "00";
        CodeHintText.Text = Strings.Get(_longCode ? "CodeHintLong" : "CodeHint");
        CodeHintText.Foreground = ThemeBrush("LabelTertiary");
        CodeModeLink.Content = Strings.Get(_longCode ? "CodeUseShort" : "CodeUseLong");
        CodeConnectButton.IsEnabled = false;
        FoundPanel.Visibility = Show(!_longCode && FoundList.Children.Count > 0);
    }

    /// <summary>
    /// Validates as the user types and connects the moment the code resolves to
    /// exactly one phone — making someone finish typing, read the button, aim
    /// at it and click was a step the app could simply take itself.
    /// </summary>
    private void OnCodeChanged(object sender, TextChangedEventArgs e) => EvaluateCode(mayConnect: true);

    private void EvaluateCode(bool mayConnect)
    {
        if (_longCode) { EvaluateLongCode(mayConnect); return; }

        var typed = new string((CodeBox.Text ?? string.Empty).Where(ch => !char.IsWhiteSpace(ch)).ToArray());

        if (typed.Length == 0)
        {
            CodeHintText.Text = Strings.Get("CodeHint");
            CodeHintText.Foreground = ThemeBrush("LabelTertiary");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        // Named separately from "that code is wrong": the phone shows digits, so
        // a letter here means the user is reading the wrong thing off the
        // screen, and saying which thing is the useful half of the message.
        if (!typed.All(char.IsAsciiDigit))
        {
            CodeHintText.Text = Strings.Get("CodeDigitsOnly");
            CodeHintText.Foreground = ThemeBrush("WarningBrush");
            CodeConnectButton.IsEnabled = false;
            Motion.Reject(CodeBox);
            return;
        }

        // Codes start at 10 precisely so there is no "did I need the leading
        // zero" moment; a typed zero is someone who has misread the screen.
        if (typed[0] == '0')
        {
            CodeHintText.Text = Strings.Get("CodeNoLeadingZero");
            CodeHintText.Foreground = ThemeBrush("WarningBrush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        if (typed.Length < LanDiscovery.CodeLength)
        {
            CodeHintText.Text = Strings.Get("CodeHintShort");
            CodeHintText.Foreground = ThemeBrush("LabelTertiary");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        var digits = LanDiscovery.NormalizeCode(typed);
        if (digits is null)
        {
            CodeHintText.Text = Strings.Get("CodeDigitsOnly");
            CodeHintText.Foreground = ThemeBrush("WarningBrush");
            CodeConnectButton.IsEnabled = false;
            return;
        }
        OnShortCodeTyped(digits, mayConnect);
    }

    /// <summary>
    /// Two digits were typed. Unlike the long code there is nothing to decode —
    /// the answer is whichever phone on this network is announcing that number,
    /// so the failure modes are "nobody yet" and "more than one" rather than
    /// "malformed".
    /// </summary>
    private void OnShortCodeTyped(string digits, bool mayConnect)
    {
        var matches = _discovery.MatchPhones(digits);
        switch (matches.Count)
        {
            case 0:
                // Not an error, and it must not read as one: the phone's next
                // beacon is at most a second away, and this same check runs
                // again the moment it lands. Saying "no phone has that code"
                // in red to someone whose phone is about to appear is how a
                // working setup gets abandoned.
                CodeHintText.Text = Strings.Get("CodeLooking");
                CodeHintText.Foreground = ThemeBrush("LabelTertiary");
                CodeConnectButton.IsEnabled = false;
                return;
            case 1:
                CodeHintText.Text = matches[0].Name is { Length: > 0 } name
                    ? string.Format(Strings.Get("CodeFoundNamed"), name)
                    : Strings.Get("CodeReady");
                CodeHintText.Foreground = ThemeBrush("AccentBrush");
                CodeConnectButton.IsEnabled = true;
                if (mayConnect) _ = ConnectToAsync(matches[0]);
                return;
            default:
                // Rare, and the only honest thing to do is ask. Picking the
                // first would connect someone to a stranger's phone without
                // ever telling them there was a choice.
                CodeHintText.Text = string.Format(
                    Strings.Get("CodeAmbiguous"),
                    string.Join(", ", matches.Select(m => m.Name ?? m.Host)));
                CodeHintText.Foreground = ThemeBrush("WarningBrush");
                CodeConnectButton.IsEnabled = false;
                return;
        }
    }

    /// <summary>
    /// The eight-character fallback. Unchanged in substance: it carries the
    /// address itself, so it can be judged without the network's help.
    /// </summary>
    private void EvaluateLongCode(bool mayConnect)
    {
        var clean = TypedCode.Normalize(CodeBox.Text);

        if (clean.Length == 0)
        {
            CodeHintText.Text = Strings.Get("CodeHintLong");
            CodeHintText.Foreground = ThemeBrush("LabelTertiary");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        // Reject characters the alphabet does not contain before blaming the
        // checksum: "that isn't one of the letters on your phone" is a more
        // useful thing to be told than "invalid".
        if (clean.Any(c => !TypedCode.Alphabet.Contains(c)))
        {
            CodeHintText.Text = Strings.Get("CodeBadChars");
            CodeHintText.Foreground = ThemeBrush("WarningBrush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        if (clean.Length < TypedCode.Length)
        {
            CodeHintText.Text = string.Format(
                Strings.Get("CodeIncomplete"), TypedCode.Length - clean.Length);
            CodeHintText.Foreground = ThemeBrush("LabelTertiary");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        var decoded = TypedCode.Decode(clean);
        if (clean.Length == TypedCode.Length)
        {
            if (decoded is null)
            {
                // Could be the first 8 chars of a 10-char RFC1918 code; let them keep typing.
                CodeHintText.Text = Strings.Get("CodeHintLongContinue");
                CodeHintText.Foreground = ThemeBrush("LabelTertiary");
                CodeConnectButton.IsEnabled = false;
                return;
            }
        }
        else if (clean.Length < TypedCode.ExtendedLength)
        {
            CodeHintText.Text = string.Format(
                Strings.Get("CodeIncomplete"), TypedCode.ExtendedLength - clean.Length);
            CodeHintText.Foreground = ThemeBrush("LabelTertiary");
            CodeConnectButton.IsEnabled = false;
            return;
        }
        else if (decoded is null)
        {
            CodeHintText.Text = Strings.Get("CodeChecksum");
            CodeHintText.Foreground = ThemeBrush("DangerBrush");
            CodeConnectButton.IsEnabled = false;
            Motion.Reject(CodeBox);
            return;
        }

        CodeHintText.Text = Strings.Get("CodeReady");
        CodeHintText.Foreground = ThemeBrush("AccentBrush");
        CodeConnectButton.IsEnabled = true;
        if (mayConnect) OnCodeConnectClick(this, new RoutedEventArgs());
    }

    /// <summary>
    /// Rebuilds the list of phones announcing themselves right now. Each row is
    /// the device's name and the code it is showing, so the two screens can be
    /// checked against one another — and clicking one skips typing entirely.
    /// </summary>
    private void PopulateFoundList()
    {
        Fill(FoundList, _discovery.Devices);
        FoundHeader.Text = Strings.Get("CodeNearby");
        FoundPanel.Visibility = Show(!_longCode && FoundList.Children.Count > 0);
    }

    /// <summary>
    /// The same phones, on the screen people actually land on.
    ///
    /// Discovery has been running since the window opened, so by the time anyone
    /// reads the idle text the app usually already knows which phone is sharing
    /// and what code it shows. Asking them to read those two digits off the
    /// phone and type them back is asking them to relay information the app has
    /// in hand. When the list is not empty, one click is the entire pairing.
    /// </summary>
    private void PopulateIdleList()
    {
        // Only phones a code can actually pair with. One that could not bind its
        // pairing port is real and worth showing in the code box -- where the
        // error explains itself -- but offering it as a one-click row here would
        // promise something that cannot happen.
        var devices = _discovery.Devices.Where(d => d.CanPairByCode).ToList();
        Fill(IdleFoundList, devices, accentSingle: true);
        IdleFoundHeader.Text = Strings.Get("IdleNearby");
        IdleFoundPanel.Visibility = Show(devices.Count > 0);

        // "Open Relay on your phone and tap Start Sharing" above a list of
        // phones that are already sharing reads as a contradiction, and makes
        // someone wonder whether the app has noticed what it is showing them.
        IdleBody.Visibility = Show(devices.Count == 0);

        // And when it is empty, say which empty this is. The old text is right
        // for a phone that is not sharing yet and wrong for a PC that never
        // managed to listen, or that has not joined the phone's hotspot —
        // advice for a problem they do not have, which they will follow, watch
        // fail, and blame on the two apps not seeing each other.
        if (devices.Count == 0)
        {
            IdleBody.Text = Strings.Get(DiscoveryHealth.StringKey(
                DiscoveryHealth.Diagnose(_discoveryListening, DiscoveryHealth.OnANetwork)));
        }

        // Two accented buttons on one screen is no emphasis at all. When a
        // phone is offered, scanning becomes the alternative it actually is.
        if (Application.Current.Resources.TryGetValue(
                devices.Count > 0 ? "SecondaryButton" : "PrimaryButton", out var scanStyle) &&
            scanStyle is Style scan) ScanButton.Style = scan;
    }

    /// <param name="accentSingle">
    /// Give a lone phone the accent. On the idle screen one phone is genuinely
    /// "the one thing to do on this screen", and leaving it text-weight put the
    /// emphasis on Scan QR instead -- the slower path drawn as the obvious one.
    /// With several phones there is a choice to make, so none of them shouts.
    /// </param>
    private void Fill(Panel list, IReadOnlyList<LanDiscovery.Device> devices, bool accentSingle = false)
    {
        list.Children.Clear();
        foreach (var device in devices)
        {
            var button = new Button
            {
                // The code first, because that is the thing the eye is comparing
                // against the phone. Then the link, when the phone said one:
                // clicking this row commits to a path, and which path it is
                // belongs on the row rather than being discovered afterwards.
                Content = RowContent(device),
                Tag = device,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Left,
            };
            // Narrator reads one sentence rather than a run of padded fragments.
            AutomationProperties.SetName(button, RowLabel(device));
            // Never QuietButton: that style has no fill by design, so a row
            // drawn with it reads as a caption rather than something to click.
            var wanted = accentSingle && devices.Count == 1 ? "PrimaryButton" : "SecondaryButton";
            if (Application.Current.Resources.TryGetValue(wanted, out var style) &&
                style is Style resolved) button.Style = resolved;
            button.Click += OnFoundPhoneClick;
            list.Children.Add(button);
        }
    }

    /// <summary>
    /// One row: the code, the phone, and how it is reachable.
    ///
    /// <see cref="LanDiscovery.Devices"/> has already collapsed a phone's paths
    /// to the one it would take, so the link named here is the link a click will
    /// actually use.
    /// </summary>
    /// <summary>
    /// The row as separate runs rather than one string padded with spaces.
    /// Joined, a Latin code, a Latin model name and a Persian link word were
    /// one bidi paragraph whose order depended on the UI language; apart, each
    /// keeps its own direction and the panel's flow lays them out (P-31).
    /// </summary>
    private static UIElement RowContent(LanDiscovery.Device device)
    {
        var who = device.Name is { Length: > 0 } name ? name : device.Host;
        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12 };
        row.Children.Add(new TextBlock
        {
            Text = device.Code,
            FlowDirection = FlowDirection.LeftToRight,
            FontFamily = new Microsoft.UI.Xaml.Media.FontFamily("Cascadia Mono, Consolas"),
        });
        row.Children.Add(new TextBlock { Text = who, TextTrimming = TextTrimming.CharacterEllipsis });
        if (device.LinkStringKey is { } key)
        {
            row.Children.Add(new TextBlock { Text = Strings.Get(key), Opacity = 0.72 });
        }
        if (device.RepliesBlocked)
        {
            row.Children.Add(new TextBlock { Text = Strings.Get("PhoneCannotAnswer"), Opacity = 0.72 });
        }
        return row;
    }

    private static string RowLabel(LanDiscovery.Device device)
    {
        var who = device.Name is { Length: > 0 } name ? name : device.Host;
        var label = device.LinkStringKey is { } key
            ? $"{device.Code}   {who}   ·   {Strings.Get(key)}"
            : $"{device.Code}   {who}";
        // Marked before it is clicked, not only after. The phone is genuinely
        // there and genuinely reachable — it is the reply that is not getting
        // back — so it stays in the list and stays clickable; it just stops
        // being the obvious thing to try when another phone is listed beside it.
        return device.RepliesBlocked ? $"{label}   ·   {Strings.Get("PhoneCannotAnswer")}" : label;
    }

    private void OnFoundPhoneClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: LanDiscovery.Device device }) _ = ConnectToAsync(device);
    }

    /// <summary>The phones already offered help, by code, so each is asked once per sharing session.</summary>
    private readonly HashSet<string> _helpOffered = [];

    /// <summary>
    /// A phone says that its VPN blocks this PC, and it is on the cable: have its helper
    /// started before anybody presses Connect (ADR-0017). Only while the window is open,
    /// and never by starting an adb server, because a beacon is no reason to. On a timer:
    /// a cable going in, or a VPN coming up, changes nothing in the list of phones.
    /// </summary>
    private async void HelpBlockedPhone()
    {
        if (!_shown || _connecting || _controller.StateName != "Idle") return;
        if (_discovery.Devices.FirstOrDefault(d => d.RepliesBlocked && d.Name is { Length: > 0 } && !_helpOffered.Contains(d.Code)) is not { } phone) return;
        _helpOffered.Add(phone.Code); // first: asking can take the person a minute
        try
        {
            if (!await _controller.HelpBlockedPhoneAsync(phone.Name!, phone.Host)) _helpOffered.Remove(phone.Code);
        }
        catch (Exception ex)
        {
            LocalLog.Add($"The phone's helper could not be started: {ex.Message}");
        }
    }

    private void OnDevicesChanged()
    {
        // Before the panel checks below: while connected the visible panel is
        // neither of them, and following the phone matters most exactly then.
        FollowIfMoved();

        if (ReferenceEquals(_visiblePanel, IdlePanel))
        {
            PopulateIdleList();
            ResizeToContent();
            return;
        }
        if (!ReferenceEquals(_visiblePanel, CodePanel)) return;
        PopulateFoundList();
        EvaluateCode(mayConnect: true);
        // A row appearing or leaving changes how tall the panel is, and the
        // window does not resize itself.
        ResizeToContent();
    }
}
