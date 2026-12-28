using System.Diagnostics;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Relay.App.Services;
using Relay.Core;
using Windows.UI;
using Shape = Microsoft.UI.Xaml.Shapes.Path;

namespace Relay.App.Controls;

/// <summary>
/// The Span (DESIGN.md): the launcher icon's arc, with the phone under one foot and the PC under
/// the other, drawn in the state the connection is in. When that changes it draws the difference,
/// from where it is. It is decoration to a screen reader: the state word beside it says the same.
/// </summary>
public sealed class Span : Grid
{
    private static readonly TimeSpan Change = TimeSpan.FromMilliseconds(420);
    private const double CrossingMs = 1600;

    private readonly Canvas _canvas = new();
    private readonly Piece _nearEdge, _nearHollow, _farEdge, _farHollow, _lit, _again, _crossing;
    private readonly Line _wall = new() { StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round };
    private FontIcon? _phone, _pc;

    private readonly record struct Drawn(double To, double Again, double Gap, double Wall, Color Lit);

    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private SpanState? _state;
    private Drawn _from, _now, _target;
    private TimeSpan _began;
    private bool _running;

    /// <summary>The small copy beside the state word. Heavier, or it would be a hair.</summary>
    public bool Small { get; set; }

    public Span()
    {
        AutomationProperties.SetAccessibilityView(this, AccessibilityView.Raw);
        IsHitTestVisible = false;
        Children.Add(_canvas);
        (_nearEdge, _nearHollow, _farEdge, _farHollow) = (new(_canvas), new(_canvas), new(_canvas), new(_canvas));
        (_lit, _again, _crossing) = (new(_canvas), new(_canvas), new(_canvas));
        _canvas.Children.Add(_wall);
        SizeChanged += (_, _) => { if (_state is not null) Draw(); };
        Unloaded += (_, _) => Run(false);
        Loaded += (_, _) => { if (_state == SpanState.Working) Run(Motion.Enabled); };
    }

    public void Show(SpanState state)
    {
        if (_state == state) return;
        var first = _state is null;
        _state = state;
        // The small one's bar is thicker, so it needs more room.
        var gap = Small && state.Wall ? 0.34 : state.Gap;
        _target = new Drawn(
            state.Wall ? gap : state.To, state.Again, gap, state.Wall ? 1 : 0,
            Ink(state == SpanState.Live ? "AccentBrush" : state == SpanState.Reconnecting ? "WarnBrush" : "ReadyBrush"));
        // The bar keeps its colour while it leaves.
        if (state.Wall) _wall.Stroke = Brush(state == SpanState.Failed ? "BadBrush" : "WarnBrush");
        _began = _clock.Elapsed;
        _from = _now;
        if (first || !Motion.Enabled) _from = _now = _target;
        Run(Motion.Enabled && (!first || state == SpanState.Working));
        Draw();
    }

    private void Run(bool on)
    {
        if (on == _running) return;
        _running = on;
        if (on) CompositionTarget.Rendering += OnFrame; else CompositionTarget.Rendering -= OnFrame;
    }

    private void OnFrame(object? sender, object e)
    {
        var part = (_clock.Elapsed - _began) / Change;
        var k = SpanArc.Decelerate(part);
        double Mix(double a, double b) => a + (b - a) * k;
        byte Tint(byte a, byte b) => (byte)Math.Round(Mix(a, b));
        _now = part >= 1 ? _target : new Drawn(
            Mix(_from.To, _target.To), Mix(_from.Again, _target.Again), Mix(_from.Gap, _target.Gap), Mix(_from.Wall, _target.Wall),
            Color.FromArgb(255, Tint(_from.Lit.R, _target.Lit.R), Tint(_from.Lit.G, _target.Lit.G), Tint(_from.Lit.B, _target.Lit.B)));
        if (part >= 1 && _state != SpanState.Working) Run(false);
        Draw();
    }

    private void Draw()
    {
        if (ActualWidth <= 0) return;
        var unit = ActualWidth / SpanArc.Box;
        // How wide the band is, the line around an empty way, and the bar; and the first thing drawn.
        var (band, line, wall, top) = Small ? (52.0, 13.0, 40.0, -20.0) : (28.0, 2.0, 12.0, -4.0);
        _canvas.Height = (Small ? 215 : 190) * unit;

        // A way that is there and carries nothing: a line around the ground itself.
        void Hollow(Piece edge, Piece hollow, double from, double to)
        {
            edge.Draw(from, to, band, unit, top, Brush("EdgeBrush"));
            hollow.Draw(from, to, band - 2 * line, unit, top, Brush("GroundBrush"));
        }
        var whole = _now.Gap > 0.499;
        var empty = _now.To < 1;
        Hollow(_nearEdge, _nearHollow, 0, !empty ? 0 : whole ? 1 : _now.To < _now.Gap ? _now.Gap : 0);
        Hollow(_farEdge, _farHollow, 1 - _now.Gap, empty && !whole ? 1 : 0);
        var lit = new SolidColorBrush(_now.Lit);
        _lit.Draw(0, _now.To, band, unit, top, lit);
        _again.Draw(_now.Again, 1, band, unit, top, lit);

        // The one loop. With animation off it stands still at the crown.
        var head = Motion.Enabled ? (_clock.Elapsed - _began).TotalMilliseconds % CrossingMs / CrossingMs * 1.25 : 0.625;
        _crossing.Draw(Math.Max(head - 0.25, 0), _state == SpanState.Working ? Math.Min(head, 1) : 0, band, unit, top, Brush("AccentBrush"));

        _wall.Visibility = _now.Wall > 0 ? Visibility.Visible : Visibility.Collapsed;
        _wall.StrokeThickness = wall * unit;
        _wall.X1 = _wall.X2 = 160 * unit;
        _wall.Y1 = (2 - top) * unit;
        _wall.Y2 = (2 - top + 50 * _now.Wall) * unit;

        if (Small) return;
        if (_phone is null) AddFeet();
        // The middle of each picture is the middle of its foot.
        _phone!.Margin = new Thickness(24 * unit - 12, 0, 0, 0);
        _pc!.Margin = new Thickness(0, 0, 24 * unit - 12, 0);
        _phone.Foreground = Brush(_state == SpanState.Off || _state == SpanState.Working || _state == SpanState.Broken ? "MutedBrush" : "InkBrush");
        _pc.Foreground = Brush(_state == SpanState.Live || _state == SpanState.Reconnecting ? "InkBrush" : "MutedBrush");
    }

    private void AddFeet()
    {
        FontIcon Foot(string glyph, HorizontalAlignment side) => new()
        {
            Glyph = glyph, FontSize = 20, Width = 24, Height = 24, HorizontalAlignment = side,
        };
        RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        RowSpacing = 8;
        _phone = Foot("\uE8EA", HorizontalAlignment.Left);
        _pc = Foot("\uE7F8", HorizontalAlignment.Right);
        foreach (var foot in new[] { _phone, _pc })
        {
            SetRow(foot, 1);
            Children.Add(foot);
        }
    }

    private static Brush Brush(string key) => (Brush)Application.Current.Resources[key];

    private static Color Ink(string key) => ((SolidColorBrush)Brush(key)).Color;

    /// <summary>One stroke along part of the arc.</summary>
    private sealed class Piece
    {
        private readonly PathFigure _figure = new();
        private readonly BezierSegment _curve = new();
        private readonly Shape _path;

        public Piece(Canvas canvas)
        {
            _figure.Segments.Add(_curve);
            _path = new Shape
            {
                Data = new PathGeometry { Figures = { _figure } },
                StrokeStartLineCap = PenLineCap.Round,
                StrokeEndLineCap = PenLineCap.Round,
            };
            canvas.Children.Add(_path);
        }

        public void Draw(double from, double to, double width, double unit, double top, Brush stroke)
        {
            _path.Visibility = to - from < 0.002 ? Visibility.Collapsed : Visibility.Visible;
            if (to - from < 0.002) return;
            var points = SpanArc.Piece(from, to);
            Windows.Foundation.Point At(int i) => new(points[i].X * unit, (points[i].Y - top) * unit);
            (_figure.StartPoint, _curve.Point1, _curve.Point2, _curve.Point3) = (At(0), At(1), At(2), At(3));
            _path.StrokeThickness = width * unit;
            _path.Stroke = stroke;
        }
    }
}
