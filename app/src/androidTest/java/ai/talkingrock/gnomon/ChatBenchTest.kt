package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.chat.Budget
import ai.talkingrock.gnomon.chat.CONTEXT_TOKENS
import ai.talkingrock.gnomon.chat.ChatTemplate
import ai.talkingrock.gnomon.chat.Exchange
import ai.talkingrock.gnomon.chat.ModelLocator
import ai.talkingrock.gnomon.chat.RecalledItem
import ai.talkingrock.gnomon.chat.TokenCounter
import ai.talkingrock.gnomon.chat.TurnInput
import ai.talkingrock.gnomon.chat.assembleTurn
import ai.talkingrock.gnomon.llm.LlamaCpp
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Times the real model on the real device at the full prompt budget: a prompt filled until the assembler would drop
 * something, then the time to the first token and the speed of the next tokens. The numbers go to the instrumentation
 * output, where `make bench-phone` reads them. The model must already be in the app's no-backup folder.
 */
class ChatBenchTest {
    @Test
    fun fullBudgetPromptTimes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = ModelLocator(context).modelFile
        assertTrue("the model is not at ${file.path}", file.length() == ModelLocator.EXPECTED_BYTES)
        val llm = LlamaCpp.open(file.path, CONTEXT_TOKENS, 4)
        assertNotNull("the model did not load", llm)
        llm!!
        val counter = TokenCounter { llm.tokenCount(it) }
        val memories = (0 until 12).map {
            RecalledItem(it.toLong(), "Went to the market and talked with a neighbour about the garden fence, the old shed and the plan for spring $it. ".repeat(4), 0L, "2026-10-%02d".format(it + 1), "Notes $it")
        }
        val exchanges = (0 until 12).map { Exchange("Tell me about the garden and the shed number $it please. ".repeat(3), "The garden is fine and the shed is old. ".repeat(4)) }
        val turn = assembleTurn(TurnInput(ChatTemplate.CARD, emptyList(), memories, "", exchanges, "What did I say about the shed?"), counter)
        val promptTokens = counter.count(turn.prompt)
        assertTrue("prompt only $promptTokens tokens", promptTokens >= CONTEXT_TOKENS - Budget.ANSWER - 300)
        var firstMs = -1L
        var pieces = 0
        var lastMs = 0L
        val start = SystemClock.elapsedRealtime()
        llm.generate(turn.prompt, 48) {
            val now = SystemClock.elapsedRealtime()
            if (firstMs < 0) firstMs = now - start
            pieces++
            lastMs = now
            true
        }
        llm.close()
        assertTrue("no token came back", firstMs >= 0 && pieces >= 8)
        val decodeMs = (lastMs - start - firstMs).coerceAtLeast(1)
        val perSecondX100 = (pieces - 1) * 100_000L / decodeMs
        val report = Bundle()
        report.putString("stream", "first_token_ms=$firstMs decode_tok_per_s_x100=$perSecondX100 prompt_tokens=$promptTokens\n")
        InstrumentationRegistry.getInstrumentation().sendStatus(2, report)
    }
}
