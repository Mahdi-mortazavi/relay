using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// Styles/Tokens.xaml is shared/design-tokens.json. The same accent once had three values at once
/// before anyone noticed by reading. Android has the same test, over the same pairs.
/// </summary>
public class DesignTokensTests
{
    private static readonly string AppDir = Path.Combine(SharedContracts.RepoRoot, "windows", "Relay.App");
    private static readonly string Xaml = File.ReadAllText(Path.Combine(AppDir, "Styles", "Tokens.xaml"));
    private static readonly JsonElement Tokens = SharedContracts.Json("design-tokens.json").RootElement;

    private static readonly Dictionary<string, string> Dark = Tokens.GetProperty("color").GetProperty("dark")
        .EnumerateObject().Where(p => !p.Name.StartsWith('$')).ToDictionary(p => p.Name, p => p.Value.GetString()!);

    [Fact]
    public void The_colours_are_the_dark_tokens()
    {
        var brushes = Regex.Matches(Xaml, "<SolidColorBrush x:Key=\"(\\w+)Brush\" Color=\"(#[0-9A-F]+)\"")
            .ToDictionary(m => char.ToLowerInvariant(m.Groups[1].Value[0]) + m.Groups[1].Value[1..], m => m.Groups[2].Value);
        Assert.Equal(Dark.OrderBy(p => p.Key), brushes.OrderBy(p => p.Key));
        Assert.All(Dark.Values, colour => Assert.Matches("^#[0-9A-F]{6}$", colour)); // opaque
    }

    /// <summary>WinUI animates these as colours, and a brush in their place draws nothing.</summary>
    [Fact]
    public void The_switch_states_are_colours_and_each_is_the_token_it_names()
    {
        var states = Regex.Matches(Xaml, "<Color x:Key=\"(\\w+)\">(#[0-9A-F]{6})</Color> <!-- (\\w+) -->").ToList();
        Assert.Equal(
            new[] { "FillOffDisabled", "FillOffPointerOver", "FillOffPressed", "StrokeOffDisabled", "StrokeOffPointerOver", "StrokeOffPressed" }
                .Select(state => "ToggleSwitch" + state),
            states.Select(m => m.Groups[1].Value).Order());
        Assert.All(states, m => Assert.Equal(Dark[m.Groups[3].Value.ToLowerInvariant()], m.Groups[2].Value));
    }

    [Fact]
    public void No_other_file_has_a_colour_of_its_own()
    {
        var offenders = Directory.EnumerateFiles(AppDir, "*.*", SearchOption.AllDirectories)
            .Where(f => f.EndsWith(".xaml") || f.EndsWith(".cs"))
            .Where(f => !f.EndsWith("Tokens.xaml") && !f.Contains($"{Path.DirectorySeparatorChar}obj{Path.DirectorySeparatorChar}"))
            .Where(f => Regex.IsMatch(File.ReadAllText(f), "\"#[0-9A-Fa-f]{6,8}\""))
            .Select(Path.GetFileName);
        Assert.Empty(offenders);
    }

    [Fact]
    public void The_sizes_and_corners_are_the_tokens_for_windows()
    {
        double Named(string key) => double.Parse(
            Regex.Match(Xaml, $"x:Key=\"{key}\">([0-9.]+)<").Groups[1].Value, CultureInfo.InvariantCulture);

        foreach (var step in Tokens.GetProperty("typography").GetProperty("windowsScale").EnumerateObject())
        {
            Assert.Equal(step.Value.GetProperty("size").GetDouble(), Named("Size" + char.ToUpperInvariant(step.Name[0]) + step.Name[1..]));
        }
        var radius = Tokens.GetProperty("radius");
        Assert.Equal(radius.GetProperty("windowsControl").GetDouble(), Named("ControlCorner"));
        Assert.Equal(radius.GetProperty("windowsPanel").GetDouble(), Named("PanelCorner"));
        Assert.Equal(radius.GetProperty("windowsCaptionButton").GetDouble(), Named("CaptionButtonCorner"));
    }

    /// <summary>The pairs of the table in DESIGN.md: 4.5:1 for text, 3:1 for a shape that says something.</summary>
    [Theory]
    [InlineData("ink", "ground panel well track warnSoft", 4.5)]
    [InlineData("ink2", "ground panel well", 4.5)]
    [InlineData("muted", "ground panel well", 4.5)]
    [InlineData("accent", "ground panel well", 4.5)]
    [InlineData("accentInk", "accent", 4.5)]
    [InlineData("warn", "ground panel", 4.5)]
    [InlineData("bad", "ground panel", 4.5)]
    [InlineData("edge", "ground panel well", 3)]
    [InlineData("ready", "ground", 3)]
    public void Every_pair_that_is_drawn_can_be_read(string front, string grounds, double least)
    {
        foreach (var ground in grounds.Split(' '))
        {
            var (a, b) = (Luminance(Dark[front]), Luminance(Dark[ground]));
            var ratio = (Math.Max(a, b) + 0.05) / (Math.Min(a, b) + 0.05);
            Assert.True(ratio >= least, $"{front} on {ground} is {ratio:F2}:1");
        }
    }

    private static double Luminance(string colour)
    {
        double Channel(int at)
        {
            var s = Convert.ToInt32(colour.Substring(at, 2), 16) / 255.0;
            return s <= 0.03928 ? s / 12.92 : Math.Pow((s + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * Channel(1) + 0.7152 * Channel(3) + 0.0722 * Channel(5);
    }

    /// <summary>
    /// A key that no dictionary has is found out only when the window is built, which no test here
    /// does, and then the window does not open.
    /// </summary>
    [Fact]
    public void Every_resource_that_is_asked_for_exists()
    {
        var sources = Directory.EnumerateFiles(AppDir, "*.*", SearchOption.AllDirectories)
            .Where(f => (f.EndsWith(".xaml") || f.EndsWith(".cs")) && !f.Contains($"{Path.DirectorySeparatorChar}obj{Path.DirectorySeparatorChar}"))
            .Select(File.ReadAllText).ToList();
        var defined = Regex.Matches(Xaml, "x:Key=\"(\\w+)\"").Select(m => m.Groups[1].Value).ToHashSet();
        var asked = sources.SelectMany(s => Regex.Matches(s, "\\{StaticResource (\\w+)\\}|ResourceKey=\"(\\w+)\"|(?:ThemeBrush\\(|Resources\\[|\\bText\\()\"(\\w+)\"")
            .Select(m => m.Groups[1].Value + m.Groups[2].Value + m.Groups[3].Value)).ToHashSet();
        // And the ones that are chosen between: both arms end in one of these.
        asked.UnionWith(sources.SelectMany(s => Regex.Matches(s, "(?<!Property=|x:Name=)\"(\\w+(?:Brush|Button))\"").Select(m => m.Groups[1].Value)));
        Assert.True(asked.Count > 25, $"found only {asked.Count}: this test is reading the wrong shape");
        Assert.Empty(asked.Except(defined));
    }
}
