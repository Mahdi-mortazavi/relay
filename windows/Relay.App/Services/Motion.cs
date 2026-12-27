using Microsoft.UI.Composition;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Hosting;

namespace Relay.App.Services;

/// <summary>
/// The app's motion vocabulary, in one place.
///
/// Everything here is a spring, described by response (how long it takes to
/// cover most of the distance) and damping ratio (how much it overshoots).
/// Durations are derived from those, never picked by hand, so speed and
/// bounciness stay related the way physical movement does.
///
/// Every animation starts from the property's *current* value rather than a
/// fixed origin, so interrupting one mid-flight continues from where it visibly
/// is instead of snapping back and starting over.
///
/// Honors the system "animation effects" switch: with it off, everything below
/// becomes an instant state change. That setting is how a Windows user asks for
/// reduced motion, and it is a code path, not a preference we read and ignore.
/// </summary>
internal static class Motion
{
    /// <summary>False when the user has turned animation effects off in Windows.</summary>
    public static bool Enabled => SystemPreferences.AnimationsEnabled;

    // Response / damping pairs. Standard carries a page; Snappy is for feedback
    // that must feel attached to the pointer.
    private static readonly (double Response, double Damping) Standard = (0.42, 1.0);
    private static readonly (double Response, double Damping) Snappy = (0.25, 1.0);

    private static SpringVector3NaturalMotionAnimation SpringVector(
        Compositor compositor, (double Response, double Damping) spec)
    {
        var animation = compositor.CreateSpringVector3Animation();
        animation.Period = TimeSpan.FromSeconds(spec.Response / (2 * Math.PI));
        animation.DampingRatio = (float)spec.Damping;
        return animation;
    }

    /// <summary>
    /// Presses the element toward the pointer. Called on pointer-down so the
    /// response is immediate — feedback that waits for the click to complete
    /// reads as lag, however fast the rest of the interaction is.
    /// </summary>
    public static void PressDown(UIElement element)
    {
        if (!Enabled) return;
        var visual = ElementCompositionPreview.GetElementVisual(element);
        CenterOn(element, visual);
        var animation = SpringVector(visual.Compositor, Snappy);
        animation.FinalValue = new System.Numerics.Vector3(0.98f, 0.98f, 1f);
        visual.StartAnimation("Scale", animation);
    }

    /// <summary>Releases the press. Runs on pointer-up *and* on pointer-exit, so
    /// dragging off a control cannot leave it stuck down.</summary>
    public static void PressUp(UIElement element)
    {
        if (!Enabled) return;
        var visual = ElementCompositionPreview.GetElementVisual(element);
        CenterOn(element, visual);
        var animation = SpringVector(visual.Compositor, Snappy);
        animation.FinalValue = System.Numerics.Vector3.One;
        visual.StartAnimation("Scale", animation);
    }

    /// <summary>
    /// A page of Settings comes from the side it stands on: the end when going in, the start when
    /// going back. Translation and not Offset, which is the layout's own.
    /// </summary>
    public static void EnterPage(UIElement element, bool back)
    {
        if (!Enabled) return;
        ElementCompositionPreview.SetIsTranslationEnabled(element, true);
        var visual = ElementCompositionPreview.GetElementVisual(element);
        var slide = SpringVector(visual.Compositor, Standard);
        slide.InitialValue = new System.Numerics.Vector3(back ? -24 : 24, 0, 0);
        slide.FinalValue = System.Numerics.Vector3.Zero;
        visual.StartAnimation("Translation", slide);
    }

    /// <summary>
    /// A short horizontal shake for "that input is not valid". Deliberately the
    /// only non-spring motion in the app: rejection should feel mechanical,
    /// and it must not overshoot into looking playful.
    /// </summary>
    public static void Reject(UIElement element)
    {
        if (!Enabled) return;
        var visual = ElementCompositionPreview.GetElementVisual(element);
        var compositor = visual.Compositor;
        var shake = compositor.CreateVector3KeyFrameAnimation();
        shake.InsertKeyFrame(0.00f, System.Numerics.Vector3.Zero);
        shake.InsertKeyFrame(0.25f, new System.Numerics.Vector3(-7, 0, 0));
        shake.InsertKeyFrame(0.50f, new System.Numerics.Vector3(6, 0, 0));
        shake.InsertKeyFrame(0.75f, new System.Numerics.Vector3(-3, 0, 0));
        shake.InsertKeyFrame(1.00f, System.Numerics.Vector3.Zero);
        shake.Duration = TimeSpan.FromMilliseconds(320);
        visual.StartAnimation("Offset", shake);
    }

    /// <summary>
    /// Scales and grows around the element's middle instead of its top-left.
    /// Without this every transform pivots from the corner and the motion looks
    /// like it belongs to a different element.
    /// </summary>
    private static void CenterOn(UIElement element, Visual visual)
    {
        if (element is FrameworkElement fe && fe.ActualWidth > 0 && fe.ActualHeight > 0)
        {
            visual.CenterPoint = new System.Numerics.Vector3(
                (float)(fe.ActualWidth / 2), (float)(fe.ActualHeight / 2), 0f);
        }
    }
}
