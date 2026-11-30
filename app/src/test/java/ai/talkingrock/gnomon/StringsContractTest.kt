package ai.talkingrock.gnomon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** One parsed strings.xml of any values folder: plain strings and plural forms, with Android's escaping already undone. */
internal class ParsedValues(
    val file: File,
    val strings: Map<String, String>,
    val plurals: Map<String, Map<String, String>>,
    val raw: String,
) {
    /** The folder name, for example "values" or "values-b+es". */
    val folder: String get() = file.parentFile.name
}

/** Reads the real resource files, so the unit tests see exactly the text the app ships. */
internal object ResValues {
    private fun resDir(): File =
        listOf("src/main/res", "app/src/main/res").map(::File).first { it.isDirectory }

    /** Every strings.xml under a values folder of res, default locale first. */
    fun files(): List<File> = resDir().listFiles { f -> f.isDirectory && f.name.startsWith("values") }.orEmpty()
        .map { File(it, "strings.xml") }.filter { it.isFile }.sortedBy { it.parentFile.name }

    fun parseAll(): List<ParsedValues> = files().map(::parse)

    fun defaultFile(): ParsedValues = parse(File(resDir(), "values/strings.xml"))

    /** The test implementation of [Strings]: English, from the default resource file. */
    fun english(): Strings = TestStrings(defaultFile())

    /** Android's string escaping: surrounding quotes, backslash escapes, trimmed whitespace. */
    fun unescape(rawText: String): String {
        var t = rawText.trim()
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length - 1)
        val out = StringBuilder()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '\\' && i + 1 < t.length) {
                when (val n = t[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'u' -> {
                        out.append(t.substring(i + 2, i + 6).toInt(16).toChar())
                        i += 4
                    }
                    else -> out.append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    fun parse(file: File): ParsedValues {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val strings = linkedMapOf<String, String>()
        val plurals = linkedMapOf<String, Map<String, String>>()
        val kids = doc.documentElement.childNodes
        for (i in 0 until kids.length) {
            val e = kids.item(i) as? Element ?: continue
            when (e.tagName) {
                "string" -> strings[e.getAttribute("name")] = unescape(e.textContent)
                "plurals" -> {
                    val forms = linkedMapOf<String, String>()
                    val items = e.getElementsByTagName("item")
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        forms[item.getAttribute("quantity")] = unescape(item.textContent)
                    }
                    plurals[e.getAttribute("name")] = forms
                }
            }
        }
        return ParsedValues(file, strings, plurals, file.readText())
    }

    /** Resource id to resource name, read from the generated R class. */
    fun stringName(id: Int): String = nameOf(R.string::class.java, id)

    fun pluralName(id: Int): String = nameOf(R.plurals::class.java, id)

    private fun nameOf(holder: Class<*>, id: Int): String =
        holder.fields.firstOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }?.name
            ?: error("no resource name for id $id in ${holder.simpleName}")
}

/** [Strings] over one parsed file. English plural rules (one, other) are enough: only values/ is looked up. */
internal class TestStrings(private val values: ParsedValues) : Strings {
    override fun text(id: Int, vararg args: Any): String {
        val name = ResValues.stringName(id)
        val raw = values.strings[name] ?: error("string $name is not in ${values.folder}")
        return if (args.isEmpty()) raw else String.format(Locale.US, raw, *args)
    }

    override fun count(id: Int, quantity: Int, vararg args: Any): String {
        val name = ResValues.pluralName(id)
        val forms = values.plurals[name] ?: error("plurals $name is not in ${values.folder}")
        val key = if (quantity == 0 && "zero" in forms) "zero" else if (quantity == 1) "one" else "other"
        val raw = forms[key] ?: forms.getValue("other")
        return String.format(Locale.US, raw, *args)
    }
}

class StringsContractTest {
    private val countPlaceholder = Regex("%(\\d+\\$)?d")
    private val anyPlaceholder = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[sdfc]")
    private val claims = listOf("nothing", "none", "no ", "all clear", "waiting", "0")

    private val noAccessStrings = listOf(
        "line_no_access", "needs_you_empty_no_access", "held_back_title_no_access",
        "held_back_body_no_access", "needs_you_title_no_access",
    )

    @Test
    fun everyLocaleHoldsTheTruthContracts() {
        val all = ResValues.parseAll()
        assertTrue("no res/values*/strings.xml was read", all.isNotEmpty())
        assertTrue("the default locale file is missing", all.any { it.folder == "values" })
        for (v in all) {
            val where = v.folder
            // The all-clear answer is timed: each variant carries the time placeholder.
            for (name in listOf("line_all_clear", "line_all_clear_held")) {
                val forms = v.strings[name]?.let { listOf(it) } ?: v.plurals[name]?.values.orEmpty().toList()
                for (s in forms) assertTrue("$where/$name needs the time placeholder", s.contains("%2\$s"))
            }
            // The no-access copy carries no count and never repeats the all-clear wording.
            for (name in noAccessStrings) {
                val s = v.strings[name] ?: continue
                assertFalse("$where/$name must not carry a count", countPlaceholder.containsMatchIn(s))
            }
            val pairs = mapOf(
                "needs_you_empty_no_access" to "needs_you_empty",
                "held_back_body_no_access" to "held_back_body_none",
                "line_no_access" to "line_all_clear",
            )
            for ((noAccess, clear) in pairs) {
                val a = v.strings[noAccess] ?: continue
                val b = v.strings[clear] ?: continue
                assertNotEquals("$where/$noAccess must differ from $clear", a, b)
            }
            // The held-back body states the count.
            v.plurals["held_back_body"]?.let { forms ->
                for ((q, s) in forms) assertTrue("$where/held_back_body[$q]", countPlaceholder.containsMatchIn(s))
            }
        }
        // The English claim words are checked on the English file; per-language lists come with each translation.
        val en = ResValues.defaultFile()
        for (name in noAccessStrings) {
            val s = en.strings[name] ?: error("values/$name is missing")
            for (c in claims) assertFalse("values/$name claims '$c': $s", s.lowercase().contains(c))
        }
        for (name in listOf("line_all_clear", "needs_you_empty", "held_back_body_none")) {
            assertTrue("values/$name is missing", name in en.strings)
        }
        assertTrue("values/line_all_clear_held is missing", "line_all_clear_held" in en.plurals)
    }

    @Test
    fun noValuesFileSaysHandled() {
        val all = ResValues.parseAll()
        assertTrue("no res/values*/strings.xml was read", all.isNotEmpty())
        for (v in all) assertFalse("${v.folder} says handled", v.raw.contains("handled", ignoreCase = true))
    }

    @Test
    fun severalPlaceholdersAreNumbered() {
        val all = ResValues.parseAll()
        assertTrue(all.isNotEmpty())
        for (v in all) {
            val texts = v.strings.map { it.key to it.value } +
                v.plurals.flatMap { (name, forms) -> forms.map { (q, s) -> "$name[$q]" to s } }
            for ((name, s) in texts) {
                val found = anyPlaceholder.findAll(s.replace("%%", "")).map { it.value }.toList()
                if (found.size > 1) {
                    assertTrue("${v.folder}/$name has unnumbered placeholders: $s", found.all { it.contains("$") })
                }
            }
        }
    }

    @Test
    fun pluralsKeepTheCountPlaceholder() {
        val all = ResValues.parseAll()
        assertTrue(all.isNotEmpty())
        var forms = 0
        for (v in all) for ((name, items) in v.plurals) {
            assertTrue("${v.folder}/$name has no forms", items.isNotEmpty())
            assertTrue("${v.folder}/$name lacks an 'other' form", "other" in items)
            for ((q, s) in items) {
                forms++
                assertTrue("${v.folder}/$name[$q] lost its count: $s", countPlaceholder.containsMatchIn(s))
            }
        }
        assertTrue("the default locale holds no plurals at all", forms > 0)
    }
}
