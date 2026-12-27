namespace Relay.Core;

/// <summary>
/// What the Span says (DESIGN.md, "The Span"): the launcher icon's arc, between the phone and the
/// PC. It is lit up to <see cref="To"/> and again from <see cref="Again"/>, and the way itself is
/// missing between <see cref="Gap"/> and its mirror. All are parts of the arc's length.
/// </summary>
public sealed record SpanState(double To = 0, double Again = 1, double Gap = 0.5, bool Wall = false)
{
    public static readonly SpanState Off = new();
    public static readonly SpanState Ready = new(To: 0.5);
    public static readonly SpanState Working = new();
    public static readonly SpanState Live = new(To: 1);
    public static readonly SpanState Reconnecting = new(To: 0.36, Again: 0.64);
    public static readonly SpanState Blocked = new(To: 0.39, Gap: 0.39, Wall: true);
    public static readonly SpanState Failed = new(To: 0.39, Gap: 0.39, Wall: true);
    public static readonly SpanState Broken = new(Gap: 0.36);

    /// <summary>Blocked and Failed share a shape, so a state is itself and never its numbers.</summary>
    public bool Equals(SpanState? other) => ReferenceEquals(this, other);

    public override int GetHashCode() => System.Runtime.CompilerServices.RuntimeHelpers.GetHashCode(this);

    /// <summary>
    /// The errors where Relay knows that something stands between the phone and this PC. Any other
    /// is a way that is not there: a phone not found, a network lost, a code misread.
    /// </summary>
    private static readonly HashSet<string> InTheWay =
    [
        "ERR_PHONE_REPLIES_BLOCKED", "ERR_PHONE_SEEN_NOT_REACHED", "ERR_FIREWALL_BLOCKED",
        "ERR_FULL_MODE_NEEDS_QR", "ERR_PAIRING_DENIED", "ERR_PAIRING_VERSION",
        "ERR_USB_UNAUTHORIZED", "ERR_USB_DENIED", "ERR_USB_FORWARD_FAILED", "ERR_USB_NOT_SHARING",
        "ERR_PROXY_APPLY_FAILED", "ERR_ROLLBACK_INCOMPLETE", "ERR_WG_ELEVATION_DECLINED",
        "ERR_WG_ELEVATION_UNAVAILABLE", "ERR_WG_START_FAILED", "ERR_WG_LEAK_PROTECTION",
        "ERR_WG_LOCKDOWN_LEFT", "ERR_WG_ALREADY_RUNNING", "ERR_WG_STOP_FAILED",
    ];

    /// <param name="phones">The phones in the list, each with whether it says it cannot answer.</param>
    public static SpanState Of(string state, string? error, bool reconnecting, bool pairing, IReadOnlyCollection<bool> phones) =>
        error is not null ? InTheWay.Contains(error) ? Failed : Broken
        : state switch
        {
            "Connected" => reconnecting ? Reconnecting : Live,
            "Preparing" or "Advertising" => Working,
            "Error" => Broken,
            _ when pairing => Working,
            _ when phones.Count == 0 => Off,
            // One that can answer is enough: that is the one to click.
            _ => phones.All(blocked => blocked) ? Blocked : Ready,
        };
}

/// <summary>The arc itself: the icon's path, <c>M29.5,67 C29.5,33 78.5,33 78.5,67</c>, in a box 320 wide.</summary>
public static class SpanArc
{
    public const double Box = 320;

    public readonly record struct Point(double X, double Y);

    private static readonly Point[] Curve = [new(24, 168), new(24, -20), new(296, -20), new(296, 168)];

    /// <summary>The length up to each of 200 even steps of the curve's own parameter.</summary>
    private static readonly double[] Lengths = Measure();

    /// <summary>
    /// The part of the arc between two parts of its length, as the four points of a curve of its own.
    /// </summary>
    public static Point[] Piece(double from, double to)
    {
        double a = At(from), b = At(to);
        return [Blend(a, a, a), Blend(a, a, b), Blend(a, b, b), Blend(b, b, b)];
    }

    /// <summary>cubic-bezier(0, 0, 0.2, 1), "decelerate" in shared/design-tokens.json.</summary>
    public static double Decelerate(double x)
    {
        if (x is <= 0 or >= 1) return Math.Clamp(x, 0, 1);
        double low = 0, high = 1;
        for (var i = 0; i < 24; i++)
        {
            var t = (low + high) / 2;
            if (3 * (1 - t) * t * t * 0.2 + t * t * t < x) low = t; else high = t;
        }
        return 3 * (1 - low) * low * low + low * low * low;
    }

    private static double[] Measure()
    {
        var lengths = new double[201];
        var last = Curve[0];
        for (var i = 1; i < lengths.Length; i++)
        {
            var t = i / 200.0;
            var next = Blend(t, t, t);
            lengths[i] = lengths[i - 1] + Math.Sqrt(Math.Pow(next.X - last.X, 2) + Math.Pow(next.Y - last.Y, 2));
            last = next;
        }
        return lengths;
    }

    /// <summary>The curve's parameter where this part of its length ends.</summary>
    private static double At(double part)
    {
        var want = Math.Clamp(part, 0, 1) * Lengths[^1];
        var i = Array.FindIndex(Lengths, length => length >= want);
        if (i <= 0) return i < 0 ? 1 : 0;
        return (i - 1 + (want - Lengths[i - 1]) / (Lengths[i] - Lengths[i - 1])) / 200;
    }

    /// <summary>De Casteljau with a parameter of its own at each level, which is what cuts a piece out.</summary>
    private static Point Blend(double r, double s, double t)
    {
        static Point Mix(Point p, Point q, double k) => new(p.X + (q.X - p.X) * k, p.Y + (q.Y - p.Y) * k);
        var (a, b, c) = (Mix(Curve[0], Curve[1], r), Mix(Curve[1], Curve[2], r), Mix(Curve[2], Curve[3], r));
        return Mix(Mix(a, b, s), Mix(b, c, s), t);
    }
}
