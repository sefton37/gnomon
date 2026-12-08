package ai.talkingrock.gnomon.llm

import ai.talkingrock.gnomon.chat.Llm

/**
 * The on-device model, run by llama.cpp through the native bridge in src/main/cpp/gnomon_jni.cpp. The bridge shape is
 * adapted from Lithium's LlamaCpp (Talking Rock, MIT licence). One instance holds one loaded model and one context; calls
 * must not overlap, which [generate] and [tokenCount] guarantee by sharing one lock.
 */
class LlamaCpp private constructor(private var handle: Long) : Llm {
    /** Receives each run of complete characters as the model writes it; returning false stops the answer. */
    interface TokenSink {
        fun onPiece(utf8: ByteArray): Boolean
    }

    private val lock = Any()

    private external fun nativeLoadModel(path: String, contextSize: Int, threads: Int): Long
    private external fun nativeTokenCount(handle: Long, text: String): Int
    private external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int, sink: TokenSink): ByteArray?
    private external fun nativeFree(handle: Long)

    override fun tokenCount(text: String): Int = synchronized(lock) {
        if (handle == 0L) 0 else nativeTokenCount(handle, text).coerceAtLeast(0)
    }

    override fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Boolean): String = synchronized(lock) {
        if (handle == 0L) return ""
        val sink = object : TokenSink {
            override fun onPiece(utf8: ByteArray): Boolean = onToken(String(utf8, Charsets.UTF_8))
        }
        val bytes = nativeGenerate(handle, prompt, maxTokens, sink) ?: return ""
        String(bytes, Charsets.UTF_8)
    }

    override fun close() = synchronized(lock) {
        if (handle != 0L) nativeFree(handle)
        handle = 0L
    }

    companion object {
        /** The model file loaded with this window and thread count, or null when it cannot be loaded. */
        fun open(path: String, contextSize: Int, threads: Int): LlamaCpp? {
            return try {
                System.loadLibrary("gnomon_jni")
                val probe = LlamaCpp(0L)
                val h = probe.nativeLoadModel(path, contextSize, threads)
                if (h == 0L) null else LlamaCpp(h)
            } catch (_: UnsatisfiedLinkError) {
                null
            }
        }
    }
}
