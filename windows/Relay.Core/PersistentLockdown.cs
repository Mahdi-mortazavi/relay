namespace Relay.Core;

/// <summary>
/// Remembers that the kill switch's filters may still be in Windows.
///
/// With "keep across crashes" on they survive the tunnel process and a reboot,
/// and only an elevated process can remove them. The marker file is the one
/// thing that tells a later Relay to do that, so it is deleted when the filters
/// are known to be gone and never because an attempt to remove them was made.
/// </summary>
public sealed class PersistentLockdown(string markerPath, Func<bool> clear)
{
    // Checked here because File.Exists(null) is quietly false: 2.13.0 was given null,
    // started normally, and then failed every connection.
    private readonly string _markerPath = !string.IsNullOrEmpty(markerPath)
        ? markerPath
        : throw new ArgumentException("the marker needs a path", nameof(markerPath));

    /// <summary>What the tunnel did, and <see cref="WgTunnelSession.HelperDied"/>.</summary>
    public readonly record struct Outcome(WgTunnelSession.Result Result, bool HelperDied);

    public bool Armed => File.Exists(_markerPath);

    /// <summary>
    /// Runs <paramref name="connect"/>, telling it whether to persist. It is told
    /// not to when the marker cannot be written: filters nobody would remember
    /// are worse than filters that end with the process.
    /// </summary>
    public WgTunnelSession.Result Connect(bool persist, Func<bool, Outcome> connect)
    {
        var alreadyArmed = Armed;
        persist = persist && Arm();
        var outcome = connect(persist);
        // Without persistence the helper removes old filters before it reports
        // ready, or says that it could not. A failed attempt says nothing about filters that were already
        // there: a declined prompt means it never ran.
        // One that is up and could not look put none in either.
        var gone = outcome.HelperDied
            ? outcome.Result.Ok && !alreadyArmed
            : outcome.Result.Ok ? !persist : !alreadyArmed;
        if (gone) Forget();
        return outcome.Result;
    }

    /// <summary>Runs <paramref name="stop"/>, then removes the filters if the helper could not have.</summary>
    public WgTunnelSession.Result Disconnect(Func<Outcome> stop)
    {
        var outcome = stop();
        if (!outcome.Result.Ok || !Armed) return outcome.Result;
        if (!outcome.HelperDied)
        {
            Forget();
            return outcome.Result;
        }
        return Clear() ? outcome.Result : WgTunnelSession.Result.Fail("ERR_WG_LOCKDOWN_LEFT");
    }

    /// <summary>Removes filters an earlier session left. True when there are none now.</summary>
    public bool Clear()
    {
        if (!Armed) return true;
        if (!clear()) return false;
        Forget();
        return true;
    }

    private bool Arm()
    {
        try
        {
            var directory = Path.GetDirectoryName(_markerPath);
            if (!string.IsNullOrEmpty(directory)) Directory.CreateDirectory(directory);
            File.WriteAllText(_markerPath, DateTimeOffset.UtcNow.ToString("O"));
            return true;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    private void Forget()
    {
        // Left behind, the marker costs one prompt at the next start.
        try { File.Delete(_markerPath); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }
}
