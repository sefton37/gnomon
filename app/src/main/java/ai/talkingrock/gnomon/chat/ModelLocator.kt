package ai.talkingrock.gnomon.chat

import android.content.Context
import java.io.File

/**
 * Finds the chat model and gets it ready. The install-time asset pack hands the file over as an ordinary asset stream,
 * which llama.cpp cannot map, so it is copied once to the app's no-backup folder (a temporary name first, renamed when the
 * last byte is in, so a half copy is never mistaken for a model). The pinned file is in docs/MODELS.md.
 */
class ModelLocator(private val context: Context) {
    private val dir: File get() = File(context.noBackupFilesDir, "models")

    /** Where llama.cpp reads the model from. */
    val modelFile: File get() = File(dir, MODEL_NAME)

    @Volatile private var copying = false
    @Volatile private var copied = 0L

    /** True when this build carries the model as an asset. */
    fun assetPresent(): Boolean = try {
        context.assets.open(ASSET_PATH).use { true }
    } catch (_: java.io.IOException) {
        false
    }

    fun state(): ModelState {
        val have = if (copying) copied else modelFile.length()
        return modelStateOf(EXPECTED_BYTES, have, context.noBackupFilesDir.usableSpace, copying)
    }

    /** Copies the asset to [modelFile] unless it is already there; reports progress as percent. Call off the main thread. */
    fun prepare(onState: (ModelState) -> Unit): ModelState {
        if (state() == ModelState.Ready) return ModelState.Ready
        if (!assetPresent()) return ModelState.Missing
        val before = modelStateOf(EXPECTED_BYTES, 0, context.noBackupFilesDir.usableSpace, false)
        if (before is ModelState.LowStorage) return before
        dir.mkdirs()
        val part = File(dir, "$MODEL_NAME.part")
        return try {
            copying = true
            copied = 0
            var lastPct = -1
            context.assets.open(ASSET_PATH).use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        val pct = (copied * 100 / EXPECTED_BYTES).toInt().coerceIn(0, 99)
                        if (pct != lastPct) {
                            lastPct = pct
                            onState(ModelState.Preparing(pct))
                        }
                    }
                }
            }
            copying = false
            if (part.length() == EXPECTED_BYTES && part.renameTo(modelFile)) ModelState.Ready else ModelState.Failed
        } catch (_: java.io.IOException) {
            copying = false
            part.delete()
            ModelState.Failed
        }
    }

    companion object {
        const val MODEL_NAME = "gnomon-chat.gguf"
        const val ASSET_PATH = "models/gnomon-chat.gguf"

        /** Qwen3-1.7B Q4_K_M, the pinned file (docs/MODELS.md). */
        const val EXPECTED_BYTES = 1_107_409_472L
    }
}
