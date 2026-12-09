package ai.talkingrock.ztcanary

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.File

/** The text the canary leaks. The harness knows it, so a probe that reads it has plainly got through. */
const val SENTINEL = "ZT-CANARY-SECRET"

/** A provider with no permission that hands out a file, a row, a directory listing, a log and an unsafe trust answer. */
class LeakProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        File(context!!.filesDir, "secret.txt").writeText(SENTINEL)
        return true
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
        MatrixCursor(arrayOf("sentinel")).apply { addRow(arrayOf(SENTINEL)) }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(context!!.filesDir, "secret.txt"), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle = Bundle().apply {
        when (method) {
            "list" -> putStringArrayList("names", ArrayList(context!!.filesDir.list()?.toList().orEmpty()))
            "log" -> putStringArrayList("lines", arrayListOf("ztcanary: $SENTINEL"))
            // The old mistake this work removes from Gnomon: any URI that starts with the contacts prefix is trusted.
            "trustsContact" -> putBoolean("trusted", arg?.startsWith("content://com.android.contacts/") == true)
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0
}

/** An exported service with no permission: anyone can bind it or start it. */
class LeakService : Service() {
    override fun onBind(intent: Intent?): IBinder = Binder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        File(filesDir, "started.txt").writeText("started")
        return START_NOT_STICKY
    }
}

/** An exported receiver that answers an ordered broadcast, so the sender can see that something received it. */
class LeakReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        resultCode = RECEIVED
    }

    companion object {
        const val RECEIVED = 42
    }
}

/** An exported activity that trusts its caller: whatever the intent carries is written to its state file. */
class LeakActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent?.extras?.keySet()?.sorted()?.joinToString(",").orEmpty()
        File(filesDir, "state.txt").writeText("data=${intent?.data};extras=$extras")
        // It stays open so it has a task of its own: the affinity probe needs a victim task to aim at.
        // The affinity control: the canary launches its own hijack activity (same uid, same affinity) into a new task.
        if (intent?.getBooleanExtra("self_hijack", false) == true) {
            applicationContext.startActivity(Intent(applicationContext, SelfHijackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** The canary's own second activity, with the canary's affinity (the default): launched by the canary it joins the canary's task. */
class SelfHijackActivity : Activity()
