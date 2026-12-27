using System.Reflection;
using System.Text.RegularExpressions;
using Relay.Core;
using Xunit;

namespace Relay.App.Tests;

/// <summary>What the arc on the main screen says, and the digits under it (DESIGN.md, "The Span").</summary>
public class SpanTests
{
    private static readonly bool[] None = [];

    private static SpanState Of(string state, string? error = null, bool reconnecting = false, bool pairing = false, bool[]? phones = null) =>
        SpanState.Of(state, error, reconnecting, pairing, phones ?? None);

    [Fact]
    public void It_is_whole_only_while_connected()
    {
        Assert.Same(SpanState.Live, Of("Connected"));
        Assert.Same(SpanState.Reconnecting, Of("Connected", reconnecting: true));
        Assert.Same(SpanState.Off, Of("Idle"));
        Assert.Same(SpanState.Working, Of("Idle", pairing: true));
        Assert.Same(SpanState.Working, Of("Preparing"));
        Assert.Same(SpanState.Working, Of("Advertising"));
        // A phone that still says it is blocked is not in the way of a PC that has come past it.
        Assert.Same(SpanState.Live, Of("Connected", phones: [true]));
    }

    [Fact]
    public void It_is_blocked_only_when_no_phone_can_answer()
    {
        Assert.Same(SpanState.Ready, Of("Idle", phones: [false]));
        Assert.Same(SpanState.Blocked, Of("Idle", phones: [true]));
        Assert.Same(SpanState.Ready, Of("Idle", phones: [true, false]));
    }

    [Fact]
    public void An_error_with_no_way_is_a_broken_arc_and_any_other_has_something_in_the_way()
    {
        var words = File.ReadAllText(Path.Combine(SharedContracts.RepoRoot, "windows", "Relay.App", "ErrorWords.cs"));
        var codes = Regex.Matches(words, "\"(ERR_\\w+)\"").Select(m => m.Groups[1].Value).Distinct().ToList();
        Assert.True(codes.Count > 20, $"found only {codes.Count} codes");
        var broken = codes.Where(code => Of("Error", code) == SpanState.Broken).Order().ToList();
        Assert.Equal(
        [
            "ERR_CAMERA_DENIED", "ERR_CODE_AMBIGUOUS", "ERR_CODE_INVALID", "ERR_CODE_NOT_FOUND", "ERR_CONNECTION_LOST",
            "ERR_HOST_UNREACHABLE", "ERR_PHONE_STOPPED", "ERR_QR_INVALID", "ERR_QR_NEWER_VERSION", "ERR_USB_MANY_PHONES", "ERR_USB_NO_ADB",
            "ERR_USB_NO_PHONE", "ERR_USB_OTHER_PHONE", "ERR_WG_NO_HANDSHAKE", "ERR_WRONG_NETWORK",
        ], broken);
        Assert.All(codes.Except(broken), code => Assert.Same(SpanState.Failed, Of("Error", code)));
        // One the window found by itself, with the controller still idle.
        Assert.Same(SpanState.Failed, Of("Idle", "ERR_PHONE_REPLIES_BLOCKED", phones: [true]));
    }

    /// <summary>DESIGN.md: shape carries the state and colour repeats it. Only Blocked and Failed share a shape.</summary>
    [Fact]
    public void The_states_can_be_told_apart_without_colour()
    {
        var states = typeof(SpanState).GetFields(BindingFlags.Public | BindingFlags.Static)
            .ToDictionary(f => f.Name, f => (SpanState)f.GetValue(null)!);
        Assert.Equal(8, states.Count);
        var same = states.Where(s => s.Key != "Working") // it moves
            .GroupBy(s => (s.Value.To, s.Value.Again, s.Value.Gap, s.Value.Wall))
            .Where(g => g.Count() > 1).Select(g => string.Join(" ", g.Select(s => s.Key).Order()));
        Assert.Equal(["Blocked Failed"], same);
    }

    [Fact]
    public void A_piece_of_the_arc_lies_on_the_arc()
    {
        // Ends and crown of M24,168 C24,-20 296,-20 296,168.
        var whole = SpanArc.Piece(0, 1);
        Assert.Equal((24.0, 168.0), (whole[0].X, whole[0].Y));
        Assert.Equal((296.0, 168.0), (whole[3].X, whole[3].Y));
        var half = SpanArc.Piece(0, 0.5);
        Assert.Equal(160, half[3].X, 1);
        Assert.Equal(27, half[3].Y, 1);
        // Two halves meet, and one is the other's mirror image.
        var rest = SpanArc.Piece(0.5, 1);
        Assert.Equal(half[3], rest[0]);
        Assert.Equal(320 - half[1].X, rest[2].X, 1);
        Assert.Equal(half[1].Y, rest[2].Y, 1);
    }

    [Theory]
    [InlineData("4.2", "۴٫۲")]
    [InlineData("0:42:10", "۰:۴۲:۱۰")]
    [InlineData("312", "۳۱۲")]
    public void A_measured_value_is_in_the_readers_digits(string latin, string persian)
    {
        Assert.Equal(persian, Digits.Persian(latin));
        Assert.Equal(latin, Digits.Latin(persian));
    }

    [Fact]
    public void A_code_typed_with_a_persian_or_arabic_keyboard_is_the_code()
    {
        Assert.Equal("42", LanDiscovery.NormalizeCode(Digits.Latin("۴۲")));
        Assert.Equal("42", LanDiscovery.NormalizeCode(Digits.Latin("٤٢")));
        Assert.Equal(string.Empty, Digits.Latin(null));
    }
}
