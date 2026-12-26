using System.Runtime.InteropServices;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Relay.App.Services;
using Windows.Graphics;

namespace Relay.App;

/// <summary>The window as a tray popover: where it sits, how tall it is, when it hides, and the keys and presses it answers.</summary>
public sealed partial class MainWindow
{
    private const int PopupWidth = 380;

    // The window follows its content between these bounds instead of standing
    // at a fixed height with a hole in the middle of it.
    private const int MinPopupHeight = 340;

    private const int MaxPopupHeight = 640;

    /// <summary>
    /// The lane kept clear on the right for the outer scrollbar, which WinUI
    /// draws over the content rather than beside it. Must match the
    /// ScrollViewer's right padding in the XAML.
    /// </summary>
    private const int ScrollGutter = 12;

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

    /// <summary>
    /// Picks the window's material from the system transparency setting. Acrylic
    /// is the glass; with transparency effects off there is nothing behind the
    /// scrim, and a 25%-alpha gradient over nothing is a window you can see the
    /// desktop through — so the scrim is replaced by a solid surface rather than
    /// left to sit on air.
    ///
    /// Reduced transparency is an accessibility setting, not a performance one:
    /// honouring it is the difference between text over a controlled background
    /// and text over whatever wallpaper happens to be there.
    /// </summary>
    private void ApplyMaterial()
    {
        if (SystemPreferences.TransparencyEnabled)
        {
            // Set in code so an unsupported backdrop degrades to the scrim
            // instead of failing the XAML load.
            try
            {
                SystemBackdrop = new Microsoft.UI.Xaml.Media.DesktopAcrylicBackdrop();
                return;
            }
            catch
            {
                // No acrylic available: fall through to the solid surface, which
                // is the same thing the user would have asked for anyway.
            }
        }
        Root.Background = ThemeBrush("WindowSolidBrush");
    }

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
                && _controller.StateName == "Idle"
                && Environment.TickCount64 - _shownAtTick > 400)
            {
                AppWindow.Hide();
            }
        };

        if (System.Globalization.CultureInfo.CurrentUICulture.TextInfo.IsRightToLeft)
        {
            Root.FlowDirection = FlowDirection.RightToLeft;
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

    /// <summary>Positions the popover above the tray and brings it to the real foreground.</summary>
    public void ShowNearTray()
    {
        _shown = true;
        // Ask the network who is there only while someone is looking. A tray
        // app that broadcasts once a second all day would be a bad neighbour,
        // and discovery is worth nothing when the window is hidden.
        UpdateProbing();
        PositionWindow(MinPopupHeight);
        _shownAtTick = Environment.TickCount64;
        AppWindow.Show();
        ForceForeground(Hwnd);
        Activate();
        ResizeToContent();
        FocusPrimary();
    }

    /// <summary>
    /// Puts the popover in the corner the notification area is actually in, at
    /// [heightDip] tall, and never off-screen.
    /// </summary>
    private void PositionWindow(int heightDip)
    {
        var scale = GetDpiForWindow(Hwnd) / 96.0;
        if (scale <= 0) scale = 1.0;
        var w = (int)(PopupWidth * scale);
        var h = (int)(heightDip * scale);
        var margin = (int)(12 * scale);

        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary).WorkArea;

        // Clamp to the work area: at 175% scaling a tall window used to be
        // pushed off the top of the screen, and it is not resizable, so the
        // header simply became unreachable.
        h = Math.Min(h, Math.Max(area.Height - margin * 2, 200));

        // A right-to-left Windows puts the notification area bottom-left. The
        // content was already mirrored; the window itself was not, so it opened
        // in the opposite corner from the icon that summoned it.
        var x = Root.FlowDirection == FlowDirection.RightToLeft
            ? area.X + margin
            : area.X + area.Width - w - margin;

        AppWindow.Resize(new SizeInt32(w, h));
        AppWindow.Move(new PointInt32(x, area.Y + area.Height - h - margin));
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
        foreach (var button in new[]
        {
            ScanButton, EnterCodeButton, ConnectAdbButton, ScanCancelButton, CodeConnectButton,
            CodeCancelButton, BusyCancelButton, DisconnectButton,
            ErrorPrimaryButton, ErrorDismissButton,
        })
        {
            var target = button;
            target.AddHandler(UIElement.PointerPressedEvent,
                new PointerEventHandler((_, _) => Motion.PressDown(target)), handledEventsToo: true);
            // Released *and* exited: dragging off a control must not leave it
            // stuck in the pressed state.
            target.AddHandler(UIElement.PointerReleasedEvent,
                new PointerEventHandler((_, _) => Motion.PressUp(target)), handledEventsToo: true);
            target.PointerExited += (_, _) => Motion.PressUp(target);
            target.PointerCaptureLost += (_, _) => Motion.PressUp(target);
        }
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
                    if (_mode != InputMode.None || _localError is not null)
                    {
                        OnCancelClick(this, new RoutedEventArgs());
                    }
                    else
                    {
                        HideToTray();
                    }
                    e.Handled = true;
                    break;

                case Windows.System.VirtualKey.Enter:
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
                    else if (IdlePanel.Visibility == Visibility.Visible)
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
        var target = _visiblePanel switch
        {
            _ when ReferenceEquals(_visiblePanel, CodePanel) => (Control)CodeBox,
            _ when ReferenceEquals(_visiblePanel, ConnectedPanel) => DisconnectButton,
            _ when ReferenceEquals(_visiblePanel, ErrorPanel) =>
                ErrorPrimaryButton.Visibility == Visibility.Visible
                    ? ErrorPrimaryButton : ErrorDismissButton,
            _ when ReferenceEquals(_visiblePanel, ScanPanel) => ScanCancelButton,
            _ when ReferenceEquals(_visiblePanel, BusyPanel) => BusyCancelButton,
            _ => ScanButton,
        };
        try { target.Focus(FocusState.Programmatic); } catch { }
    }

    /// <summary>
    /// Sizes the window to whatever is actually on screen. The height used to be
    /// fixed, which left the idle screen more than half empty and made every
    /// state feel like it was floating in a container built for something else.
    /// </summary>
    private void ResizeToContent()
    {
        if (!_shown) return;
        DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            try
            {
                // Measure the content, not the scroller wrapped around it. A
                // ScrollViewer asked for its desired size reports what it has
                // been given rather than what it holds, so measuring the outer
                // element would size the window to whatever it already was and
                // never grow to fit.
                var padding = Root.Padding.Top + Root.Padding.Bottom;
                Content.Measure(new Windows.Foundation.Size(
                    PopupWidth - Root.Padding.Left - Root.Padding.Right - ScrollGutter,
                    double.PositiveInfinity));
                var desired = Math.Clamp(
                    Content.DesiredSize.Height + padding, MinPopupHeight, MaxPopupHeight);
                PositionWindow((int)Math.Ceiling(desired));
            }
            catch
            {
                // Measurement is a nicety; never let it take the window down.
            }
        });
    }
}
