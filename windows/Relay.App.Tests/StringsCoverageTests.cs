using System.Text.RegularExpressions;
using Xunit;

namespace Relay.App.Tests;

/// <summary>
/// Every string the window asks for must exist in both languages.
///
/// <see cref="Relay.App.Strings"/> falls back to the key itself when it has no
/// entry, which is the right behaviour at runtime — a missing word must never
/// be able to fault an unpackaged window — and a silent one. Six keys shipped
/// missing: someone who typed a code no phone was answering was told
/// "CodeNoDevice", and the error surface underneath it said "ErrCodeNotFound".
/// Nothing crashed, no test failed, and the app spoke to the user in
/// identifiers.
///
/// This reads the sources rather than calling the class: Relay.App is a WinUI
/// application project and cannot be referenced from a plain test assembly, so
/// the choice is a source-level check or no check at all.
/// </summary>
public class StringsCoverageTests
{
    private static readonly string AppDir =
        Path.Combine(SharedContracts.RepoRoot, "windows", "Relay.App");

    private static readonly string StringsSource =
        File.ReadAllText(Path.Combine(AppDir, "Strings.cs"));

    /// <summary>Keys passed to <c>Strings.Get("…")</c> or <c>Strings.Format("…", …)</c> anywhere in the app.</summary>
    private static IEnumerable<string> RequestedKeys()
    {
        foreach (var file in Directory.EnumerateFiles(AppDir, "*.cs", SearchOption.AllDirectories))
        {
            var source = File.ReadAllText(file);
            foreach (Match m in Regex.Matches(source, """Strings\.(?:Get\("([A-Za-z0-9_]+)"\)|Format\("([A-Za-z0-9_]+)",)"""))
            {
                // Format keys too: a formatted string with no entry falls back
                // to its key exactly as a plain one does (docs/ux-audit.md G-3).
                yield return m.Groups[1].Success ? m.Groups[1].Value : m.Groups[2].Value;
            }

            // ApplyError names its title, body and button keys in a switch arm
            // rather than at a Get call, so they are invisible to the rule
            // above — and they are exactly the keys that shipped missing.
            // Anchored on the error code so this can only ever read that one
            // switch, default arm included.
            foreach (Match m in Regex.Matches(
                         source,
                         """(?:"ERR_[A-Z0-9_]+"|^\s*_)\s*=>\s*\(\s*(?:\(string\??\))?"([A-Za-z0-9_]+)",\s*(?:\(string\??\))?"([A-Za-z0-9_]+)",\s*(?:\(string\??\))?(?:"([A-Za-z0-9_]+)"|null)\s*\)""",
                         RegexOptions.Multiline))
            {
                yield return m.Groups[1].Value;
                yield return m.Groups[2].Value;
                if (m.Groups[3].Success) yield return m.Groups[3].Value;
            }
        }
    }

    /// <summary>The keys defined in one of the two dictionaries in Strings.cs.</summary>
    private static HashSet<string> DefinedIn(string language)
    {
        var start = StringsSource.IndexOf($"Dictionary<string, string> {language} = new()", StringComparison.Ordinal);
        Assert.True(start >= 0, $"Strings.cs has no {language} dictionary — this test is reading the wrong shape.");

        var end = StringsSource.IndexOf("\n    };", start, StringComparison.Ordinal);
        Assert.True(end > start, $"Could not find the end of the {language} dictionary.");

        var body = StringsSource[start..end];
        return Regex.Matches(body, """\["([A-Za-z0-9_]+)"\]\s*=""")
            .Select(m => m.Groups[1].Value)
            .ToHashSet();
    }

    /// <summary>The sources of the app without the store itself, and of Core, which hands keys to it.
    /// Not the picture harness: a string only it asks for is on no screen.</summary>
    private static string Sources(string project) => string.Join('\n',
        Directory.EnumerateFiles(Path.Combine(SharedContracts.RepoRoot, "windows", project), "*.cs", SearchOption.AllDirectories)
            .Where(f => !f.EndsWith("Strings.cs") && !f.EndsWith("MainWindow.Screens.cs") && !f.Contains($"{Path.DirectorySeparatorChar}obj{Path.DirectorySeparatorChar}"))
            .Select(File.ReadAllText));

    private static Dictionary<string, string> Texts(string language)
    {
        var start = StringsSource.IndexOf($"Dictionary<string, string> {language} = new()", StringComparison.Ordinal);
        var end = StringsSource.IndexOf("\n    };", start, StringComparison.Ordinal);
        return Regex.Matches(StringsSource[start..end], """\["(\w+)"\]\s*=\s*"((?:[^"\\]|\\.)*)",""")
            .ToDictionary(m => m.Groups[1].Value, m => Regex.Unescape(m.Groups[2].Value));
    }

    /// <summary>
    /// A PC that cannot get in is most often kept out by the phone's VPN, and "it failed"
    /// told people nothing. Each of these names it and leads to VPN help, and VPN help names
    /// each way past it.
    /// </summary>
    [Theory]
    [InlineData("ERR_PHONE_REPLIES_BLOCKED", "ErrPhoneRepliesBlocked", true)]
    [InlineData("ERR_PHONE_SEEN_NOT_REACHED", "ErrPhoneSeenNotReached", true)]
    [InlineData("ERR_WG_NO_HANDSHAKE", "ErrWgNoHandshake", false)]
    [InlineData("ERR_HOST_UNREACHABLE", "ErrHostUnreachable", false)]
    [InlineData("ERR_CODE_NOT_FOUND", "ErrCodeNotFound", false)]
    public void A_phone_that_cannot_be_reached_has_its_VPN_named(string code, string key, bool first)
    {
        Assert.Contains("VPN", Texts("En")[key]);
        Assert.Contains("VPN", Texts("Fa")[key]);

        var words = File.ReadAllText(Path.Combine(AppDir, "ErrorWords.cs"));
        var second = words.IndexOf("string? Second(string code)", StringComparison.Ordinal);
        Assert.True(second > 0, "ErrorWords has no Second any more: this test is reading the wrong shape.");
        var (table, action) = first ? (words[..second], "ErrVpnHelpKnown") : (words[second..], "ErrVpnHelp");
        Assert.Matches($"\"{code}\"[^;]*?=>[^;]*?\"{action}\"", table);
        // The arm of this very code, not a later one.
        var arm = table[table.IndexOf($"\"{code}\"", StringComparison.Ordinal)..];
        Assert.Contains($"\"{action}\"", arm[..arm.IndexOf(",\n", StringComparison.Ordinal)]);
    }

    [Theory]
    [InlineData("En")]
    [InlineData("Fa")]
    public void VPN_help_names_every_way_past_it(string language)
    {
        var help = string.Join('\n', Texts(language).Where(t => t.Key.StartsWith("Vpn")).Select(t => t.Value)).Replace('\u00A0', ' ');
        Assert.All(new[] { "VPN", "LAN access", "USB debugging", "Shizuku" }, word => Assert.Contains(word, help));
        // And the page shows each of them.
        Assert.All(Texts(language).Keys.Where(k => k.StartsWith("Vpn")), key => Assert.Contains($"\"{key}\"", Sources("Relay.App")));
    }

    /// <summary>
    /// Most keys of Settings reach Strings through a helper, where the scan for Strings.Get is blind.
    /// Anything that is shaped like a key has to be one, and every key has to be asked for.
    /// </summary>
    [Fact]
    public void Every_key_held_in_a_variable_exists_and_every_string_is_on_some_screen()
    {
        var english = DefinedIn("En");
        var literals = Regex.Matches(Sources("Relay.App") + Sources("Relay.Core"), "\"([A-Z][A-Za-z0-9]+)\"").Select(m => m.Groups[1].Value).ToHashSet();
        var prefixes = "Advanced|Settings?|Vpn|Err|Busy|Idle|Code|Status|Feature|Link|Notify|Unit|Stat|Language|Licences|Tray|Check";
        var shaped = literals.Where(l => Regex.IsMatch(l, $"^(?:{prefixes})[A-Z]\\w*$")).ToList();
        Assert.True(shaped.Count > 100, $"found only {shaped.Count} keys: this test is reading the wrong shape");
        Assert.Empty(shaped.Except(english));
        Assert.Empty(english.Except(literals));
    }

    [Fact]
    public void The_two_languages_take_the_same_values()
    {
        var persian = Texts("Fa");
        static string Holes(string text) => string.Join(' ', Regex.Matches(text, @"\{\d\}").Select(m => m.Value).Order());
        var different = Texts("En").Where(t => Holes(t.Value) != Holes(persian[t.Key])).Select(t => t.Key);
        Assert.Empty(different);
    }

    /// <summary>An explanation is on the page and never only in a tooltip, and what is on by default is said.</summary>
    [Fact]
    public void Every_option_says_what_it_is_for_and_what_its_default_is()
    {
        var page = File.ReadAllText(Path.Combine(AppDir, "MainWindow.Settings.cs"));
        var options = Regex.Matches(page, """(?:AddOption|AddSwitch|AddField)\("(\w+)",\s*(?:null|"(\w+)"),\s*"(\w+)",""");
        Assert.Equal(
        [
            "AdvancedAllowDiscovery", "AdvancedAutoUpdate", "AdvancedBlockLan", "AdvancedBlockUdp", "AdvancedCustomDns", "AdvancedExcludeCidrs", "AdvancedIpv6",
            "AdvancedKillSwitch", "AdvancedLeakBlock", "AdvancedPermissionOnce", "AdvancedPersistKillSwitch", "AdvancedStartup", "LanguageTitle",
        ], options.Select(m => m.Groups[1].Value).Order(StringComparer.Ordinal));
        Assert.All(options, m => Assert.EndsWith("Hint", m.Groups[3].Value));
        Assert.DoesNotContain("ToolTipService", page);
        // Three places build a row, and each gives it its default.
        Assert.Equal(3, Regex.Matches(page, @"option\.Default\(").Count);
    }

    /// <summary>
    /// In a Persian sentence a Latin word, in quotes or not, then another in brackets, changes places with it
    /// unless a mark for the direction (U+200F) stands between them. A phrase in brackets that may
    /// not break has a no-break space.
    /// </summary>
    [Fact]
    public void Latin_words_keep_their_place_in_a_Persian_sentence()
    {
        var persian = Texts("Fa");
        Assert.Empty(persian.Where(t => Regex.IsMatch(t.Value, "[A-Za-z]»?،? ?[(«][A-Za-z]")).Select(t => t.Key));
        Assert.Empty(persian.Where(t => t.Value.Contains("(USB debugging)")).Select(t => t.Key));
        Assert.True(persian.Values.Count(t => t.Contains("(USB\u00A0debugging)")) >= 3);
    }

    [Fact]
    public void The_app_only_asks_for_strings_that_exist()
    {
        var requested = RequestedKeys().ToHashSet();
        Assert.NotEmpty(requested);

        var english = DefinedIn("En");
        var persian = DefinedIn("Fa");

        var missingEnglish = requested.Except(english).OrderBy(k => k).ToList();
        var missingPersian = requested.Except(persian).OrderBy(k => k).ToList();

        Assert.True(
            missingEnglish.Count == 0,
            "These keys are used but have no English text, so the user is shown the key:\n  " +
            string.Join("\n  ", missingEnglish));
        Assert.True(
            missingPersian.Count == 0,
            "These keys are used but have no Persian text, so a Persian Windows falls back to English:\n  " +
            string.Join("\n  ", missingPersian));
    }

    [Fact]
    public void The_two_languages_define_the_same_keys()
    {
        // A key present in only one dictionary is a half-translated app, and
        // Persian is not a second-class language here — the project ships to
        // people who read it first.
        var english = DefinedIn("En");
        var persian = DefinedIn("Fa");

        Assert.True(
            english.SetEquals(persian),
            "English-only: " + string.Join(", ", english.Except(persian).OrderBy(k => k)) +
            "\nPersian-only: " + string.Join(", ", persian.Except(english).OrderBy(k => k)));
    }

    [Fact]
    public void Every_link_name_a_beacon_can_produce_has_both_languages()
    {
        // These keys reach Strings.Get through a variable, so the scan above is
        // blind to them — the same blindness that let six error strings ship as
        // identifiers. They also come from Relay.Core rather than Relay.App,
        // which is the point: LanDiscovery.Device.LinkStringKey returns a key
        // and not the word "Wi-Fi" precisely so this check is possible.
        var core = File.ReadAllText(
            Path.Combine(SharedContracts.RepoRoot, "windows", "Relay.Core", "LanDiscovery.cs"));

        var start = core.IndexOf("LinkStringKey => Link switch", StringComparison.Ordinal);
        Assert.True(start >= 0, "LanDiscovery no longer has a LinkStringKey switch — this test is reading the wrong shape.");
        var end = core.IndexOf("};", start, StringComparison.Ordinal);
        Assert.True(end > start, "Could not find the end of the LinkStringKey switch.");

        var keys = Regex.Matches(core[start..end], @"""[a-z]+""\s*=>\s*""([A-Za-z0-9_]+)""")
            .Select(m => m.Groups[1].Value)
            .ToHashSet();
        Assert.NotEmpty(keys);

        var english = DefinedIn("En");
        var persian = DefinedIn("Fa");

        Assert.True(
            keys.IsSubsetOf(english),
            "A beacon can name a link with no English text: " + string.Join(", ", keys.Except(english)));
        Assert.True(
            keys.IsSubsetOf(persian),
            "A beacon can name a link with no Persian text: " + string.Join(", ", keys.Except(persian)));
    }

    [Fact]
    public void Every_reason_an_empty_list_can_give_has_both_languages()
    {
        // Same blindness, same shape: DiscoveryHealth.StringKey hands a key to
        // Strings.Get through a variable, so the literal scan cannot see any of
        // them. These are the sentences someone reads while nothing is
        // happening, which is the worst possible moment to render an identifier.
        var core = File.ReadAllText(
            Path.Combine(SharedContracts.RepoRoot, "windows", "Relay.Core", "DiscoveryHealth.cs"));

        var start = core.IndexOf("StringKey(State state) => state switch", StringComparison.Ordinal);
        Assert.True(start >= 0, "DiscoveryHealth no longer has a StringKey switch — this test is reading the wrong shape.");
        var end = core.IndexOf("};", start, StringComparison.Ordinal);
        Assert.True(end > start, "Could not find the end of the StringKey switch.");

        // Both arms: "State.X => \"Key\"" and the default "_ => \"Key\"".
        var keys = Regex.Matches(core[start..end], """=>\s*"([A-Za-z0-9_]+)""")
            .Select(m => m.Groups[1].Value)
            .ToHashSet();
        Assert.True(keys.Count >= 3, $"only found {keys.Count} key(s); the switch has three arms");

        var english = DefinedIn("En");
        var persian = DefinedIn("Fa");

        Assert.True(
            keys.IsSubsetOf(english),
            "An empty list can give a reason with no English text: " + string.Join(", ", keys.Except(english)));
        Assert.True(
            keys.IsSubsetOf(persian),
            "An empty list can give a reason with no Persian text: " + string.Join(", ", keys.Except(persian)));
    }

    [Fact]
    public void No_string_still_tells_the_user_to_look_for_an_eight_character_code()
    {
        // The phone shows two digits. A caption asking for eight characters in
        // front of it is not a smaller problem than a crash: it is read as
        // "these two apps are not the same product", and people stop there.
        // See /shared/pairing-beacon.md → Compatibility.
        var offenders = new List<string>();
        foreach (Match m in Regex.Matches(StringsSource, """\["([A-Za-z0-9_]+)"\]\s*=\s*"([^"]*)","""))
        {
            var key = m.Groups[1].Value;
            var text = m.Groups[2].Value;
            // CodeHintLong and the long-code hints are the fallback path and
            // are allowed to say eight — they are only ever shown after the
            // user says their phone shows a longer code.
            if (key is "CodeHintLong" or "CodeIncomplete" or "CodeBadChars" or "CodeChecksum") continue;
            if (text.Contains("8-character") || text.Contains("8 characters") ||
                text.Contains("۸ حرف") || text.Contains("8 حرف"))
            {
                offenders.Add($"{key}: {text}");
            }
        }

        Assert.True(offenders.Count == 0,
            "These strings still ask for the retired 8-character code:\n  " + string.Join("\n  ", offenders));
    }
}
