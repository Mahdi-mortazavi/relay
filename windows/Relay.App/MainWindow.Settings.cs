using System.Linq;
using Microsoft.UI.Xaml;
using Relay.App.Services;
using Relay.Core;

namespace Relay.App;

/// <summary>The Advanced panel: every switch and box in it, and the diagnostic log.</summary>
public sealed partial class MainWindow
{
    private bool _strictLeakBlock = true;

    private void RefreshLogs()
    {
        var logs = LocalLog.Snapshot();
        LogText.Text = logs.Count == 0
            ? Strings.Get("AdvancedLogsEmpty")
            : string.Join("\n", logs.Reverse().Select(entry =>
                $"{entry.ElapsedSeconds,7:F1}s  {entry.Message}"));
    }

    private void OnClearLogsClick(object sender, RoutedEventArgs e) => LocalLog.Clear();

    /// <summary>
    /// Reads the registry rather than a field, so the switch shows what is
    /// actually true. Someone can turn Relay off in Task Manager's Startup tab
    /// while it is running, and a remembered value would then be a lie.
    /// </summary>
    private void SyncStartupToggle()
    {
        _syncingStartup = true;
        try { AdvancedStartupToggle.IsOn = StartupRegistration.IsEnabled(); }
        finally { _syncingStartup = false; }
    }

    /// <summary>Guards the programmatic IsOn write above from re-entering the handler.</summary>
    private bool _syncingStartup;

    /// <summary>
    /// Reads the setting rather than remembering it, for the same reason the
    /// startup switch does: it must show what the next connection will actually
    /// do, not what this window was told once.
    /// </summary>
    private void SyncLeakToggle()
    {
        _syncingLeak = true;
        try { AdvancedLeakToggle.IsOn = LeakProtection.IsEnabled(); }
        finally { _syncingLeak = false; }
    }

    private bool _syncingLeak;

    private void OnLeakBlockToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingLeak) return;

        var wanted = AdvancedLeakToggle.IsOn;
        if (!LeakProtection.Set(wanted))
        {
            LocalLog.Add("Windows would not save that");
            SyncLeakToggle();
            return;
        }
        LocalLog.Add(wanted
            ? "Leak protection on — takes effect on the next connection"
            : "Leak protection OFF — DNS and IPv6 can leave outside the tunnel");
    }

    private void SyncAutoUpdateToggle()
    {
        _syncingAutoUpdate = true;
        try { AdvancedAutoUpdateToggle.IsOn = AutoUpdate.IsEnabled(); }
        finally { _syncingAutoUpdate = false; }
    }

    private bool _syncingAutoUpdate;

    private void OnAutoUpdateToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingAutoUpdate) return;

        var wanted = AdvancedAutoUpdateToggle.IsOn;
        if (!AutoUpdate.Set(wanted))
        {
            LocalLog.Add("Windows would not save that");
            SyncAutoUpdateToggle();
            return;
        }
        LocalLog.Add(wanted
            ? "Automatic updates on — from the next launch"
            : "Automatic updates OFF — Relay will not check or install by itself");
    }

    /// <summary>Read, not remembered — see <see cref="SyncLeakToggle"/>.</summary>
    private void SyncKillSwitchToggle()
    {
        _syncingKillSwitch = true;
        try { AdvancedKillSwitchToggle.IsOn = KillSwitch.IsEnabled(); }
        finally { _syncingKillSwitch = false; }
    }

    private bool _syncingKillSwitch;

    private void OnKillSwitchToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingKillSwitch) return;

        var wanted = AdvancedKillSwitchToggle.IsOn;
        if (!KillSwitch.Set(wanted))
        {
            LocalLog.Add("Windows would not save that");
            SyncKillSwitchToggle();
            return;
        }
        LocalLog.Add(wanted
            ? "Kill switch on — takes effect on the next connection"
            : "Kill switch off — if the phone stops answering, the laptop uses its own connection");
    }

    private bool _syncingExclusions;

    private void SyncExclusionsControls()
    {
        var loaded = LeakExclusions.LoadOrDefault();
        _syncingExclusions = true;
        try
        {
            _strictLeakBlock = loaded.StrictLeakBlock;
            AdvancedBlockLanToggle.IsOn = loaded.BlockLan;
            AdvancedAllowDiscoveryToggle.IsOn = loaded.AllowDiscovery;
            AdvancedPersistKillSwitchToggle.IsOn = loaded.PersistKillSwitch;
            AdvancedExcludeCidrsBox.Text = string.Join(Environment.NewLine, loaded.ExcludeCidrs);
            AdvancedExclusionsStatusText.Text = string.Empty;
        }
        finally
        {
            _syncingExclusions = false;
        }
    }

    private void OnBlockLanToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingExclusions) return;
        SaveExclusionsFromUi();
    }

    private void OnAllowDiscoveryToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingExclusions) return;
        SaveExclusionsFromUi();
    }

    private void OnPersistKillSwitchToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingExclusions) return;
        SaveExclusionsFromUi();
    }

    private void OnSaveExclusionsClick(object sender, RoutedEventArgs e) =>
        SaveExclusionsFromUi();

    private void SaveExclusionsFromUi()
    {
        var draft = new LeakExclusions
        {
            BlockLan = AdvancedBlockLanToggle.IsOn,
            AllowDiscovery = AdvancedAllowDiscoveryToggle.IsOn,
            StrictLeakBlock = _strictLeakBlock,
            PersistKillSwitch = AdvancedPersistKillSwitchToggle.IsOn,
            ExcludeCidrs = LeakExclusions.SplitEntries(AdvancedExcludeCidrsBox.Text),
        };

        var (ok, saved, warnings) = LeakExclusions.Save(draft, log: LocalLog.Add);
        if (!ok)
        {
            var typed = AdvancedExcludeCidrsBox.Text;
            SyncExclusionsControls(); // The switches go back to what is in force.
            AdvancedExcludeCidrsBox.Text = typed;
            AdvancedExclusionsStatusText.Text = Strings.Get("AdvancedExclusionsSaveFailed");
            return;
        }

        _syncingExclusions = true;
        try
        {
            AdvancedBlockLanToggle.IsOn = saved.BlockLan;
            AdvancedAllowDiscoveryToggle.IsOn = saved.AllowDiscovery;
            AdvancedPersistKillSwitchToggle.IsOn = saved.PersistKillSwitch;
            AdvancedExcludeCidrsBox.Text = string.Join(Environment.NewLine, saved.ExcludeCidrs);
        }
        finally
        {
            _syncingExclusions = false;
        }

        var message = _controller.StateName == "Connected"
            ? Strings.Get("AdvancedExclusionsSavedReconnect")
            : Strings.Format("AdvancedExclusionsSaved", saved.ExcludeCidrs.Count);
        if (warnings.Count > 0)
        {
            message = $"{message} — {Strings.Format("AdvancedExclusionsWarnings", warnings.Count)}";
        }
        AdvancedExclusionsStatusText.Text = message;
        LocalLog.Add($"Saved leak exclusions (blockLan={saved.BlockLan}, allowDiscovery={saved.AllowDiscovery}, persistKillSwitch={saved.PersistKillSwitch}, cidrs={saved.ExcludeCidrs.Count})");
    }

    private bool _syncingPrefs;

    private void SyncPreferencesControls()
    {
        var loaded = ClientPreferences.LoadOrDefault();
        _syncingPrefs = true;
        try
        {
            AdvancedIpv6Toggle.IsOn = loaded.EnableIpv6Tunnel;
            AdvancedCustomDnsBox.Text = loaded.CustomDnsOverride ?? string.Empty;
            AdvancedPrefsStatusText.Text = string.Empty;
            AdvancedPrefsStatusText.Visibility = Visibility.Collapsed;
        }
        finally
        {
            _syncingPrefs = false;
        }
    }

    private void OnIpv6Toggled(object sender, RoutedEventArgs e)
    {
        if (_syncingPrefs) return;
        SavePreferencesFromUi();
    }

    private void OnSavePrefsClick(object sender, RoutedEventArgs e) =>
        SavePreferencesFromUi();

    private void SavePreferencesFromUi()
    {
        var rawDns = (AdvancedCustomDnsBox.Text ?? string.Empty).Trim();
        if (rawDns.Length > 0 && !StrictIp.IsV4(rawDns))
        {
            PreferencesNotSaved("AdvancedPrefsDnsInvalid", rawDns);
            return;
        }

        var draft = new ClientPreferences
        {
            EnableIpv6Tunnel = AdvancedIpv6Toggle.IsOn,
            CustomDnsOverride = rawDns.Length == 0 ? null : rawDns,
        };
        var (ok, saved, _) = ClientPreferences.Save(draft, log: LocalLog.Add);
        if (!ok)
        {
            PreferencesNotSaved("AdvancedPrefsSaveFailed", rawDns);
            return;
        }

        _syncingPrefs = true;
        try
        {
            AdvancedIpv6Toggle.IsOn = saved.EnableIpv6Tunnel;
            AdvancedCustomDnsBox.Text = saved.CustomDnsOverride ?? string.Empty;
        }
        finally
        {
            _syncingPrefs = false;
        }

        AdvancedPrefsStatusText.Text = _controller.StateName == "Connected"
            ? Strings.Get("AdvancedPrefsSavedReconnect")
            : Strings.Get("AdvancedPrefsSaved");
        AdvancedPrefsStatusText.Visibility = Visibility.Visible;
        LocalLog.Add($"Saved client preferences (ipv6={saved.EnableIpv6Tunnel}, dnsOverride={saved.CustomDnsOverride ?? "none"})");
    }

    /// <summary>Says why, and puts the switch back to what is in force. What was typed stays.</summary>
    private void PreferencesNotSaved(string reason, string typedDns)
    {
        SyncPreferencesControls();
        AdvancedCustomDnsBox.Text = typedDns;
        AdvancedPrefsStatusText.Text = Strings.Get(reason);
        AdvancedPrefsStatusText.Visibility = Visibility.Visible;
    }

    private void OnStartupToggled(object sender, RoutedEventArgs e)
    {
        if (_syncingStartup) return;

        var wanted = AdvancedStartupToggle.IsOn;
        if (StartupRegistration.Set(wanted))
        {
            LocalLog.Add(wanted ? "Will start with Windows" : "Will no longer start with Windows");
            return;
        }

        // A locked-down machine can refuse the write. Say so and put the switch
        // back where the registry actually is, rather than leaving it showing a
        // setting that did not take.
        LocalLog.Add(Strings.Get("AdvancedStartupFailed"));
        SyncStartupToggle();
    }

    /// <summary>
    /// Puts the report on the clipboard and opens a GitHub issue with it
    /// already in the body. Two steps rather than one because the clipboard
    /// copy is what saves the report if the browser fails to open, and because
    /// a person who would rather send it somewhere else -- Telegram, mail --
    /// now has it in hand without being routed through GitHub first.
    /// </summary>
    private async void OnShareLogsClick(object sender, RoutedEventArgs e)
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
