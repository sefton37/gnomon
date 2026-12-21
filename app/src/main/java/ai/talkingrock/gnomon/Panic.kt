package ai.talkingrock.gnomon

import ai.talkingrock.gnomon.memory.MemoryStore
import ai.talkingrock.gnomon.reach.ReachDevice
import android.content.Context
import java.io.File

/**
 * Wipe everything. Runs every step in order, whatever happens to the one before: the memory is forgotten (its file and
 * key go), the diagnostics folder, the settings file (era, layout, place), the learner file, every temporary file and
 * every other file the app made are deleted, every Keystore alias this app can create is deleted, the in-memory
 * notification list and the learner's state are replaced by a new empty learner with a fresh salt, and the vault is
 * locked. Safe to run twice. A step that throws is named in the report and never stops the rest.
 */
class Panic(private val steps: List<Step>) {
    class Step(val name: String, val run: () -> Unit)

    /** [ran] counts the steps started; [failed] names the ones that threw. */
    class Report(val ran: Int, val failed: List<String>)

    fun wipeAll(): Report {
        val failed = mutableListOf<String>()
        for (s in steps) {
            try {
                s.run()
            } catch (_: Exception) {
                failed += s.name
            }
        }
        return Report(steps.size, failed)
    }

    companion object {
        private const val SETTINGS_FILE = "gnomon_era"

        /** The phone's steps. The Keystore and the memory are passed in so a test can stand in for them. */
        fun forContext(
            context: Context,
            deleteAlias: (String) -> Unit = KeyPolicy::delete,
            forgetMemory: () -> Unit = { MemoryStore.forContext(context).forgetEverything() },
        ): Panic {
            val app = context.applicationContext
            val steps = mutableListOf<Step>()
            steps += Step("memory") { forgetMemory() }
            // Both steps hold the reach lock, so a sync running on another thread finishes first and none can write counts back after.
            steps += Step("settings") { ReachDevice.exclusive { app.deleteSharedPreferences(SETTINGS_FILE) } }
            steps += Step("files") {
                ReachDevice.exclusive {
                    // The chat model is a public file the install put there, not the owner's data: it stays.
                    deleteContents(app.noBackupFilesDir, keep = StorageInventory.KEPT_BY_WIPE)
                    // shared_prefs is swept whole, so a settings file a library made is gone too, not only the one this app names.
                    for (dir in listOf(app.filesDir, app.cacheDir, File(app.applicationInfo.dataDir, "databases"), File(app.applicationInfo.dataDir, "shared_prefs"))) deleteContents(dir)
                }
            }
            steps += Step("vault") { Vault.shared.lockNow() }
            for (alias in KeyPolicy.allAliases()) steps += Step("alias:$alias") { deleteAlias(alias) }
            steps += Step("hub") { NotificationHub.wipeAll(app) }
            return Panic(steps)
        }

        private fun deleteContents(dir: File, keep: Set<String> = emptySet()) {
            val kids = dir.listFiles() ?: return
            for (k in kids) {
                if (k.name in keep && dir.name != "") continue
                if (k.isDirectory) deleteContents(k)
                k.delete()
            }
        }
    }
}

/**
 * Every file name the app may create, so a store added later has to be declared here and in Wipe everything's reach.
 * StorageInventoryTest reads the source for file names and fails on any that is not listed.
 */
object StorageInventory {
    /** Names (the last path part) under the app's private folders. */
    val NAMES = setOf(
        "learner.bin", "memory.key", "memory.key.part", "gnomon_memory.db", "events.log", "crash.txt", "gnomon_era",
        "diag", "models", "databases", "files", "cache", "shared_prefs", "reach_counts", "reach_proposals",
    )

    /** Suffixes of temporary and database side files. */
    val SUFFIXES = listOf(".tmp", ".part", "-journal", "-wal", "-shm")

    /** Folders Wipe everything leaves alone: the chat model, which is not the owner's data. */
    val KEPT_BY_WIPE = setOf("models")

    fun allowed(name: String): Boolean = name in NAMES || SUFFIXES.any { name.endsWith(it) && name.removeSuffix(it) in NAMES }
}
