package ai.talkingrock.gnomon.chat

/** The Qwen3 chat format. One template for the whole family, so swapping the 1.7B model for the 0.6B one is a file change. */
object ChatTemplate {
    /** Qwen3's switch that turns its reasoning block off for one turn. */
    const val NO_THINK = "/no_think"

    /** Answers are short: about 400 tokens is the reserve, and this keeps the shown text well inside it. */
    const val MAX_ANSWER_CHARS = 600

    /** Text that came from the person or from memory never carries the template's own marker tokens into the prompt. */
    fun plain(text: String): String = text.replace("<|", "< |").replace("|>", "| >")

    /**
     * Gnomon's standing instructions, about 120 tokens. They tell the model to answer from the memories it is shown and to
     * say so when they do not hold the answer, and never to state the time, the date, counts or the calendar itself.
     */
    const val CARD = "You are Gnomon, a small assistant that lives on the person's phone. " +
        "Answer in one to three short sentences, using only the facts and the earlier chats listed below. " +
        "If two items disagree, trust the one with the later date. " +
        "If the answer is not listed, reply \"You haven't told me that.\" and nothing else: never guess, and give no general advice. " +
        "Never state the time, the date, how many notifications there are, or anything about the calendar."

    fun system(text: String): String = "<|im_start|>system\n$text<|im_end|>\n"

    /** A user turn. The no-think switch rides on the turn the model answers, not on the history. */
    fun user(text: String, withSwitch: Boolean = true): String =
        "<|im_start|>user\n${plain(text)}" + (if (withSwitch) " $NO_THINK" else "") + "<|im_end|>\n"

    fun assistant(text: String): String = "<|im_start|>assistant\n${plain(text)}<|im_end|>\n"

    fun assistantOpen(): String = "<|im_start|>assistant\n"
}

private val thinkBlock = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

/** The answer without Qwen3's reasoning block, empty or not; a block that never closes takes the rest with it. */
fun stripThinking(raw: String): String {
    var t = thinkBlock.replace(raw, "")
    val open = t.indexOf("<think>")
    if (open >= 0) t = t.substring(0, open)
    return t.replace("</think>", "").trim()
}

/** [text] cut to at most [max] characters, at a sentence end when there is one, else at a word. */
fun capAnswer(text: String, max: Int = ChatTemplate.MAX_ANSWER_CHARS): String {
    val t = text.trim()
    if (t.length <= max) return t
    val head = t.substring(0, max)
    val stop = head.lastIndexOfAny(charArrayOf('.', '!', '?'))
    if (stop >= max / 3) return head.substring(0, stop + 1)
    val space = head.lastIndexOf(' ')
    return (if (space > 0) head.substring(0, space) else head.substring(0, max - 1)).trimEnd() + "…"
}
