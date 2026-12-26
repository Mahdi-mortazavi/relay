using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// The marker is all that lets a later Relay unblock a PC whose kill switch
/// outlived the tunnel. Losing it leaves that PC offline across reboots with
/// nothing on screen to say why.
/// </summary>
public sealed class PersistentLockdownTests : IDisposable
{
    private readonly string _marker = Path.Combine(Path.GetTempPath(), $"relay-lockdown-{Guid.NewGuid():N}", "armed");
    private bool _clearWorks;
    private int _clears;

    private PersistentLockdown Lockdown() => new(_marker, () => { _clears++; return _clearWorks; });

    private static readonly PersistentLockdown.Outcome Ok = new(WgTunnelSession.Result.Success, false);
    private static readonly PersistentLockdown.Outcome Declined =
        new(WgTunnelSession.Result.Fail("ERR_WG_ELEVATION_DECLINED"), false);

    public void Dispose()
    {
        try { Directory.Delete(Path.GetDirectoryName(_marker)!, true); } catch (IOException) { }
    }

    /// <summary>A session whose helper was killed, so its filters are still there.</summary>
    private PersistentLockdown LeftByACrash()
    {
        Assert.True(Lockdown().Connect(true, _ => Ok).Ok);
        return Lockdown();
    }

    /// <summary>
    /// 2.13.0 handed both of these null from a static field that was not set yet, and
    /// no connection could start. Refusing it makes the app fail at launch, which the
    /// installer job in E2E sees.
    /// </summary>
    [Fact]
    public void AMissingPathIsRefusedAtOnceAndNotAtTheFirstConnection()
    {
        Assert.Throws<ArgumentException>(() => new PersistentLockdown(null!, () => true));
        Assert.Throws<ArgumentException>(() => new ElevatedTunnelHost(null!));
    }

    [Fact]
    public void ADeclinedReconnectKeepsTheMarkerOfAnEarlierCrash()
    {
        var lockdown = LeftByACrash();
        lockdown.Connect(true, _ => Declined);
        Assert.True(lockdown.Armed);
    }

    [Fact]
    public void ADeclinedFirstConnectLeavesNoMarker()
    {
        var lockdown = Lockdown();
        lockdown.Connect(true, _ => Declined);
        Assert.False(lockdown.Armed);
    }

    [Fact]
    public void AConnectWhoseHelperHadToBeKilledKeepsTheMarker()
    {
        var lockdown = Lockdown();
        lockdown.Connect(true, _ => new(WgTunnelSession.Result.Fail("ERR_WG_START_FAILED"), true));
        Assert.True(lockdown.Armed);
    }

    [Fact]
    public void DisconnectAfterTheHelperDiedRemovesTheFilters()
    {
        var lockdown = LeftByACrash();
        _clearWorks = true;
        Assert.True(lockdown.Disconnect(() => new(WgTunnelSession.Result.Success, true)).Ok);
        Assert.Equal(1, _clears);
        Assert.False(lockdown.Armed);
    }

    [Fact]
    public void DisconnectThatCouldNotRemoveThemSaysSoAndRemembers()
    {
        var lockdown = LeftByACrash();
        var result = lockdown.Disconnect(() => new(WgTunnelSession.Result.Success, true));
        Assert.Equal("ERR_WG_LOCKDOWN_LEFT", result.ErrorCode);
        Assert.True(lockdown.Armed);
    }

    [Fact]
    public void AnOrdinaryDisconnectAsksForNothing()
    {
        var lockdown = LeftByACrash();
        Assert.True(lockdown.Disconnect(() => Ok).Ok);
        Assert.Equal(0, _clears);
        Assert.False(lockdown.Armed);
    }

    /// <summary>With Windows' filter service off the client cannot look, and the filters come back with it.</summary>
    [Fact]
    public void AConnectionThatCouldNotLookForTheFiltersForgetsNothing()
    {
        var lockdown = LeftByACrash();
        Assert.True(lockdown.Connect(false, _ => new(WgTunnelSession.Result.Success, true)).Ok);
        Assert.True(lockdown.Armed);
    }

    /// <summary>
    /// The same with nothing left from before: no filter went in, so there is none to
    /// remember, and a disconnect must not call this PC blocked.
    /// </summary>
    [Fact]
    public void AKillSwitchThatNeverWentInIsNotRemembered()
    {
        var lockdown = new PersistentLockdown(_marker, () => false);
        Assert.True(lockdown.Connect(true, _ => new(WgTunnelSession.Result.Success, true)).Ok);
        Assert.False(lockdown.Armed);
        Assert.True(lockdown.Disconnect(() => new(WgTunnelSession.Result.Success, true)).Ok);
    }

    [Fact]
    public void AMarkerThatCannotBeWrittenMeansNothingPersists()
    {
        Directory.CreateDirectory(_marker); // a directory where the file should go
        bool? persisted = null;
        new PersistentLockdown(_marker, () => true).Connect(true, persist => { persisted = persist; return Ok; });
        Assert.False(persisted);
    }
}
