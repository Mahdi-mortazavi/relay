package io.relay.app

import io.relay.app.ui.HomeCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every string this app shows exists in English *and* Persian.
 *
 * The rule is in CLAUDE.md and the Windows side has enforced it since six keys
 * shipped missing there — someone who typed a code no phone was answering was
 * told "CodeNoDevice". Android had the same rule and nothing checking it, which
 * is a worse position than Windows was in: a string present in `values/` and
 * absent from `values-fa/` compiles, runs, passes every test, and shows English
 * to someone reading Persian. The compiler catches the English half for free —
 * an unresolved `R.string.x` will not build — so the half worth writing down is
 * the other one.
 */
class StringsCoverageTest {

    private val english = File(resources, "values/strings.xml").readText(Charsets.UTF_8)
    private val persian = File(resources, "values-fa/strings.xml").readText(Charsets.UTF_8)

    @Test
    fun `the two languages define the same strings`() {
        assertEquals(
            "English-only: ${(names(english) - names(persian)).sorted()}\n" +
                "Persian-only: ${(names(persian) - names(english)).sorted()}",
            names(english),
            names(persian),
        )
    }

    @Test
    fun `the two languages define the same plurals and arrays`() {
        // A missing plural is the same bug wearing a different tag, and there is
        // one behind the "N devices connected" line on the main screen.
        for (tag in listOf("plurals", "string-array")) {
            assertEquals("$tag differs between the two languages", names(english, tag), names(persian, tag))
        }
    }

    @Test
    fun `a translation takes the same arguments as its original`() {
        // This one is not cosmetic. String.format throws when the placeholders
        // do not line up, so a Persian string that drops the %1$s its English
        // original has crashes the screen it appears on — and only for the
        // people reading Persian, who are the ones this project ships to first.
        val originals = strings(english)
        val translations = strings(persian)
        val wrong = originals.keys
            .filter { it in translations }
            .filter { placeholders(originals.getValue(it)) != placeholders(translations.getValue(it)) }
            .map { "$it: en${placeholders(originals.getValue(it))} vs fa${placeholders(translations.getValue(it))}" }

        assertTrue("These translations take different arguments:\n  " + wrong.joinToString("\n  "), wrong.isEmpty())
    }

    @Test
    fun `every form of a plural takes the same arguments`() {
        // The <string> check above cannot see inside a <plurals>, and all three
        // of this app's plurals carry the count — "1 device connected". A form
        // that drops it throws from String.format, and only for the quantity
        // that hits it: correct at one device, a crash at two. Both languages
        // and every quantity are held to one answer, because all forms of a
        // plural describe the same thing with the same arguments.
        // Grouped by name, so the two languages are compared with each other and
        // not each held to its own answer — which is what concatenating the two
        // lists and walking them would quietly do.
        val byName = (pluralForms(english) + pluralForms(persian)).groupBy({ it.first }, { it.second })
        for ((name, perLanguage) in byName) {
            val forms = perLanguage.flatten()
            assertTrue(
                "$name: its forms take different arguments — $forms",
                forms.map { it.second }.toSet().size == 1,
            )
        }
    }

    @Test
    fun `every string is on some screen`() {
        // A string nobody shows is usually what is left of an option that went away.
        val main = resources.parentFile
        val sources = main.walk().filter { it.isFile && it.extension in listOf("kt", "xml") }
            .joinToString("\n") { it.readText(Charsets.UTF_8) }
        val unused = (names(english) + names(english, "plurals")).filterNot {
            Regex("""(R\.(string|plurals)\.|@string/)$it\b""").containsMatchIn(sources)
        }
        assertTrue("Nothing shows these strings: $unused", unused.isEmpty())
    }

    @Test
    fun `no label is written into a screen`() {
        // A DNS button said "CF" in both languages, and the checks above cannot see it.
        val screens = File(resources.parentFile, "kotlin/io/relay/app/ui").walk().filter { it.extension == "kt" }.toList()
        // Every composable of ours that takes words, so a new one is held to this without being listed.
        val drawn = (listOf("Text") + screens.flatMap { file ->
            Regex("""@Composable\s+(?:private |internal )?fun (?:<T> )?(\w+)\(\s*(?:text|name|title|label): String""")
                .findAll(file.readText(Charsets.UTF_8)).map { it.groupValues[1] }
        }).distinct().joinToString("|")
        for (name in listOf("SwitchOption", "ChoiceOption", "FieldOption", "LinkOption", "PageFrame", "QuietAction")) {
            assertTrue("$name is not looked at: $drawn", name in drawn.split("|"))
        }
        val label = Regex("""\b($drawn)\(\s*((text|name|hint|term|label|status|value|note|title) = )?"[^"$]*[A-Za-z]{2}[^"]*"""")
        val typed = screens
            .flatMap { file -> label.findAll(file.readText(Charsets.UTF_8)).map { "${file.name}: ${it.value}" } }
        assertTrue("These belong in strings.xml, in both languages: $typed", typed.isEmpty())
    }

    /** Each `<plurals>`, as its quantity forms paired with the arguments each takes. */
    private fun pluralForms(xml: String): List<Pair<String, List<Pair<String, List<String>>>>> =
        Regex("<plurals name=\"([^\"]+)\"[^>]*>(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)
            .map { plural ->
                plural.groupValues[1] to
                    Regex("<item quantity=\"([^\"]+)\"[^>]*>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
                        .findAll(plural.groupValues[2])
                        .map { item -> item.groupValues[1] to placeholders(item.groupValues[2]) }
                        .toList()
            }
            .toList()

    @Test
    fun `a VPN in the way is named, and leads to every way past it`() {
        val cards = HomeCard.entries.filter { it.aboutVpn }
        assertEquals(listOf(HomeCard.LOCKDOWN, HomeCard.VPN_BLOCKS, HomeCard.NO_REPLY, HomeCard.OUTSIDE_VPN), cards)
        // The page itself, so a step that is no longer drawn does not count.
        val page = listOf("VpnHelp.kt", "HelperOnThisPhone.kt").joinToString("\n") {
            File(resources.parentFile, "kotlin/io/relay/app/ui/$it").readText()
        }
        val drawn = Regex("""R\.string\.(\w+)""").findAll(page).map { it.groupValues[1] }.toSet()
        for (language in listOf("values", "values-fa")) {
            val strings = strings(File(resources, "$language/strings.xml").readText())
            for (key in listOf(
                "warning_lockdown_title", "preflight_vpn_blocks_title", "warning_no_reply_body",
                "preflight_outside_vpn_body", "path_vpn_may_block", "notification_vpn_blocks",
            )) {
                assertTrue("$language/$key does not name the VPN", "VPN" in strings.getValue(key))
            }
            val help = drawn.joinToString("\n") { strings.getValue(it) }
            for (way in listOf("LAN access", "USB", "Shizuku", strings.getValue("phone_start_button"))) {
                assertTrue("VPN help in $language does not offer $way", way in help)
            }
        }
    }

    @Test
    fun `an option is drawn only where it says what it is for and what its default is`() {
        // SwitchOption, ChoiceOption and FieldOption cannot be called without a default, so the
        // only way round that is a switch or a field drawn by hand.
        val byHand = File(resources.parentFile, "kotlin/io/relay/app/ui").walk()
            .filter { it.extension == "kt" && it.name != "SettingsParts.kt" }
            .filter { Regex("""\b(Switch|BasicTextField|TextField|OutlinedTextField|Checkbox)\(""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertEquals("These draw a control of their own", emptyList<String>(), byHand)
    }

    @Test
    fun `quotes and brackets between English names keep the Persian order`() {
        // Between two left-to-right runs they become left-to-right too: "«USB» (USB debugging)" is
        // then one English phrase, and its halves change places. \u200F after the quote stops it.
        val swapped = strings(persian).filterValues { Regex("""[A-Za-z]»،? [(«][A-Za-z]""").containsMatchIn(it) }.keys
        assertEquals("These Persian strings draw their English names in the wrong order", emptySet<String>(), swapped)
    }

    private fun names(xml: String, tag: String = "string"): Set<String> =
        Regex("<" + Regex.escape(tag) + " name=\"([^\"]+)\"")
            .findAll(xml).map { it.groupValues[1] }.toSet()

    private fun strings(xml: String): Map<String, String> =
        Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)
            .associate { it.groupValues[1] to it.groupValues[2] }

    /**
     * Positional arguments, sorted so the order they appear in may differ —
     * Persian word order is not English word order, and %2$s coming first is a
     * translation doing its job.
     *
     * The dollar is written as a character class so that neither Kotlin nor the
     * regex engine can read it as something else: bare in a raw string it opens
     * a template, and bare in a pattern it anchors the end of input.
     */
    private fun placeholders(text: String): List<String> =
        Regex("""%(\d+[${'$'}])?[a-zA-Z]""").findAll(text).map { it.value }.toList().sorted()

    private companion object {
        /** `app/src/main/res`, found from the module directory Gradle runs in. */
        val resources: File by lazy {
            var here: File? = File(System.getProperty("user.dir")).absoluteFile
            while (here != null) {
                val candidate = File(here, "app/src/main/res/values/strings.xml")
                if (candidate.isFile) return@lazy File(here, "app/src/main/res")
                here = here.parentFile
            }
            error("Could not find app/src/main/res above ${System.getProperty("user.dir")}")
        }
    }
}
