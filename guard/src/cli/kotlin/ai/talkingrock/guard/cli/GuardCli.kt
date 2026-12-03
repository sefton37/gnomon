package ai.talkingrock.guard.cli

import ai.talkingrock.guard.Classifier
import ai.talkingrock.guard.Guard
import ai.talkingrock.guard.GuardInput
import ai.talkingrock.guard.GuardResult
import ai.talkingrock.guard.ModelLabel
import ai.talkingrock.guard.PackStatus
import ai.talkingrock.guard.ReasonCode
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintStream
import kotlin.system.exitProcess

/**
 * The command-line runner. Not part of the engine: it lets the bake-off measure the shipping engine.
 * Usage: guard-cli <pack.json>  (JSON lines in, one JSON line out per input line)
 * In:  {"id":"..","text":"..","title":"..","saved":true|false|null}   (title and saved optional)
 * Out: {"id":"..","verdict":"silent"|"warning","kind":"scam"|"spam"|null,"reasons":[..],"signals":[..],"pack":N}
 * "signals" are the weak codes the rules saw on a silent result (what the model slot is shown).
 */
fun main(args: Array<String>) {
    if (args.size != 1) {
        System.err.println("usage: guard-cli <pack.json>")
        exitProcess(2)
    }
    var weak: List<ReasonCode> = emptyList()
    val recorder = Classifier { _, codes -> weak = codes; ModelLabel.NONE }
    val guard = Guard(File(args[0]).readText(Charsets.UTF_8), recorder)
    val status = guard.packStatus()
    if (status is PackStatus.Invalid) {
        System.err.println("pack invalid: " + status.code)
        exitProcess(3)
    }
    val out = PrintStream(System.out, false, "UTF-8")
    val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
    while (true) {
        val line = reader.readLine() ?: break
        if (line.isBlank()) continue
        val fields = FlatJson(line).parse()
        weak = emptyList()
        val input = GuardInput(
            text = fields["text"] as? String ?: "",
            title = fields["title"] as? String,
            senderSavedContact = fields["saved"] as? Boolean,
        )
        val result = guard.assess(input)
        out.println(render(fields["id"], result, weak))
    }
    out.flush()
}

private fun render(id: Any?, r: GuardResult, weak: List<ReasonCode>): String {
    val sb = StringBuilder("{\"id\":").append(quote(id?.toString() ?: ""))
    when (r) {
        is GuardResult.Silent ->
            sb.append(",\"verdict\":\"silent\",\"kind\":null,\"reasons\":[],\"signals\":").append(codes(weak)).append(",\"pack\":0")
        is GuardResult.Warning ->
            sb.append(",\"verdict\":\"warning\",\"kind\":\"").append(r.kind.name.lowercase()).append("\",\"reasons\":")
                .append(codes(r.reasons)).append(",\"signals\":[],\"pack\":").append(r.packVersion)
    }
    return sb.append('}').toString()
}

private fun codes(c: List<ReasonCode>) = c.joinToString(",", "[", "]") { quote(it.name) }

private fun quote(s: String): String {
    val sb = StringBuilder("\"")
    for (ch in s) {
        when {
            ch == '"' -> sb.append("\\\"")
            ch == '\\' -> sb.append("\\\\")
            ch < ' ' -> sb.append(String.format("\\u%04x", ch.code))
            else -> sb.append(ch)
        }
    }
    return sb.append('"').toString()
}

/** One flat JSON object: string, boolean, null and number values (anything nested is skipped as null). */
private class FlatJson(private val s: String) {
    private var i = 0

    fun parse(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        ws()
        expect('{')
        ws()
        if (peek() == '}') return out
        while (true) {
            ws()
            val k = str()
            ws()
            expect(':')
            ws()
            out[k] = value()
            ws()
            if (peek() == ',') { i++; continue }
            expect('}')
            return out
        }
    }

    private fun peek(): Char = if (i < s.length) s[i] else '\u0000'

    private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun expect(c: Char) { require(peek() == c) { "bad json at $i" }; i++ }

    private fun value(): Any? = when (peek()) {
        '"' -> str()
        't' -> { i += 4; true }
        'f' -> { i += 5; false }
        'n' -> { i += 4; null }
        '{', '[' -> { skipNested(); null }
        else -> { val st = i; while (i < s.length && s[i] !in ",}") i++; s.substring(st, i).trim().toDoubleOrNull() }
    }

    private fun skipNested() {
        var depth = 0
        var inStr = false
        while (i < s.length) {
            val c = s[i++]
            if (inStr) { if (c == '\\') i++ else if (c == '"') inStr = false; continue }
            if (c == '"') inStr = true else if (c == '{' || c == '[') depth++ else if (c == '}' || c == ']') { depth--; if (depth == 0) return }
        }
    }

    private fun str(): String {
        expect('"')
        val sb = StringBuilder()
        while (true) {
            require(i < s.length) { "unterminated string" }
            val c = s[i++]
            if (c == '"') return sb.toString()
            if (c != '\\') { sb.append(c); continue }
            when (val e = s[i++]) {
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                'r' -> sb.append('\r')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000c')
                'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                else -> sb.append(e)
            }
        }
    }
}
