using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Relay.App.Services;

namespace Relay.App;

/// <summary>What the language and the size of the text change: typefaces, line heights, and what stands beside what.</summary>
public sealed partial class MainWindow
{
    /// <summary>The page is 332 wide. Below 15 text-heights of width, things that stand side by side stack.</summary>
    private static bool Crowded => 332 / (14 * SystemPreferences.TextScale) < 15;

    /// <summary>Estedad travels with Relay, and its OFL.txt beside it. The system's own faces do the rest.</summary>
    private static readonly FontFamily PersianFace =
        new("ms-appx:///Assets/Fonts/Estedad[wght].ttf#Estedad, Segoe UI Variable, Segoe UI");

    private void LayOut()
    {
        var crowded = Crowded;
        // Large words do not fit inside the arc long before the rest gets crowded.
        var under = SystemPreferences.TextScale > 1.2;

        // The state word keeps its place in the header; the name and the small Span give way.
        TitleText.Visibility = Show(_page is null && !crowded);
        SmallSpan.Visibility = Show(!crowded);

        BigSpan.Width = crowded ? 200 : ReferenceEquals(_visiblePanel, ConnectedPanel) && !under ? 260 : 216;
        ConnectedText.Visibility = Show(ReferenceEquals(_visiblePanel, ConnectedPanel));
        Grid.SetRow(ConnectedText, under ? 1 : 0);
        ConnectedText.Margin = under ? new Thickness(0, 12, 0, 0) : new Thickness(0, 0, 0, 32);
        ConnectedText.MaxWidth = under ? double.PositiveInfinity : 168;
        // Four lines of a very long name would reach the band.
        ConnectedText.MaxLines = under ? 0 : 3;
        ConnectedText.TextTrimming = under ? TextTrimming.None : TextTrimming.CharacterEllipsis;

        Grid.SetRow(UpColumn, crowded ? 1 : 0);
        Grid.SetColumn(UpColumn, crowded ? 0 : 1);
        UpColumn.Padding = new Thickness(crowded ? 0 : 24, 0, 0, 0);
        UpColumn.BorderThickness = new Thickness(crowded ? 0 : 1, 0, 0, 0);
        foreach (var column in new FrameworkElement[] { (FrameworkElement)Speeds.Children[0], UpColumn })
        {
            Grid.SetColumnSpan(column, crowded ? 2 : 1);
        }

        var both = ErrorSecondButton.Visibility == Visibility.Visible && !crowded;
        Grid.SetColumnSpan(ErrorSecondButton, both ? 1 : 2);
        Grid.SetColumnSpan(ErrorDismissButton, both ? 1 : 2);
        Grid.SetColumn(ErrorDismissButton, both ? 1 : 0);
        Grid.SetRow(ErrorDismissButton, both || ErrorSecondButton.Visibility != Visibility.Visible ? 0 : 1);
    }

    /// <summary>
    /// Gives everything under an element the typeface and the line height of the language. English
    /// keeps the face Windows chooses. Persian letters need taller lines.
    /// </summary>
    private static void Typeset(UIElement? element)
    {
        // A code, an address and the log keep the face their style gave them.
        static bool Mono(FontFamily face) => face.Source.StartsWith("Cascadia", StringComparison.Ordinal);
        var face = Strings.IsPersian ? PersianFace : FontFamily.XamlAutoFontFamily;
        switch (element)
        {
            case TextBlock text:
                if (Mono(text.FontFamily)) return;
                text.FontFamily = face;
                var title = text.FontSize >= 16;
                text.LineHeight = text.FontSize * (Strings.IsPersian ? title ? 1.45 : 1.7 : title ? 1.25 : 1.5);
                return;
            case Border border:
                Typeset(border.Child);
                return;
            case Panel panel:
                foreach (var child in panel.Children) Typeset(child);
                return;
            case Control control:
                if (!Mono(control.FontFamily)) control.FontFamily = face;
                if (control is Expander expander) Typeset(expander.Header as UIElement);
                if (control is ContentControl { Content: UIElement content }) Typeset(content);
                return;
        }
    }

    /// <summary>What a row of a list says: a name, a line about it, and the mark that it leads somewhere.</summary>
    private static Grid RowContent(string name, string? about = null, string? glyph = null)
    {
        var words = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        words.Children.Add(Text("NameText", name));
        if (about is not null) words.Children.Add(Text("HintText", about));
        var chevron = new FontIcon
        {
            Glyph = "\uE76C", FontSize = 12, MirroredWhenRightToLeft = true,
            Foreground = (Brush)Application.Current.Resources["MutedBrush"],
        };
        var row = Sides(words, chevron);
        if (glyph is null) return row;
        // In a column of its own, so that the names of all the rows start at one line.
        row.ColumnDefinitions.Insert(0, new ColumnDefinition { Width = new GridLength(20) });
        Grid.SetColumn(words, 1);
        Grid.SetColumn(chevron, 2);
        row.Children.Insert(0, Silent(new FontIcon
        {
            Glyph = glyph, FontSize = 18, VerticalAlignment = VerticalAlignment.Center,
            Foreground = (Brush)Application.Current.Resources["Ink2Brush"],
        }));
        return row;
    }

    /// <summary>One thing at the start, taking the room there is, and one at the end.</summary>
    private static Grid Sides(FrameworkElement start, FrameworkElement end)
    {
        var row = new Grid { ColumnSpacing = 16 };
        row.ColumnDefinitions.Add(new ColumnDefinition());
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        Grid.SetColumn(end, 1);
        row.Children.Add(start);
        row.Children.Add(end);
        return row;
    }

    private static TextBlock Text(string style, string text = "") =>
        new() { Style = (Style)Application.Current.Resources[style], Text = text };

    /// <summary>Said already by the name of the control beside it, so a screen reader passes over it.</summary>
    private static T Silent<T>(T element) where T : UIElement
    {
        AutomationProperties.SetAccessibilityView(element, AccessibilityView.Raw);
        return element;
    }
}
