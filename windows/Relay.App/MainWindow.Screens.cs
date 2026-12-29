#if RELAY_SCREENS
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Relay.App.Services;
using Relay.Core;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace Relay.App;

/// <summary>
/// Puts the window into each of its states, photographs it on the real screen, and measures what a
/// picture does not show. CI builds this into a copy of its own (.github/scripts/windows-screens.ps1);
/// no release has it. The states are set and not reached: no phone answers and nothing connects.
/// </summary>
public sealed partial class MainWindow
{
    private string _shots = "";
    private readonly List<string> _report = [];
    private bool _short;

    [DllImport("user32.dll")] private static extern IntPtr GetDC(IntPtr hWnd);
    [DllImport("gdi32.dll")] private static extern IntPtr CreateCompatibleDC(IntPtr hdc);
    [DllImport("gdi32.dll")] private static extern IntPtr CreateCompatibleBitmap(IntPtr hdc, int w, int h);
    [DllImport("gdi32.dll")] private static extern IntPtr SelectObject(IntPtr hdc, IntPtr o);
    [DllImport("gdi32.dll")] private static extern bool BitBlt(IntPtr to, int x, int y, int w, int h, IntPtr from, int sx, int sy, uint op);
    [DllImport("gdi32.dll")] private static extern int GetDIBits(IntPtr hdc, IntPtr bitmap, uint start, uint lines, byte[] bits, int[] info, uint usage);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(IntPtr o);
    [DllImport("gdi32.dll")] private static extern bool DeleteDC(IntPtr hdc);

    public async Task TakeScreens(string folder)
    {
        _shots = folder;
        Directory.CreateDirectory(folder);
        try
        {
            _helpTimer.Stop();
            _shownAtTick = long.MaxValue; // never put away for losing the focus
            await Task.Delay(1500);
            foreach (var language in new[] { "en", "fa" })
            {
                LanguageChoice.Set(language);
                Strings.Reload();
                await Task.Delay(400);
                Expect(Strings.IsPersian == (language == "fa"), "the language did not change");
                await Home();
                await Pages();
                await TheLanguageChangesUnderAConnection(language == "en" ? "fa" : "en");
            }
            CheckTypeface();
            await SettingsAreStored();
        }
        catch (Exception ex)
        {
            Expect(false, ex.ToString());
        }
        LanguageChoice.Set(null);
        File.WriteAllLines(Path.Combine(folder, "report.txt"), _report.Append($"done, {_report.Count(l => l.StartsWith("FAIL"))} failed"));
        Environment.Exit(_report.Any(l => l.StartsWith("FAIL")) ? 1 : 0);
    }

    // ===== The states =====

    private static readonly QrPayload Pixel = new()
    {
        V = QrPayloadCodec.SupportedVersion, Mode = QrPayload.ModeWireguard, Host = "192.168.43.1", Port = 51822, Name = "Pixel 8",
        Wg = new WgParams
        {
            ServerPublicKey = "", ClientPrivateKey = "", AllowedIps = "0.0.0.0/0", EndpointPort = 51822, Dns = "1.1.1.1",
            ClientIpv6 = "fd00::2/128", DohUrl = "https://dns.example/dns-query",
        },
    };

    private static LanDiscovery.Device Phone(string name, string code, bool blocked = false, string link = "hotspot") =>
        new(code, QrPayload.ModeWireguard, "192.168.43." + code, 51820, name, DateTimeOffset.MaxValue, 47655, link, blocked ? LanDiscovery.BlockedReplies : null);

    private async Task Home()
    {
        await Shot("none");
        await Shot("found", phones: [Phone("Pixel 8", "42")]);
        await Shot("many", phones: [Phone("Pixel 8", "42"), Phone("Galaxy S24 Ultra of the living room", "17", blocked: true), Phone("Redmi Note 13", "58", link: "wifi")]);
        await Shot("blocked", phones: [Phone("Pixel 8", "42", blocked: true)]);
        Expect(IdleHelpButton.Visibility == Visibility.Visible && IdleHeadline.Text == Strings.Get("IdleBlocked"), "a phone that cannot answer is shown as ready");
        await Shot("scan", () => _mode = InputMode.Scanning);
        await Shot("code", () => { OnEnterCodeClick(this, new RoutedEventArgs()); CodeBox.Text = "0"; });
        await Shot("code-list", () => OnEnterCodeClick(this, new RoutedEventArgs()), [Phone("Pixel 8", "42"), Phone("Redmi Note 13", "58")]);
        await Shot("code-long", () => { OnEnterCodeClick(this, new RoutedEventArgs()); OnCodeModeClick(this, new RoutedEventArgs()); CodeBox.Text = "ABCD"; });
        await Shot("busy", state: "Preparing");
        await Shot("busy-phone", () => { _mode = InputMode.Pairing; _busy = ("BusyPairing", "BusyPairingDetail"); });
        await Shot("connected-first", state: "Connected", payload: Pixel);
        await Shot("connected", Measured, state: "Connected", payload: Pixel);
        await Shot("connected-long-name", Measured, state: "Connected", payload: Pixel with { Name = "Galaxy S24 Ultra of the living room", Transport = QrPayload.TransportAdb });
        await Shot("reconnecting", () => { Set("Reconnecting", true); Measured(); }, state: "Connected", payload: Pixel);
        await Shot("connected-short", Measured, state: "Connected", payload: Pixel, small: true);
        await Shot("error-blocked", () => { _localError = "ERR_PHONE_REPLIES_BLOCKED"; _cableError = "ERR_USB_NO_PHONE"; });
        await Shot("error-no-adb", () => _localError = "ERR_USB_NO_ADB");
        await Shot("error-seen", () => _localError = "ERR_PHONE_SEEN_NOT_REACHED");
        await Shot("error-not-found", () => _localError = "ERR_CODE_NOT_FOUND");
        await Shot("error-lost", () => Set("ErrorCode", "ERR_CONNECTION_LOST"), state: "Error");
        await Shot("error-stopped", () => Set("ErrorCode", "ERR_PHONE_STOPPED"), state: "Error");
        await Shot("error-windows", () => Set("ErrorCode", "ERR_WG_ELEVATION_DECLINED"), state: "Error");
        await Shot("error-other", () => Set("ErrorCode", "ERR_SOMETHING_ELSE"), state: "Error");
    }

    private void Measured()
    {
        Render(); // starts the figures
        _statsTimer?.Stop();
        _latency = TimeSpan.FromMilliseconds(24);
        _pipeStatsStartedAt = DateTimeOffset.UtcNow - new TimeSpan(0, 42, 10);
        _reading = new TunnelStats.Reading(1_260_000_000, 84_000_000, 4_200_000, 312_400, TimeSpan.Zero, _latency);
        _readings = 2;
        ShowStats();
    }

    private async Task Pages()
    {
        Reset();
        Render();
        OnSettingsClick(this, new RoutedEventArgs());
        await PageShot("settings");
        foreach (var page in Enum.GetValues<Page>().Where(p => p != Page.Groups))
        {
            OpenPage(page);
            await PageShot($"settings-{page.ToString().ToLowerInvariant()}");
            Expect(_pageTitle is not null && ReferenceEquals(Focused, _pageTitle), $"{page}: the title does not have the focus");
            if (page == Page.Vpn)
            {
                var steps = PageHost.Children.OfType<Expander>().ToList();
                foreach (var i in new[] { 1, 2 })
                {
                    steps[i].IsExpanded = true;
                    await PageShot($"settings-vpn-{i + 1}");
                    Expect(steps.Count(s => s.IsExpanded) == 1, "more than one step is open");
                }
                // From an error it can be tried again, unless this PC has something to undo first.
                _lastAttempt = () => Task.CompletedTask;
                Set("StateName", "Error");
                foreach (var (code, may) in new[] { ("ERR_ROLLBACK_INCOMPLETE", false), ("ERR_CONNECTION_LOST", true) })
                {
                    Set("ErrorCode", code);
                    Render();
                    await Task.Delay(200);
                    var offered = Within<Button>(PageHost).Any(b => Equals(b.Content, Strings.Get("TryAgain")) && Seen(b));
                    Expect(offered == may && CanConnect == may, $"{code}: another try is {(offered ? "offered" : "not offered")}");
                }
                await PageShot("settings-vpn-again");
                _lastAttempt = null;
                Reset();
                Render();
            }
            if (page == Page.Check)
            {
                _lastAttempt = () => Task.CompletedTask;
                var fine = new ConnectionCheck.Readings { Connected = true, Internet = true, Exit = new("2001:db8:85a3:8d3:1319:8a2e:370:7348", "DE"), Names = true, Leaks = false };
                foreach (var (name, readings) in new (string, ConnectionCheck.Readings)[]
                {
                    ("good", fine), ("leak", fine with { Leaks = true, LeakProtection = false }), ("names", fine with { Names = false, OwnNameServer = true }),
                    ("udp", fine with { Exit = new("203.0.113.7", "DE"), UdpExit = "198.51.100.9" }), ("silent", new() { Connected = true, PhoneAnswers = false, Leaks = false }), ("no-internet", new() { Connected = true, PhoneAnswers = true, Leaks = false }),
                    ("blocked", new() { Network = true, PhoneSeen = true, PhoneBlocked = true }), ("no-network", new()),
                })
                {
                    ShowCheck(ConnectionCheck.Judge(readings), readings.Exit, readings.UdpExit);
                    await PageShot($"settings-check-{name}");
                    if (readings.Exit is not null)
                        Expect(Within<TextBlock>(_checkFound!).Any(t => t.Text == (Strings.IsPersian ? "آلمان" : "Germany")), $"{name}: the country is not in the app's language");
                    Expect(Within<Button>(_checkFound!).Any() == (ConnectionCheck.Judge(readings).Fix != ConnectionCheck.Fix.None), $"{name}: what can be done about it is not offered");
                }
                _lastAttempt = null;
            }
            if (page == Page.Privacy)
            {
                LeakProtection.Set(false);
                RebuildPage(page);
                await PageShot("settings-privacy-off");
                Expect(!Within<ToggleSwitch>(PageHost).ElementAt(2).IsEnabled, "a switch that does nothing can be switched");
                await SwitchKeepsItsOutline(Within<ToggleSwitch>(PageHost).ElementAt(2), "Disabled", "EdgeBrush");
                await SwitchKeepsItsOutline(Within<ToggleSwitch>(PageHost).First(), "PointerOver", "Ink2Brush");
                LeakProtection.Set(true);
                KillSwitch.Set(true);
                RebuildPage(page);
                await PageShot("settings-privacy-changed");
                KillSwitch.Set(false);
                _short = true;
                RebuildPage(page);
                await PageShot("settings-privacy-short");
                _short = false;
                Scroller.ChangeView(null, 0, null, true);
                Within<Button>(PageHost).Last().StartBringIntoView();
                await Task.Delay(500);
                new ButtonAutomationPeer(Within<Button>(PageHost).Last()).Invoke();
                await Task.Delay(700);
                Photograph("settings-privacy-ask");
                foreach (var popup in VisualTreeHelper.GetOpenPopupsForXamlRoot(Root.XamlRoot)) popup.IsOpen = false;
                await Task.Delay(300);
            }
            if (page == Page.Expert)
            {
                var boxes = Within<TextBox>(PageHost).ToList();
                boxes[0].Text = "203.0.113.0/24";
                boxes[1].Text = "1.1.1";
                await Task.Delay(300);
                await PageShot("settings-expert-typed");
            }
            GoBack();
            await Task.Delay(500);
            Expect(Focused is Button { Tag: Page tag } && tag == page, $"{page}: Back does not return to its row");
        }
        GoBack();
        await Task.Delay(500);
        Expect(_page is null && ReferenceEquals(Focused, SettingsButton), "Back from Settings does not return to the gear");
    }

    // ===== What a picture does not show =====

    private async Task SwitchKeepsItsOutline(ToggleSwitch toggle, string state, string brush)
    {
        VisualStateManager.GoToState(toggle, state, true);
        await Task.Delay(400);
        var line = Within<Microsoft.UI.Xaml.Shapes.Rectangle>(toggle).First(r => r.Name == "OuterBorder").Stroke as SolidColorBrush;
        Expect(line?.Color == ((SolidColorBrush)ThemeBrush(brush)).Color, $"{state}: the outline of a switch is {line?.Color}");
    }

    private async Task TheLanguageChangesUnderAConnection(string other)
    {
        Reset();
        Set("StateName", "Connected");
        Set("Payload", Pixel);
        Measured();
        var before = ConnectedText.Text;
        OpenPage(Page.General);
        await Task.Delay(300);
        var first = LanguageChoice.Get();
        Within<ComboBox>(PageHost).First().SelectedIndex = other == "en" ? 1 : 2;
        await Task.Delay(600);
        Expect(LanguageChoice.Get() == other && Strings.IsPersian == (other == "fa"), "the box does not change the language");
        Expect(_controller.StateName == "Connected" && ReferenceEquals(_controller.Payload, Pixel), "changing the language touched the connection");
        Expect(Focused is ComboBox, "changing the language loses the focus");
        Expect(_page == Page.General && _pageTitle!.Text == Strings.Get("SettingsGeneral"), "the page is not in the new language");
        Expect(Root.FlowDirection == (other == "fa" ? FlowDirection.RightToLeft : FlowDirection.LeftToRight), "the direction did not change");
        GoBack();
        await Task.Delay(500);
        Photograph($"connected-now-{other}");
        Expect(ConnectedText.Text != before && StatusChipText.Text == Strings.Get("StatusConnected"), "home is not in the new language");
        LanguageChoice.Set(first);
        Strings.Reload();
        await Task.Delay(300);
        Reset();
        Render();
    }

    /// <summary>A font that is not found falls back without a word, and Persian in another face looks nearly right.</summary>
    private void CheckTypeface()
    {
        double Width(string face, Windows.UI.Text.FontWeight weight)
        {
            var text = new TextBlock { Text = "این رایانه از راه گوشی شما آنلاین است.", FontSize = 40, FontFamily = new FontFamily(face), FontWeight = weight };
            text.Measure(new Windows.Foundation.Size(4000, 4000));
            return text.DesiredSize.Width;
        }
        var (normal, bold) = (Microsoft.UI.Text.FontWeights.Normal, Microsoft.UI.Text.FontWeights.SemiBold);
        var (ours, none) = (Width(PersianFace.Source, normal), Width("ms-appx:///Assets/Fonts/none.ttf#None, Segoe UI Variable, Segoe UI", normal));
        _report.Add($"typeface: Estedad {ours:F1}, semibold {Width(PersianFace.Source, bold):F1}, fallback {none:F1}");
        Expect(Math.Abs(ours - none) > 1, "Estedad is not loaded");
        Expect(Math.Abs(ours - Width(PersianFace.Source, bold)) > 1, "Estedad has no semibold");
    }

    private async Task SettingsAreStored()
    {
        // As an earlier Relay left them, with one value that no page shows.
        LeakExclusions.Save(new LeakExclusions { StrictLeakBlock = false, BlockLan = true, ExcludeCidrs = ["203.0.113.0/24"] });
        ClientPreferences.Save(new ClientPreferences { EnableIpv6Tunnel = false, CustomDnsOverride = "9.9.9.9" });
        KillSwitch.Set(true);
        foreach (var page in new[] { Page.General, Page.Connection, Page.Privacy, Page.Expert })
        {
            OpenPage(page);
            await Task.Delay(200);
            foreach (var i in Enumerable.Range(0, Within<ToggleSwitch>(PageHost).Count()))
            {
                // Twice, so that everything is again as it was.
                foreach (var _ in new[] { 1, 2 })
                {
                    var toggle = Within<ToggleSwitch>(PageHost).ElementAt(i);
                    if (!toggle.IsEnabled) continue;
                    var wanted = !toggle.IsOn;
                    toggle.IsOn = wanted;
                    await Task.Delay(100);
                    RebuildPage(page);
                    await Task.Delay(100);
                    Expect(Within<ToggleSwitch>(PageHost).ElementAt(i).IsOn == wanted, $"{page}: switch {i} is not stored");
                }
            }
        }
        var kept = LeakExclusions.LoadOrDefault();
        Expect(!kept.StrictLeakBlock && kept.BlockLan && kept.ExcludeCidrs.SequenceEqual(["203.0.113.0/24"]), "saving one option lost another");
        Expect(!ClientPreferences.LoadOrDefault().EnableIpv6Tunnel && ClientPreferences.LoadOrDefault().CustomDnsOverride == "9.9.9.9", "saving IPv6 lost the lookup server");
        var boxes = Within<TextBox>(PageHost).ToList();
        Expect(boxes[0].Text == "203.0.113.0/24" && boxes[1].Text == "9.9.9.9", "the fields do not show what is stored");
        boxes[1].Text = "۸.۸.۸.۸"; // from a Persian keyboard
        await Task.Delay(200);
        new ButtonAutomationPeer(Within<Button>(PageHost).Last(b => Equals(b.Content, Strings.Get("SettingSave")))).Invoke();
        await Task.Delay(300);
        Expect(ClientPreferences.LoadOrDefault().CustomDnsOverride == "8.8.8.8", "a server typed in Persian digits is not stored");

        // Held by another program: nothing may be written over it.
        using (File.Open(ClientPreferences.DefaultPath, FileMode.Open, FileAccess.ReadWrite, FileShare.None))
        {
            Expect(!SavePreferences(now => now with { EnableIpv6Tunnel = true }), "a file that cannot be read was saved over");
        }
        Expect(ClientPreferences.LoadOrDefault().CustomDnsOverride == "8.8.8.8", "a save that was refused changed the file");

        Press(PageHost, "SettingReset");
        await Task.Delay(300);
        Expect(LeakExclusions.LoadOrDefault().ExcludeCidrs.Count == 0, "Reset of the addresses does not reset them");
        await ResetPage();
        Expect(ClientPreferences.LoadOrDefault() is { EnableIpv6Tunnel: true, CustomDnsOverride: null }, "Reset this page leaves Expert as it was");
        OpenPage(Page.Privacy);
        await Task.Delay(200);
        await ResetPage();
        kept = LeakExclusions.LoadOrDefault();
        Expect(!kept.BlockLan && !KillSwitch.IsEnabled() && LeakProtection.IsEnabled(), "Reset this page leaves Privacy as it was");
        Expect(!kept.StrictLeakBlock, "Reset this page changed what no page shows");

        OpenPage(Page.General);
        await Task.Delay(200);
        Press(PageHost, "SettingReset");
        await Task.Delay(500);
        Expect(LanguageChoice.Get() is null, "Reset of the language does not reset it");
        HideToTray();
        ShowNearTray();
        await Task.Delay(500);
        Expect(_page is null, "opened again, the window is still on a page of Settings");
    }

    private async Task ResetPage()
    {
        Press(PageHost, "SettingResetPage");
        await Task.Delay(500);
        Press(VisualTreeHelper.GetOpenPopupsForXamlRoot(Root.XamlRoot).First().Child, "SettingReset");
        await Task.Delay(500);
        Expect(Focused is Button b && Equals(b.Content, Strings.Get("SettingResetPage")), "Reset this page loses the focus");
    }

    /// <summary>The first button that is seen with these words.</summary>
    private static void Press(DependencyObject root, string key)
    {
        var button = Within<Button>(root).First(b => Equals(b.Content, Strings.Get(key)) && b.IsEnabled && Seen(b));
        new ButtonAutomationPeer(button).Invoke();
    }

    // ===== The tools =====

    private object? Focused => FocusManager.GetFocusedElement(Root.XamlRoot);

    private void Expect(bool so, string otherwise)
    {
        if (!so) _report.Add($"FAIL {otherwise}");
    }

    private void Set(string property, object? value) => typeof(AppController).GetProperty(property)!.SetValue(_controller, value);

    private void Reset()
    {
        (_mode, _localError, _cableError) = (InputMode.None, null, null);
        Set("StateName", "Idle");
        Set("Payload", null);
        Set("ErrorCode", null);
        Set("Reconnecting", false);
        var devices = typeof(LanDiscovery).GetField("_devices", BindingFlags.NonPublic | BindingFlags.Instance)!.GetValue(_discovery)!;
        ((System.Collections.IDictionary)devices).Clear();
    }

    private async Task Shot(string name, Action? act = null, LanDiscovery.Device[]? phones = null, string state = "Idle", QrPayload? payload = null, bool small = false)
    {
        Reset();
        foreach (var phone in phones ?? []) _discovery.Observe(phone, DateTimeOffset.UtcNow.AddHours(1));
        Set("StateName", state);
        Set("Payload", payload);
        act?.Invoke();
        _short = small;
        Render();
        await PageShot(name);
        _short = false;
    }

    private async Task PageShot(string name)
    {
        if (_presenter is not null) _presenter.IsAlwaysOnTop = true;
        await Task.Delay(750);
        if (_short)
        {
            PositionWindow(420);
            await Task.Delay(300);
        }
        Photograph(name);
        Measure(name);
        if (Scroller.ScrollableHeight > 1)
        {
            Scroller.ChangeView(null, Scroller.ScrollableHeight, null, true);
            await Task.Delay(300);
            Photograph($"{name}-end");
            Scroller.ChangeView(null, 0, null, true);
        }
    }

    private void Measure(string name)
    {
        var at = $"{(Strings.IsPersian ? "fa" : "en")} {name}";
        _report.Add($"{at}: {Root.ActualWidth:F0}x{Root.ActualHeight:F0}, scrolls {Scroller.ScrollableHeight:F0}");
        Expect(Math.Abs(Root.ActualWidth - PopupWidth) < 1, $"{at}: the window is {Root.ActualWidth} wide");
        Expect(_short || Scroller.ScrollableHeight < 1 || Root.ActualHeight >= MaxPopupHeight - 1, $"{at}: scrolls, and the window could be taller");
        var wanted = Math.Clamp(Header.DesiredSize.Height + Screen.DesiredSize.Height + Footer.DesiredSize.Height, MinPopupHeight, MaxPopupHeight);
        Expect(_short || Root.ActualHeight - wanted < 2, $"{at}: {Root.ActualHeight - wanted:F0} of the window is empty");
        var area = Microsoft.UI.Windowing.DisplayArea.GetFromWindowId(AppWindow.Id, Microsoft.UI.Windowing.DisplayAreaFallback.Primary).WorkArea;
        Expect(AppWindow.Position.Y >= area.Y && AppWindow.Position.Y + AppWindow.Size.Height <= area.Y + area.Height, $"{at}: the window lies over the taskbar");
        if (ReferenceEquals(_visiblePanel, ConnectedPanel) && _page is null && Grid.GetRow(ConnectedText) == 0)
        {
            // The band is 23 wide at a height where the arc is a half circle of 122.
            var words = ConnectedText.TransformToVisual(BigSpan).TransformBounds(new Windows.Foundation.Rect(0, 0, ConnectedText.ActualWidth, ConnectedText.ActualHeight));
            _report.Add($"{at}: the words in the arc start at {words.Top:F0} and are {words.Width:F0} wide");
            Expect(words.Top > 40, $"{at}: the words reach the arc");
        }
        foreach (var text in Within<TextBlock>(Root).Where(Seen))
        {
            var box = text.TransformToVisual(Root).TransformBounds(new Windows.Foundation.Rect(0, 0, text.ActualWidth, text.ActualHeight));
            Expect(box.Left >= -0.5 && box.Right <= Root.ActualWidth + 0.5, $"{at}: out of the window: {text.Text}");
            Expect(!text.IsTextTrimmed || text.Text.Contains("living room"), $"{at}: cut: {text.Text}");
        }
        foreach (var control in Within<Control>(Root).Where(c => c is Button or ToggleSwitch or TextBox or ComboBox).Where(Seen))
        {
            // What a scrollbar or a field is made of is not ours.
            if (control is Button && control.Style is null) continue;
            var peer = FrameworkElementAutomationPeer.CreatePeerForElement(control);
            Expect(!string.IsNullOrWhiteSpace(peer?.GetName()), $"{at}: a {control.GetType().Name} without a name");
            var caption = control == BackButton || control == SettingsButton || control == MinimiseButton || control == CloseButton;
            Expect(caption || control.ActualHeight >= 43.5, $"{at}: {peer?.GetName()} is {control.ActualHeight:F0} high");
        }
    }

    private static bool Seen(FrameworkElement element)
    {
        for (DependencyObject? at = element; at is not null; at = VisualTreeHelper.GetParent(at))
        {
            if (at is UIElement { Visibility: Visibility.Collapsed }) return false;
        }
        return element.ActualWidth > 0;
    }

    private static IEnumerable<T> Within<T>(DependencyObject root) where T : DependencyObject
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(root); i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is T found) yield return found;
            foreach (var deeper in Within<T>(child)) yield return deeper;
        }
    }

    /// <summary>What is on the screen where the window is.</summary>
    private void Photograph(string name)
    {
        var (at, size) = (AppWindow.Position, AppWindow.Size);
        var screen = GetDC(IntPtr.Zero);
        var memory = CreateCompatibleDC(screen);
        var bitmap = CreateCompatibleBitmap(screen, size.Width, size.Height);
        var old = SelectObject(memory, bitmap);
        BitBlt(memory, 0, 0, size.Width, size.Height, screen, at.X, at.Y, 0x00CC0020);
        SelectObject(memory, old);
        var pixels = new byte[size.Width * size.Height * 4];
        // BITMAPINFOHEADER: 40 bytes, top row first, one plane of 32 bits.
        int[] info = [40, size.Width, -size.Height, 1 | (32 << 16), 0, 0, 0, 0, 0, 0, 0];
        GetDIBits(memory, bitmap, 0, (uint)size.Height, pixels, info, 0);
        DeleteObject(bitmap);
        DeleteDC(memory);

        var file = Path.Combine(_shots, $"{(Strings.IsPersian ? "fa" : "en")}-{name}.png");
        // Waited for elsewhere: this thread is the one that draws.
        Task.Run(async () =>
        {
            using var stream = new InMemoryRandomAccessStream();
            var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, stream);
            encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, (uint)size.Width, (uint)size.Height, 96, 96, pixels);
            await encoder.FlushAsync();
            stream.Seek(0);
            using var output = File.Create(file);
            await stream.AsStreamForRead().CopyToAsync(output);
        }).GetAwaiter().GetResult();
    }
}
#endif
