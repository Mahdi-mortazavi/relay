using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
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

    /// <summary>What the last reading said, or null when there was none, and how many came in a row.</summary>
    private TunnelStats.Reading? _reading;
    private int _readings;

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
        _reading = null;
        _readings = 0;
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
        _reading = reading;
        _readings = reading is null ? 0 : _readings + 1;
        ShowStats();
    }

    /// <summary>
    /// A figure that is not known has no place taken by a dash or a zero, and an old one is never
    /// left standing: a frozen rate reads as a live one.
    /// </summary>
    private void ShowStats()
    {
        // A rate is the difference between two readings.
        var known = _reading is not null && _readings > 1;
        ShowRate(StatDownRate, StatDownUnit, known ? _reading!.Value.DownPerSecond : null);
        ShowRate(StatUpRate, StatUpUnit, known ? _reading!.Value.UpPerSecond : null);
        // One above the other the empty places would be a hole in the page.
        Speeds.Visibility = Show(known || !Crowded);

        LatencyFact.Visibility = Show(_latency is not null);
        if (_latency is { } delay)
        {
            StatLatency.Text = Strings.Format("UnitMs", Strings.Number(
                ((int)delay.TotalMilliseconds).ToString(System.Globalization.CultureInfo.InvariantCulture)));
        }
        // The time is known however the adapter answers.
        DurationFact.Visibility = Show(_pipeStatsStartedAt is not null);
        if (_pipeStatsStartedAt is { } started)
        {
            StatDuration.Text = Strings.Number(TunnelStats.Duration(DateTimeOffset.UtcNow - started));
        }
        StatTotals.Visibility = Show(_reading is not null);
        if (_reading is { } r) StatTotals.Text = Strings.Format("StatTotals", FormatBytes(r.Received), FormatBytes(r.Sent));
    }

    /// <summary>The number, and its unit under it: in Persian the unit is a phrase.</summary>
    private static void ShowRate(TextBlock number, TextBlock unit, double? perSecond)
    {
        var (value, scale) = TunnelStats.BytesParts((long)(perSecond ?? 0));
        number.Text = perSecond is null ? string.Empty : Strings.Number(value);
        unit.Text = perSecond is null ? string.Empty : Strings.Format("UnitPerSecond", Unit(scale, string.Empty).Trim());
    }

    /// <summary>
    /// A byte count with its unit in the reader's language. Keys are spelt out so the coverage test
    /// can see them.
    /// </summary>
    private static string FormatBytes(long value)
    {
        var (number, unit) = TunnelStats.BytesParts(value);
        return Unit(unit, Strings.Number(number));
    }

    private static string Unit(string unit, string number) => unit switch
    {
        "KB" => Strings.Format("UnitKB", number),
        "MB" => Strings.Format("UnitMB", number),
        "GB" => Strings.Format("UnitGB", number),
        "TB" => Strings.Format("UnitTB", number),
        _ => Strings.Format("UnitB", number),
    };
}
