package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.AssembledTurn
import ai.talkingrock.gnomon.chat.Budget
import ai.talkingrock.gnomon.chat.CONTEXT_TOKENS
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Exchange
import ai.talkingrock.gnomon.chat.ProfileLine
import ai.talkingrock.gnomon.chat.RecalledItem
import ai.talkingrock.gnomon.chat.TokenCounter
import ai.talkingrock.gnomon.chat.ToolFacts
import ai.talkingrock.gnomon.chat.TurnInput
import ai.talkingrock.gnomon.chat.assembleTurn
import ai.talkingrock.gnomon.chat.routeTool
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * Assembles every battery case with the real assembler. When `make battery-prompts` has started a llama.cpp server and left
 * its address in build/battery/server.url, the token counter is the model's own tokenizer and the prompts are written to
 * build/battery/prompts.jsonl for `make battery-run`; without the server this still checks every case against the budget
 * with the stand-in counter and writes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatteryPromptsTest {
    private fun cwdFile(vararg rel: String): File = rel.map(::File).firstOrNull { it.exists() } ?: File(rel.first())

    private fun modelCounter(base: String): TokenCounter {
        val memo = HashMap<String, Int>()
        return TokenCounter { text ->
            memo.getOrPut(text) {
                val c = URL("$base/tokenize").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use {
                    it.write(JSONObject().put("content", text).put("add_special", false).put("parse_special", true).toString().toByteArray())
                }
                JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).getJSONArray("tokens").length()
            }
        }
    }

    private fun strings(a: JSONArray?): List<JSONObject> = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }

    private fun items(c: JSONObject, skip: Set<Long>): List<RecalledItem> = strings(c.getJSONArray("memories")).filter { it.getLong("id") !in skip }.map {
        val date = it.getString("date")
        RecalledItem(it.getLong("id"), it.getString("text"), LocalDate.parse(date).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), date, it.getString("title"))
    }

    private fun assemble(c: JSONObject, skip: Set<Long>, counter: TokenCounter): AssembledTurn =
        assembleTurn(
            TurnInput(
                ChatTemplate.CARD,
                strings(c.getJSONArray("profile")).map { ProfileLine(it.getString("text"), it.getDouble("confidence")) },
                items(c, skip), c.getString("summary"),
                strings(c.getJSONArray("exchanges")).map { Exchange(it.getString("user"), it.getString("assistant")) },
                c.getString("user"),
            ),
            counter,
        )

    private fun record(t: AssembledTurn, into: JSONObject, suffix: String) {
        into.put("prompt$suffix", t.prompt).put("tokens$suffix", t.tokens).put("used_ids$suffix", JSONArray(t.usedMemories.map { it.id }))
    }

    @Test
    fun assemblesEveryCaseInsideTheBudget() {
        val cases = cwdFile("battery/cases.jsonl", "../battery/cases.jsonl").readLines().filter { it.isNotBlank() }.map(::JSONObject)
        assertTrue("battery/cases.jsonl holds ${cases.size} cases", cases.size >= 60)
        val serverFile = cwdFile("build/battery/server.url")
        val base = if (serverFile.isFile) serverFile.readText().trim() else null
        val counter = if (base != null) modelCounter(base) else TokenCounter { (it.length + 3) / 4 }
        assertTrue("the card is over its ${Budget.CARD} tokens", counter.count(ChatTemplate.CARD) <= Budget.CARD)
        val limit = CONTEXT_TOKENS - Budget.ANSWER
        val out = StringBuilder()
        var prompts = 0
        for (c in cases) {
            val rec = JSONObject().put("id", c.getString("id")).put("category", c.getString("category")).put("expect", c.getJSONObject("expect"))
            if (c.getString("category") == "tools") {
                val f = c.getJSONObject("facts")
                val now = LocalDateTime.of(2026, f.optInt("month", 12), f.optInt("day", 7), f.getInt("hour"), f.getInt("minute"))
                val answer = routeTool(ResValues.english(), c.getString("user"), ToolFacts(now, f.getBoolean("is24"), Locale.US, f.getInt("held"), f.getBoolean("access")))
                assertTrue("${c.getString("id")} was not answered by a tool", answer != null)
                rec.put("tool_answer", answer)
            } else {
                val before = assemble(c, emptySet(), counter)
                assertTrue("${c.getString("id")} is ${before.tokens} tokens", before.tokens <= limit)
                record(before, rec, "")
                prompts++
                if (c.has("forgotten")) {
                    val gone = (0 until c.getJSONArray("forgotten").length()).map { c.getJSONArray("forgotten").getLong(it) }.toSet()
                    val after = assemble(c, gone, counter)
                    assertEquals(0, after.usedMemories.size)
                    assertTrue("${c.getString("id")} after is ${after.tokens} tokens", after.tokens <= limit)
                    record(after, rec, "_after")
                    prompts++
                }
            }
            out.append(rec.toString()).append('\n')
        }
        assertTrue("only $prompts prompts were assembled", prompts >= 60)
        if (base != null) {
            val dest = File(serverFile.parentFile, "prompts.jsonl")
            dest.writeText(out.toString())
            println("BATTERY_PROMPTS wrote=${cases.size} prompts=$prompts")
        }
    }
}
