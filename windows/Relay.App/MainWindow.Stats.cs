using Microsoft.UI.Xaml;
using Relay.App.Services;
using Relay.Core;

namespace Relay.App;

/// <summary>The live figures on the connected screen.</summary>
public sealed partial class MainWindow
{
    private DispatcherTimer? _statsTimer;
    private TimeSpan? _latency;
    private int _latencyTick;
    private TunnelStats.Sample? _pipeStatsPrevious;
    private DateTimeOffset? _pipeStatsStartedAt;
    private DateTimeOffset? _pipeStatsUpdatedAt;
    private TunnelStats.Reading? _pipeStatsReading;

    private void OnPipeTunnelStats(WgTunnelSession.TunnelStatsSnapshot snap)
    {
        var now = DateTimeOffset.UtcNow;
        _pipeStatsStartedAt ??= now;
        var current = new TunnelStats.Sample(snap.RxBytes, snap.TxBytes, now);
        var (down, up) = TunnelStats.Rate(_pipeStatsPrevious, current);
        _pipeStatsPrevious = current;
        _pipeStatsUpdatedAt = now;
        _pipeStatsReading = new TunnelStats.Reading(
            snap.RxBytes,
            snap.TxBytes,
            down,
            up,
            now - _pipeStatsStartedAt.Value,
            _latency);
    }

    private void StartStats()
    {
        if (_statsTimer is not null) return;
        _stats.Begin(DateTimeOffset.UtcNow);
        _pipeStatsPrevious = null;
        _pipeStatsStartedAt = DateTimeOffset.UtcNow;
        _pipeStatsUpdatedAt = null;
        _pipeStatsReading = null;
        _latency = null;
        _latencyTick = 0;
        _statsTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _statsTimer.Tick += (_, _) => SampleStats();
        _statsTimer.Start();
        SampleStats();
    }

    private void StopStats()
    {
        _statsTimer?.Stop();
        _statsTimer = null;
        _stats.Reset();
        _pipeStatsPrevious = null;
        _pipeStatsStartedAt = null;
        _pipeStatsUpdatedAt = null;
        _pipeStatsReading = null;
        _latency = null;
    }

    private void SampleStats()
    {
        if (_latencyTick++ % 5 == 0)
        {
            var peer = WgClientConfig.ServerTunnelAddress;
            // Off the UI thread: a ping that times out would otherwise freeze the
            // window for its full timeout, which is exactly the moment someone is
            // watching it to see whether the connection is alive.
            _ = Task.Run(() =>
            {
                var measured = TunnelStats.PingPeer(peer);
                DispatcherQueue.TryEnqueue(() => _latency = measured);
            });
        }

        var now = DateTimeOffset.UtcNow;
        var reading = _stats.Update(now, _latency);
        if (reading is null &&
            _pipeStatsReading is { } pipeReading &&
            _pipeStatsUpdatedAt is { } updatedAt &&
            now - updatedAt <= TimeSpan.FromSeconds(5))
        {
            reading = pipeReading with
            {
                Duration = _pipeStatsStartedAt is { } started ? now - started : pipeReading.Duration,
                Latency = _latency,
            };
        }
        if (reading is null)
        {
            ShowStatsUnreadable();
            return;
        }
        var r = reading.Value;

        StatDownRate.Text = $"↓ {FormatRate(r.DownPerSecond)}";
        StatUpRate.Text = $"↑ {FormatRate(r.UpPerSecond)}";
        StatDownTotal.Text = $"{Strings.Get("StatDown")} {FormatBytes(r.Received)}";
        StatUpTotal.Text = $"{Strings.Get("StatUp")} {FormatBytes(r.Sent)}";
        StatLatency.Text = r.Latency is { } l
            ? $"{Strings.Get("StatLatency")} {Strings.Format("UnitMs", ((int)l.TotalMilliseconds).ToString(System.Globalization.CultureInfo.InvariantCulture))}"
            : Strings.Get("StatLatencyUnknown");
        StatDuration.Text = $"{Strings.Get("StatConnectedFor")} {TunnelStats.Duration(r.Duration)}";
    }

    /// <summary>
    /// A byte count with its unit in the reader's language. The units were
    /// English literals in Core, the only words in the stats panel with no
    /// Persian (P-18). Keys are spelt out so the coverage test can see them.
    /// </summary>
    private static string FormatBytes(long value)
    {
        var (number, unit) = TunnelStats.BytesParts(value);
        return unit switch
        {
            "KB" => Strings.Format("UnitKB", number),
            "MB" => Strings.Format("UnitMB", number),
            "GB" => Strings.Format("UnitGB", number),
            "TB" => Strings.Format("UnitTB", number),
            _ => Strings.Format("UnitB", number),
        };
    }

    private static string FormatRate(double bytesPerSecond) =>
        Strings.Format("UnitPerSecond", FormatBytes((long)bytesPerSecond));

    /// <summary>
    /// The stats card when the adapter cannot be read.
    ///
    /// Two faults, not one. <c>TunnelStats.Update</c> returns null whenever the
    /// adapter will not answer, and the caller used to simply return — so a
    /// tunnel whose adapter was never readable showed an **empty sunken box,
    /// forever**: five of the six TextBlocks have no Text in XAML, and
    /// StatLatencyUnknown was the only field with a designed unknown state.
    ///
    /// The second is worse. If the adapter stops answering *mid-session*, an
    /// early return leaves the last good numbers frozen on screen, and a frozen
    /// rate reads as a live one. That is the interface claiming a reading it
    /// does not have, which the product's first principle forbids. An unknown
    /// value renders as unknown.
    ///
    /// The labels stay: "— " on its own says nothing about which figure is
    /// missing, and they are the localised half of each line.
    /// </summary>
    private void ShowStatsUnreadable()
    {
        StatDownRate.Text = $"↓ {Unreadable}";
        StatUpRate.Text = $"↑ {Unreadable}";
        StatDownTotal.Text = $"{Strings.Get("StatDown")} {Unreadable}";
        StatUpTotal.Text = $"{Strings.Get("StatUp")} {Unreadable}";
        StatLatency.Text = Strings.Get("StatLatencyUnknown");
        StatDuration.Text = $"{Strings.Get("StatConnectedFor")} {Unreadable}";
    }

    /// <summary>An em dash: the figure is not known. Punctuation, so it needs no locale.</summary>
    private const string Unreadable = "—";
}
