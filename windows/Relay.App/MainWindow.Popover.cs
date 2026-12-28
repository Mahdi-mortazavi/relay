using System.Linq;
using System.Runtime.InteropServices;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Relay.App.Services;
using Windows.Graphics;

namespace Relay.App;

/// <summary>The window as a tray popover: where it sits, how tall it is, when it hides, and the keys and presses it answers.</summary>
public sealed partial class MainWindow
{
    private const int PopupWidth = 380;

    // The window is as tall as what it shows, between these. Past the upper one the page scrolls.
    private const int MinPopupHeight = 240;

    private const int MaxPopupHeight = 640;

    private long _shownAtTick;
    private bool _shown;

    /// <summary>Kept so the window can stop floating once it stops being transient.</summary>
    private OverlappedPresenter? _presenter;

    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
    [DllImport("kernel32.dll")] private static extern uint GetCurrentThreadId();
    [DllImport("user32.dll")] private static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
    [DllImport("user32.dll")] private static extern bool BringWindowToTop(IntPtr hWnd);
    private const int SW_SHOW = 5;

    /// <summary>
    /// Reliably brings the window to the foreground, even from a background
    /// process (tray click, second launch). Windows' foreground lock otherwise
    /// blocks SetForegroundWindow and the popover stays hidden/behind, looking
    /// frozen; attaching to the current foreground thread's input bypasses it.
    /// </summary>
    private static void ForceForeground(IntPtr hwnd)
    {
        var fgThread = GetWindowThreadProcessId(GetForegroundWindow(), out _);
        var thisThread = GetCurrentThreadId();
        var attached = fgThread != thisThread && AttachThreadInput(fgThread, thisThread, true);
        ShowWindow(hwnd, SW_SHOW);
        BringWindowToTop(hwnd);
        SetForegroundWindow(hwnd);
        if (attached) AttachThreadInput(fgThread, thisThread, false);
    }

    private IntPtr Hwnd => WinRT.Interop.WindowNative.GetWindowHandle(this);

    /// <summary>
    /// Set by the tray's Exit item so the Closing handler lets the close through
    /// instead of hiding to the tray. UI-thread only.
    /// </summary>
    public bool ExitRequested { get; set; }

    private void ConfigureAppWindow()
    {
        if (AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.IsResizable = false;
            presenter.IsMaximizable = false;
            // Minimise is real now that the header offers it. Maximise stays off:
            // the popover is a fixed-width card positioned against the tray, and
            // stretching it to fill a monitor would be a worse window, not a
            // bigger one.
            presenter.IsMinimizable = true;
            presenter.SetBorderAndTitleBar(true, false);
            presenter.IsAlwaysOnTop = true;
            _presenter = presenter;
        }
        // Alt-Tab finds it. A tray-only app is a lost app on Windows 11, which
        // hides new notification icons in the overflow by default -- so the one
        // documented way back to Relay is behind a chevron most people never
        // open. Finding the icon took deliberate UI-automation work during
        // hardware testing; a person who just wants to disconnect has less
        // patience than that.
        //
        // This costs nothing while hidden: a window that is not shown is not in
        // the switcher either, so the tray still owns the "put it away" story.
        AppWindow.IsShownInSwitchers = true;

        // Closing the popover hides it to the tray; it's never destroyed — unless
        // the user picked Exit, in which case cancelling here would swallow the
        // close that Application.Exit() depends on and strand the process with no
        // tray icon and the single-instance mutex still held (issue #18).
        AppWindow.Closing += (_, args) =>
        {
            if (ExitRequested) return;
            args.Cancel = true;
            HideToTray();
        };

        // macOS-popover behaviour: hide when focus is lost — but never while the
        // person is part-way through something.
        //
        // Only scanning used to be protected, on the reasoning that a system
        // camera prompt must not dismiss the scanner. Every other step needed
        // the same protection and did not have it: typing a code lost the digits
        // to any window that took focus, and waiting on the phone's approval
        // hid the window at the worst possible moment — Full Mode's own UAC
        // prompt takes focus, so connecting made the window disappear and left
        // someone watching a tray icon wondering what had happened.
        //
        // Losing a popover you did not dismiss is bad; losing what you typed
        // into it is worse.
        Activated += (_, e) =>
        {
            // Ignore the brief deactivation that can follow a show (if the
            // foreground grab momentarily loses), else the popover flash-hides.
            // Idle is the only state where nothing is under way. The previous
            // guard named the states to protect and missed the ones in the
            // middle: Preparing and Advertising are the seconds while the tunnel
            // is being built, and the window vanished right there -- during the
            // most anxious part of connecting, and while Windows' own elevation
            // prompt was taking focus. Error counts too: an error nobody can
            // read is an error nobody can act on.
            // Minimising deactivates the window too, and this handler used to
            // treat that as "focus went elsewhere" and hide to the tray instead.
            // The button said minimise and the window went somewhere else
            // entirely -- no taskbar button, gone from Alt-Tab, findable only
            // behind the tray chevron. Verified on hardware: after clicking
            // Minimise the window reported visible=false, iconic=false, which is
            // hidden, not minimised.
            if (_presenter?.State == OverlappedPresenterState.Minimized) return;

            if (e.WindowActivationState == WindowActivationState.Deactivated
                && _mode == InputMode.None
                // What is typed on a page of Settings would be lost.
                && _page is null
                && _controller.StateName == "Idle"
                && Environment.TickCount64 - _shownAtTick > 400)
            {
                AppWindow.Hide();
            }
        };

        Scroller.ViewChanged += (_, _) => Header.BorderBrush = Line(Scroller.VerticalOffset > 0);
        foreach (var part in new FrameworkElement[] { Header, HomeHost, PageHost, Footer })
        {
            part.SizeChanged += (_, _) => ResizeToContent();
        }
    }

    /// <summary>
    /// Adopts the tray icon into this window's visual tree.
    ///
    /// A TaskbarIcon is a FrameworkElement, and its context flyout needs a
    /// XamlRoot to route input through. Created free-floating — which is how it
    /// was — the menu could open and its items could still never raise Click,
    /// which is one half of "Exit and Disconnect do nothing" (issue #18, and the
    /// August field reports that reopened it). It draws nothing and is pinned to
    /// zero size, so it cannot disturb the layout it now lives in.
    /// </summary>
    public void HostTrayIcon(FrameworkElement trayIcon)
    {
        trayIcon.Width = 0;
        trayIcon.Height = 0;
        trayIcon.HorizontalAlignment = HorizontalAlignment.Left;
        trayIcon.VerticalAlignment = VerticalAlignment.Top;
        // Never let a hosting failure cost the user their tray icon entirely:
        // an unparented icon is degraded, an exception here is no icon at all.
        try { Root.Children.Add(trayIcon); }
        catch (Exception ex) { LocalLog.Add($"Tray hosting failed: {ex.Message}"); }
    }

    /// <summary>For an error that has to be seen: not behind a page of Settings.</summary>
    public void ShowHome()
    {
        if (_page is not null) ShowPage(null, back: true);
        ShowNearTray();
    }

    /// <summary>Positions the popover above the tray and brings it to the real foreground.</summary>
    public void ShowNearTray()
    {
        _shown = true;
        // Ask the network who is there only while someone is looking. A tray
        // app that broadcasts once a second all day would be a bad neighbour,
        // and discovery is worth nothing when the window is hidden.
        UpdateProbing();
        PositionWindow(_height);
        _shownAtTick = Environment.TickCount64;
        AppWindow.Show();
        ForceForeground(Hwnd);
        Activate();
        ResizeToContent();
        FocusPrimary();
    }

    /// <summary>How tall the window is, so that it opens again at that size and not at another first.</summary>
    private int _height = MinPopupHeight;

    /// <summary>
    /// Puts the popover in the corner the notification area is actually in, at
    /// [heightDip] tall, and never off-screen.
    /// </summary>
    private void PositionWindow(int heightDip)
    {
        var scale = GetDpiForWindow(Hwnd) / 96.0;
        if (scale <= 0) scale = 1.0;
        // ResizeClient makes room for the title bar this window does not have.
        var frame = new SizeInt32(
            AppWindow.Size.Width - AppWindow.ClientSize.Width, AppWindow.Size.Height - AppWindow.ClientSize.Height);
        var w = (int)Math.Ceiling(PopupWidth * scale) + frame.Width;
        var h = (int)Math.Ceiling(heightDip * scale) + frame.Height;
        var margin = (int)(12 * scale);

        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary).WorkArea;

        // Clamp to the work area: at 175% scaling a tall window used to be
        // pushed off the top of the screen, and it is not resizable, so the
        // header simply became unreachable.
        h = Math.Min(h, Math.Max(area.Height - margin * 2, 200));

        // A right-to-left Windows puts the notification area bottom-left, so this
        // follows Windows' own language and not the one chosen in Relay.
        var x = System.Globalization.CultureInfo.CurrentUICulture.TextInfo.IsRightToLeft
            ? area.X + margin
            : area.X + area.Width - w - margin;

        AppWindow.MoveAndResize(new RectInt32(x, area.Y + area.Height - h - margin, w, h));
    }

    /// <summary>
    /// Minimise. Ordinary, and the reason the presenter allows it.
    /// </summary>
    private void OnMinimiseClick(object sender, RoutedEventArgs e)
    {
        try { _presenter?.Minimize(); }
        catch (Exception ex) { LocalLog.Add($"Minimise failed: {ex.Message}"); }
    }

    /// <summary>
    /// Close puts Relay away rather than quitting it.
    ///
    /// The tunnel is owned by this process, so quitting takes a live connection
    /// with it. A close button that did that silently would be a worse surprise
    /// than the missing button this replaces — Exit on the tray menu is the one
    /// that really quits, and it says so.
    /// </summary>
    private void OnCloseClick(object sender, RoutedEventArgs e) => HideToTray();

    private void HideToTray()
    {
        // Opened again it shows the connection, or the error it was opened for.
        if (_page is not null) ShowPage(null, back: true);
        // A request already on its way goes on; its screen has to be there on return.
        if (_mode != InputMode.Pairing) StopScanning();
        _shown = false;
        UpdateProbing();
        AppWindow.Hide();
    }

    /// <summary>
    /// Every button dips under the pointer the instant it goes down, not when
    /// the click completes. Waiting for the release is what makes an interface
    /// feel like it is thinking rather than responding.
    /// </summary>
    private void AttachPressFeedback()
    {
        Button? pressed = null;
        Root.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, e) =>
        {
            var at = e.OriginalSource as DependencyObject;
            while (at is not null and not Button) at = VisualTreeHelper.GetParent(at);
            pressed = at as Button;
            if (pressed is not null) Motion.PressDown(pressed);
        }), handledEventsToo: true);
        // Released *and* lost: dragging off a control must not leave it stuck in the pressed state.
        void Up(object sender, PointerRoutedEventArgs e)
        {
            if (pressed is not null) Motion.PressUp(pressed);
            pressed = null;
        }
        Root.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler(Up), handledEventsToo: true);
        Root.AddHandler(UIElement.PointerCaptureLostEvent, new PointerEventHandler(Up), handledEventsToo: true);
        Root.AddHandler(UIElement.PointerCanceledEvent, new PointerEventHandler(Up), handledEventsToo: true);
    }

    /// <summary>
    /// Escape backs out of whatever is open, Enter takes the primary action.
    /// A tray popover that can only be driven with a mouse is a popover half
    /// its users cannot drive.
    /// </summary>
    private void AttachKeyboard()
    {
        // handledEventsToo, because the focused control gets the key first and
        // TextBox marks several of these handled. Escape has to work while the
        // caret is in the code box — that is precisely where a user is most
        // likely to want out.
        Root.AddHandler(UIElement.KeyDownEvent, new KeyEventHandler((_, e) =>
        {
            switch (e.Key)
            {
                case Windows.System.VirtualKey.Escape:
                    // An open list of choices closes on Escape, and only that.
                    if (e.Handled && FocusManager.GetFocusedElement(Root.XamlRoot) is ComboBox or ComboBoxItem) break;
                    if (_page is not null)
                    {
                        GoBack();
                    }
                    else if (_mode != InputMode.None || _localError is not null)
                    {
                        OnCancelClick(this, new RoutedEventArgs());
                    }
                    else
                    {
                        HideToTray();
                    }
                    e.Handled = true;
                    break;

                case (Windows.System.VirtualKey)188 // the comma
                    when Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(Windows.System.VirtualKey.Control)
                        .HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down):
                    if (_page is null) OnSettingsClick(this, new RoutedEventArgs());
                    e.Handled = true;
                    break;

                case Windows.System.VirtualKey.Enter:
                    if (_page is not null) break;
                    // A focused button, link, switch or expander answers Enter
                    // itself. This handler used to run anyway, so tabbing to
                    // Dismiss and pressing Enter ran the primary action, and
                    // Enter on a listed phone also opened the camera (P-26).
                    var focused = FocusManager.GetFocusedElement(Root.XamlRoot);
                    if (focused is ButtonBase or ToggleSwitch || (focused is TextBox && !ReferenceEquals(focused, CodeBox)))
                    {
                        break;
                    }
                    if (ErrorPanel.Visibility == Visibility.Visible &&
                        ErrorPrimaryButton.Visibility == Visibility.Visible)
                    {
                        OnErrorPrimaryClick(this, new RoutedEventArgs());
                        e.Handled = true;
                    }
                    else if (CodePanel.Visibility == Visibility.Visible &&
                             CodeConnectButton.IsEnabled)
                    {
                        OnCodeConnectClick(this, new RoutedEventArgs());
                        e.Handled = true;
                    }
                    // Only where Scan is the filled button: with a phone in the list the next
                    // step is the phone, and Enter must not open the camera instead.
                    else if (IdlePanel.Visibility == Visibility.Visible &&
                             ScanButton.Visibility == Visibility.Visible)
                    {
                        OnScanClick(this, new RoutedEventArgs());
                        e.Handled = true;
                    }
                    break;
            }
        }), handledEventsToo: true);
    }

    /// <summary>
    /// Puts the caret somewhere sensible when the popover appears. Without this
    /// nothing inside holds focus, key events have no element to bubble from,
    /// and a keyboard user opening the popover is simply stuck.
    /// </summary>
    private void FocusPrimary()
    {
        if (_page is not null)
        {
            _pageTitle?.Focus(FocusState.Programmatic);
            return;
        }
        var target = _visiblePanel switch
        {
            _ when ReferenceEquals(_visiblePanel, CodePanel) => (Control)CodeBox,
            _ when ReferenceEquals(_visiblePanel, ConnectedPanel) => DisconnectButton,
            _ when ReferenceEquals(_visiblePanel, ErrorPanel) =>
                ErrorPrimaryButton.Visibility == Visibility.Visible
                    ? ErrorPrimaryButton : ErrorDismissButton,
            _ when ReferenceEquals(_visiblePanel, ScanPanel) => ScanCancelButton,
            _ when ReferenceEquals(_visiblePanel, BusyPanel) => BusyCancelButton,
            _ when ScanButton.Visibility == Visibility.Visible => ScanButton,
            _ when IdleHelpButton.Visibility == Visibility.Visible => IdleHelpButton,
            _ => IdleFoundList.Children.FirstOrDefault() as Control ?? ScanRow,
        };
        try { target.Focus(FocusState.Programmatic); } catch { }
    }

    /// <summary>The line at an edge of the page says that something is under that edge.</summary>
    private Brush Line(bool seen) =>
        seen ? ThemeBrush("RuleBrush") : new SolidColorBrush(Microsoft.UI.Colors.Transparent);

    /// <summary>
    /// Sizes the window to whatever is actually on screen. The scroller gives its content all the
    /// height it asks for, so what the content wants is right however tall the window is.
    /// </summary>
    private void ResizeToContent()
    {
        if (!_shown) return;
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            try
            {
                Root.UpdateLayout();
                var wanted = Header.DesiredSize.Height + Screen.DesiredSize.Height + Footer.DesiredSize.Height;
                _height = (int)Math.Ceiling(Math.Clamp(wanted, MinPopupHeight, MaxPopupHeight));
                PositionWindow(_height);
                Root.UpdateLayout();
                Footer.BorderBrush = Line(Scroller.ScrollableHeight > 0);
            }
            catch
            {
                // Measurement is a nicety; never let it take the window down.
            }
        });
    }
}
