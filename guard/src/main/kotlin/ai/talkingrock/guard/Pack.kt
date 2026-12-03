package ai.talkingrock.guard

/** The pack families, each tied to the reason code a match raises. There is no family that vouches for a sender. */
internal enum class Family(val wire: String, val code: ReasonCode, val negatable: Boolean) {
    PAYMENT("payment", ReasonCode.PAYMENT_ASK, true),
    CREDENTIAL("credential", ReasonCode.CREDENTIAL_ASK, true),
    OTP_SHARE("otp_share", ReasonCode.OTP_SHARE_ASK, true),
    URGENCY("urgency", ReasonCode.URGENCY, false),
    TEMPLATE("template", ReasonCode.KNOWN_TEMPLATE, false),
    PRIZE("prize", ReasonCode.PRIZE_ADVANCE_FEE, false),
    AUTHORITY("authority", ReasonCode.AUTHORITY_CLAIM, false),
    SUBSCRIPTION("subscription", ReasonCode.SUBSCRIPTION_TRAP, false),
    PROMO("promo", ReasonCode.PROMO_BULK, false),
}

/** A phrase as words; null matches exactly one word ("*") and [SKIP] matches up to three words ("**"). */
internal class Entry(
    val id: String,
    val lang: String,
    val family: Family,
    val words: List<String?>,
    val squashed: String?,
    val weight: Int,
    val neg: Boolean,
)

internal const val SKIP = "\u0000skip"

internal class Brand(val label: String, val domains: List<String>)

internal class Pack(
    val version: Int,
    val entryLanguages: List<String>,
    val shipped: List<String>,
    val entries: List<Entry>,
    val brands: List<Brand>,
    val shorteners: Set<String>,
    val negBefore: Set<String>,
    val negAfter: Set<String>,
)

internal sealed interface PackLoad {
    class Loaded(val pack: Pack) : PackLoad
    class Rejected(val code: String) : PackLoad
}

internal object PackLoader {
    const val MAX_PACK_CHARS = 150 * 1024
    private const val SCHEMA = 1
    private val licences = setOf("CC0-1.0", "CC-BY-4.0", "CC-BY-3.0", "MIT", "Apache-2.0", "PUBLIC-DOMAIN")
    private const val REGEX_CHARS = "[](){}|\\^$+?"

    fun load(text: String): PackLoad {
        if (text.length > MAX_PACK_CHARS) return PackLoad.Rejected("oversize")
        val root = try {
            Json(text).parseTop()
        } catch (e: RuntimeException) {
            return PackLoad.Rejected("malformed")
        } catch (e: StackOverflowError) {
            return PackLoad.Rejected("malformed")
        }
        if (root !is Map<*, *>) return PackLoad.Rejected("malformed")
        val schema = root["schema"]
        if (schema !is Long || schema.toInt() != SCHEMA) return PackLoad.Rejected("schema")
        val version = root["version"]
        if (version !is Long || version < 1 || version > 1_000_000) return PackLoad.Rejected("version")
        val rawEntries = root["entries"] as? List<*> ?: return PackLoad.Rejected("entry")
        if (rawEntries.isEmpty()) return PackLoad.Rejected("entry")

        val seen = HashSet<String>()
        val entries = ArrayList<Entry>(rawEntries.size)
        for (e in rawEntries) {
            if (e !is Map<*, *>) return PackLoad.Rejected("entry")
            val id = e["id"] as? String
            val lang = e["lang"] as? String
            val familyName = e["family"] as? String
            val phrase = e["phrase"] as? String
            if (id.isNullOrBlank() || lang.isNullOrBlank() || familyName == null || phrase.isNullOrBlank()) return PackLoad.Rejected("entry")
            val family = Family.values().firstOrNull { it.wire == familyName } ?: return PackLoad.Rejected("family")
            if (!validSource(e["source"])) return PackLoad.Rejected("provenance")
            if (phrase.any { REGEX_CHARS.indexOf(it) >= 0 } || phrase.contains(".*") || phrase.contains(".+")) return PackLoad.Rejected("regex")
            val weight = e["weight"]
            if (weight !is Long || weight < 1 || weight > 3) return PackLoad.Rejected("weight")
            if (!seen.add(id)) return PackLoad.Rejected("duplicate_id")
            val words = phraseWords(phrase) ?: return PackLoad.Rejected("regex")
            val neg = (e["neg"] as? Boolean) ?: family.negatable
            val squashed = if (words.all { it != null && it != SKIP }) words.joinToString("") else null
            entries.add(Entry(id, lang, family, words, squashed, weight.toInt(), neg))
        }
        val shipped = stringList(root["shipped_languages"]) ?: return PackLoad.Rejected("entry")
        val brands = ArrayList<Brand>()
        for (b in root["brands"] as? List<*> ?: emptyList<Any?>()) {
            val m = b as? Map<*, *> ?: return PackLoad.Rejected("entry")
            val label = (m["label"] as? String)?.let { Normalise.fold(it) }
            val domains = stringList(m["domains"])
            if (label.isNullOrBlank() || domains == null || domains.isEmpty()) return PackLoad.Rejected("entry")
            brands.add(Brand(label, domains.map { Normalise.fold(it) }))
        }
        return PackLoad.Loaded(
            Pack(
                version = version.toInt(),
                entryLanguages = entries.map { it.lang }.distinct(),
                shipped = shipped,
                entries = entries,
                brands = brands,
                shorteners = (stringList(root["shorteners"]) ?: emptyList()).map { Normalise.fold(it) }.toSet(),
                negBefore = foldedSet(root["negators_before"]),
                negAfter = foldedSet(root["negators_after"]),
            ),
        )
    }

    private fun foldedSet(v: Any?): Set<String> = (stringList(v) ?: emptyList()).flatMap { w -> Normalise.scan(Normalise.fold(w)).tokens.map { it.s } }.toSet()

    private fun stringList(v: Any?): List<String>? {
        if (v !is List<*>) return null
        return v.map { it as? String ?: return null }
    }

    /** "authored", or "public:<name>:<licence>" with a licence on the allow list (no share-alike, no non-commercial). */
    private fun validSource(v: Any?): Boolean {
        val s = v as? String ?: return false
        if (s == "authored") return true
        val parts = s.split(':')
        return parts.size == 3 && parts[0] == "public" && parts[1].isNotBlank() && parts[2].uppercase() in licences
    }

    /** Null when a piece uses a wildcard in a way the grammar does not allow, or a phrase starts with one. */
    private fun phraseWords(phrase: String): List<String?>? {
        val out = ArrayList<String?>()
        for (piece in Normalise.fold(phrase).split(' ').filter { it.isNotEmpty() }) {
            if (piece == "*" || piece == "**") {
                if (out.isEmpty()) return null
                out.add(if (piece == "**") SKIP else null)
                continue
            }
            if (piece.contains('*')) return null
            for (t in Normalise.scan(piece).tokens) out.add(t.s)
        }
        if (out.isEmpty() || out.last() == null || out.last() == SKIP) return null
        return out
    }
}

/** A small JSON reader: objects, arrays, strings, integers, booleans and null, to a depth of 12. */
internal class Json(private val s: String) {
    private var i = 0

    fun parseTop(): Any? {
        val v = value(0)
        ws()
        if (i != s.length) fail()
        return v
    }

    private fun fail(): Nothing = throw IllegalArgumentException("json at $i")

    private fun ws() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\t' || s[i] == '\r')) i++
    }

    private fun value(depth: Int): Any? {
        if (depth > 12) fail()
        ws()
        if (i >= s.length) fail()
        return when (val c = s[i]) {
            '{' -> obj(depth)
            '[' -> arr(depth)
            '"' -> str()
            't' -> lit("true", true)
            'f' -> lit("false", false)
            'n' -> lit("null", null)
            else -> if (c == '-' || c in '0'..'9') num() else fail()
        }
    }

    private fun lit(word: String, v: Any?): Any? {
        if (!s.startsWith(word, i)) fail()
        i += word.length
        return v
    }

    private fun num(): Any {
        val st = i
        if (s[i] == '-') i++
        while (i < s.length && s[i] in '0'..'9') i++
        if (i < s.length && (s[i] == '.' || s[i] == 'e' || s[i] == 'E')) fail() // integers only
        return s.substring(st, i).toLongOrNull() ?: fail()
    }

    private fun str(): String {
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) fail()
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) fail()
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000c')
                        'u' -> {
                            if (i + 4 > s.length) fail()
                            sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail())
                            i += 4
                        }
                        else -> fail()
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun arr(depth: Int): List<Any?> {
        i++
        val out = ArrayList<Any?>()
        ws()
        if (i < s.length && s[i] == ']') { i++; return out }
        while (true) {
            out.add(value(depth + 1))
            ws()
            if (i >= s.length) fail()
            if (s[i] == ',') { i++; continue }
            if (s[i] == ']') { i++; return out }
            fail()
        }
    }

    private fun obj(depth: Int): Map<String, Any?> {
        i++
        val out = LinkedHashMap<String, Any?>()
        ws()
        if (i < s.length && s[i] == '}') { i++; return out }
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') fail()
            val k = str()
            ws()
            if (i >= s.length || s[i] != ':') fail()
            i++
            out[k] = value(depth + 1)
            ws()
            if (i >= s.length) fail()
            if (s[i] == ',') { i++; continue }
            if (s[i] == '}') { i++; return out }
            fail()
        }
    }
}
