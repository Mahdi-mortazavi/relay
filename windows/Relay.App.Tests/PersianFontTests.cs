using System.Security.Cryptography;
using System.Text.RegularExpressions;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// The typeface may be given away only together with its licence, unchanged (SIL OFL 1.1). Windows
/// ships the files of the Android app. Whether they are in the installed folder is asked in CI, in
/// windows-app-e2e.ps1.
/// </summary>
public class PersianFontTests
{
    [Fact]
    public void The_font_travels_with_its_licence_and_both_are_as_published()
    {
        var app = Path.Combine(SharedContracts.RepoRoot, "windows", "Relay.App");
        var project = File.ReadAllText(Path.Combine(app, "Relay.App.csproj"));
        var include = Regex.Match(project, "<Content Include=\"([^\"]*\\\\fonts\\\\\\*)\" Link=\"Assets\\\\Fonts\\\\");
        Assert.True(include.Success, "Relay.App.csproj no longer takes the whole fonts folder.");

        var fonts = Path.GetFullPath(Path.Combine(app, include.Groups[1].Value.TrimEnd('*').Replace('\\', Path.DirectorySeparatorChar)));
        var files = Directory.EnumerateFiles(fonts).ToDictionary(
            f => Path.GetFileName(f), f => Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(f))).ToLowerInvariant());
        Assert.Equal(new Dictionary<string, string>
        {
            ["Estedad[wght].ttf"] = "1b3cce8b11425201912e7b3311d08ac2b10211c86335a1e205ac31319cac0e85",
            ["OFL.txt"] = "b0672e6521cd32ca77db2127e23c134719efb0e5d0cf11c2dfc2b23d05b365ce",
        }, files);

        // No copy of its own, where nobody would look for the licence.
        Assert.DoesNotContain(Directory.EnumerateFiles(Path.Combine(app, "Assets"), "*.*", SearchOption.AllDirectories),
            f => Path.GetExtension(f) is ".ttf" or ".otf" or ".woff" or ".woff2");
        Assert.Contains("ms-appx:///Assets/Fonts/Estedad[wght].ttf#Estedad", File.ReadAllText(Path.Combine(app, "MainWindow.Layout.cs")));
    }
}
