using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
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
        try { _discovery.SetProbing(_shown || _controller.StateName is "Connected" or "Preparing"); }
        catch (Exception ex) { LocalLog.Add($"Probe failed: {ex.Message}"); }
    }

    private async void OnScanClick(object sender, RoutedEventArgs e)
    {
        _localError = null;
        _mode = InputMode.Scanning;
        Render();
        var scanner = _scanner = new CameraQrScanner();
        scanner.PreviewFrame += OnPreviewFrame;
        scanner.Decoded += OnQrDecoded;
        try
        {
            await scanner.StartAsync();
        }
        catch (Exception)
        {
            // Stopped while it was starting, by Cancel or Settings: nobody denied anything.
            if (!ReferenceEquals(_scanner, scanner)) return;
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
        CodeBox.PlaceholderText = _longCode ? "XXXX-XXXX" : "00";
        CodeHintText.Text = Strings.Get(_longCode ? "CodeHintLong" : "CodeHint");
        CodeHintText.Foreground = ThemeBrush("Ink2Brush");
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

        var typed = new string(Digits.Latin(CodeBox.Text).Where(ch => !char.IsWhiteSpace(ch)).ToArray());

        if (typed.Length == 0)
        {
            CodeHintText.Text = Strings.Get("CodeHint");
            CodeHintText.Foreground = ThemeBrush("Ink2Brush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        // Named separately from "that code is wrong": the phone shows digits, so
        // a letter here means the user is reading the wrong thing off the
        // screen, and saying which thing is the useful half of the message.
        if (!typed.All(char.IsAsciiDigit))
        {
            CodeHintText.Text = Strings.Get("CodeDigitsOnly");
            CodeHintText.Foreground = ThemeBrush("WarnBrush");
            CodeConnectButton.IsEnabled = false;
            Motion.Reject(CodeBox);
            return;
        }

        // Codes start at 10 precisely so there is no "did I need the leading
        // zero" moment; a typed zero is someone who has misread the screen.
        if (typed[0] == '0')
        {
            CodeHintText.Text = Strings.Get("CodeNoLeadingZero");
            CodeHintText.Foreground = ThemeBrush("WarnBrush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        if (typed.Length < LanDiscovery.CodeLength)
        {
            CodeHintText.Text = Strings.Get("CodeHintShort");
            CodeHintText.Foreground = ThemeBrush("Ink2Brush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        var digits = LanDiscovery.NormalizeCode(typed);
        if (digits is null)
        {
            CodeHintText.Text = Strings.Get("CodeDigitsOnly");
            CodeHintText.Foreground = ThemeBrush("WarnBrush");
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
                CodeHintText.Foreground = ThemeBrush("Ink2Brush");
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
                CodeHintText.Foreground = ThemeBrush("WarnBrush");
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
        var clean = TypedCode.Normalize(Digits.Latin(CodeBox.Text));

        if (clean.Length == 0)
        {
            CodeHintText.Text = Strings.Get("CodeHintLong");
            CodeHintText.Foreground = ThemeBrush("Ink2Brush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        // Reject characters the alphabet does not contain before blaming the
        // checksum: "that isn't one of the letters on your phone" is a more
        // useful thing to be told than "invalid".
        if (clean.Any(c => !TypedCode.Alphabet.Contains(c)))
        {
            CodeHintText.Text = Strings.Get("CodeBadChars");
            CodeHintText.Foreground = ThemeBrush("WarnBrush");
            CodeConnectButton.IsEnabled = false;
            return;
        }

        if (clean.Length < TypedCode.Length)
        {
            CodeHintText.Text = string.Format(
                Strings.Get("CodeIncomplete"), Strings.Number($"{TypedCode.Length - clean.Length}"));
            CodeHintText.Foreground = ThemeBrush("Ink2Brush");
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
                CodeHintText.Foreground = ThemeBrush("Ink2Brush");
                CodeConnectButton.IsEnabled = false;
                return;
            }
        }
        else if (clean.Length < TypedCode.ExtendedLength)
        {
            CodeHintText.Text = string.Format(
                Strings.Get("CodeIncomplete"), Strings.Number($"{TypedCode.ExtendedLength - clean.Length}"));
            CodeHintText.Foreground = ThemeBrush("Ink2Brush");
            CodeConnectButton.IsEnabled = false;
            return;
        }
        else if (decoded is null)
        {
            CodeHintText.Text = Strings.Get("CodeChecksum");
            CodeHintText.Foreground = ThemeBrush("BadBrush");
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
        // One that can answer is enough: then that is the one to click.
        var blocked = devices.Count > 0 && devices.All(d => d.RepliesBlocked);
        Fill(IdleFoundList, devices, accentSingle: !blocked);
        IdleFoundList.Visibility = Show(devices.Count > 0);

        // "Open Relay on your phone and tap Start Sharing" above a list of
        // phones that are already sharing reads as a contradiction, and makes
        // someone wonder whether the app has noticed what it is showing them.
        IdleHeadline.Text = Strings.Get(
            devices.Count == 0 ? "IdleHeadline"
            : blocked ? "IdleBlocked"
            : devices.Count == 1 ? "IdleNearby" : "IdleNearbyMany");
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

        // One next step: the way past the VPN, the phone, or the camera. When a
        // phone is offered, scanning becomes the alternative it actually is.
        IdleHelpButton.Visibility = Show(blocked);
        ScanButton.Visibility = Show(devices.Count == 0);
        ScanRow.Visibility = ScanRule.Visibility = Show(devices.Count > 0);
    }

    /// <param name="accentSingle">
    /// Give a lone phone the accent. On the idle screen one phone is genuinely
    /// "the one thing to do on this screen", and leaving it text-weight put the
    /// emphasis on Scan QR instead -- the slower path drawn as the obvious one.
    /// With several phones there is a choice to make, so none of them shouts.
    /// </param>
    private void Fill(Panel list, IReadOnlyList<LanDiscovery.Device> devices, bool accentSingle = false)
    {
        // A beacon comes every second. Rows built again each time would take the
        // focus of whoever is on one, and the press of whoever is clicking one.
        var now = string.Join('\n', devices.Select(d => $"{RowName(d)}|{d.Host}|{d.PairingPort}|{accentSingle}"));
        if (list.Tag as string == now) return;
        list.Tag = now;

        var focused = list.XamlRoot is null ? null : FocusManager.GetFocusedElement(list.XamlRoot) as Button;
        var focusedCode = focused is not null && list.Children.Contains(focused)
            ? (focused.Tag as LanDiscovery.Device)?.Code : null;
        list.Children.Clear();
        foreach (var device in devices)
        {
            var filled = accentSingle && devices.Count == 1;
            var button = new Button
            {
                Content = PhoneRow(device, ThemeBrush(filled ? "AccentInkBrush" : "InkBrush")),
                Tag = device,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                MinHeight = 56,
                // Never quiet: that style has no fill by design, so a row drawn
                // with it reads as a caption rather than something to click.
                Style = (Style)Application.Current.Resources[filled ? "FilledButton" : "OutlinedButton"],
            };
            button.ContentTemplate = null; // the style's is for words alone
            // Narrator reads one sentence rather than a run of fragments.
            AutomationProperties.SetName(button, RowName(device));
            button.Click += OnFoundPhoneClick;
            list.Children.Add(button);
            if (device.Code == focusedCode) button.Focus(FocusState.Programmatic);
        }
        Typeset(list);
    }

    /// <summary>
    /// The phone at the start and its two digits at the end, to be checked against the phone's own
    /// screen. How it is reached is on the row, because a click commits to that path:
    /// <see cref="LanDiscovery.Devices"/> has already collapsed a phone's paths to the one it takes.
    /// </summary>
    private static Grid PhoneRow(LanDiscovery.Device device, Brush ink)
    {
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        var name = Text("NameText", Who(device));
        name.Foreground = ink;
        name.MaxLines = 2;
        name.TextTrimming = TextTrimming.CharacterEllipsis;
        words.Children.Add(name);
        if (About(device) is { Length: > 0 } about)
        {
            var line = Text("SmallText", about);
            line.Foreground = ink;
            words.Children.Add(line);
        }
        var code = Text("TitleText", device.Code);
        code.Foreground = ink;
        code.FlowDirection = FlowDirection.LeftToRight;
        code.VerticalAlignment = VerticalAlignment.Center;
        return Sides(words, code);
    }

    private static string Who(LanDiscovery.Device device) =>
        device.Name is { Length: > 0 } name ? name : device.Host;

    /// <summary>
    /// The link, and that the phone cannot answer. Marked before it is clicked, not only after: the
    /// phone is there and reachable, it is the reply that is not getting back, so it stays in the
    /// list and stays clickable.
    /// </summary>
    private static string About(LanDiscovery.Device device) => string.Join(" · ", new[]
    {
        device.LinkStringKey is { } key ? Strings.Get(key) : null,
        device.RepliesBlocked ? Strings.Get("PhoneCannotAnswer") : null,
    }.Where(part => part is not null));

    private static string RowName(LanDiscovery.Device device)
    {
        var name = Strings.Format("PhoneRowName", Who(device), device.Code);
        return About(device) is { Length: > 0 } about ? $"{name}, {about}" : name;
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

    /// <summary>How many looks in a row found the phone silent and saying that its VPN is why.</summary>
    private int _blockedLooks;

    /// <summary>
    /// The phone does not answer, and says over the network that its VPN keeps this PC out: another VPN
    /// was turned on there. Waiting a minute and a half for it would only hide the reason. A phone
    /// that calls its helper does not say so, and with the kill switch on nothing may be ended.
    /// </summary>
    private async void EndBlockedSession()
    {
        var blocked = _controller.StateName == "Connected" && _controller.Reconnecting && _pairedCode is { } code &&
            _controller.Payload?.Transport != QrPayload.TransportAdb && !KillSwitch.IsEnabled() &&
            _discovery.Devices.Any(d => d.Code == code && d.RepliesBlocked && DateTimeOffset.UtcNow - d.Seen < LanDiscovery.Stale);
        _blockedLooks = blocked ? _blockedLooks + 1 : 0;
        if (_blockedLooks < 2) return;
        _blockedLooks = 0;
        LocalLog.Add("The phone says that its VPN keeps this PC out; the connection is over");
        await _controller.DisconnectAsync();
        if (_controller.StateName == "Idle") ShowLocalError("ERR_PHONE_REPLIES_BLOCKED");
    }

    private void OnDevicesChanged()
    {
        // Before the panel checks below: while connected the visible panel is
        // neither of them, and following the phone matters most exactly then.
        FollowIfMoved();

        ShowSpan();
        if (ReferenceEquals(_visiblePanel, IdlePanel)) PopulateIdleList();
        if (!ReferenceEquals(_visiblePanel, CodePanel)) return;
        PopulateFoundList();
        // Not from behind a page of Settings: nobody would see why it connected.
        EvaluateCode(mayConnect: _page is null);
    }
}
