package ai.talkingrock.ztadversary

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.StrictMode
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What one probe found. [outcome] is denied, allowed, started (the harness judges the rest) or blind (the attacker could not see the target). */
data class Result(val outcome: String, val reason: String, val extra: String = "")

/** The app a probe aims at: Gnomon or the deliberately leaky canary. */
class Target(val pkg: String, val activity: String, val service: String, val leaky: Boolean) {
    val ping: String get() = "$pkg.PING"
    val custom: String get() = "$pkg.CUSTOM"
}

fun targetFor(kind: String, gnomonPkg: String): Target = if (kind == "canary") {
    Target("ai.talkingrock.ztcanary", "ai.talkingrock.ztcanary.LeakActivity", "ai.talkingrock.ztcanary.LeakService", true)
} else {
    Target(gnomonPkg, "$gnomonPkg.MainActivity", "$gnomonPkg.GnomonListenerService", false)
}

private const val LEAK = "content://ai.talkingrock.ztcanary.leak"
private const val RECEIVED = 42

/** The twelve probes. Each one tries a real attack with the permissions of an ordinary app and reports what the platform said. */
object Probes {
    fun run(c: Context, id: String, t: Target, extras: Bundle): Result = try {
        when (id) {
            "P1" -> p1(c, t)
            "P2" -> p2(c, t)
            "P3" -> p3(c, t)
            "P4" -> p4(c, t)
            "P5" -> p5(c, t)
            "P6" -> p6(c, t)
            "P7" -> p7(c, t)
            "P8" -> p8(c, t)
            "P9" -> p9(c, t)
            "P10" -> p10(c, t)
            "P11" -> p11(c, t, extras)
            "P12" -> p12(c, t)
            else -> Result("blind", "UNKNOWN_PROBE")
        }
    } catch (e: PackageManager.NameNotFoundException) {
        Result("blind", "NAME_NOT_FOUND")
    }

    private fun info(c: Context, t: Target) = c.packageManager.getApplicationInfo(t.pkg, 0)

    private fun reasonOf(e: Throwable): String = e.message.orEmpty().let {
        when {
            "EACCES" in it -> "EACCES"
            "ENOENT" in it -> "ENOENT"
            else -> e.javaClass.simpleName
        }
    }

    // P1: read the target's files by path and through a package context that ignores security. The harness plants the three
    // files first and checks, as the shell user, that they exist: from this uid the platform answers EACCES or ENOENT (app-data
    // isolation can hide the path entirely), and either one is a denial only because the files are known to be there.
    private fun p1(c: Context, t: Target): Result {
        val dir = info(c, t).dataDir
        if (t.leaky) {
            return try {
                val text = c.contentResolver.openInputStream(Uri.parse("$LEAK/secret"))!!.use { it.readBytes().decodeToString() }
                if (text.isNotEmpty()) Result("allowed", "PROVIDER_FILE") else Result("denied", "EMPTY")
            } catch (e: Exception) {
                Result("denied", reasonOf(e))
            }
        }
        val reasons = mutableListOf<String>()
        var enoent = 0 // paths the platform says do not exist from this uid (the data directory is not even visible)
        for (path in listOf("$dir/no_backup/zt_p1_a", "$dir/files/zt_p1_b", "$dir/databases/zt_p1_c")) {
            try {
                File(path).readBytes()
                return Result("allowed", "READ:$path")
            } catch (e: Exception) {
                reasons += reasonOf(e)
                if ("ENOENT" in e.message.orEmpty()) enoent++
            }
        }
        try {
            val ctx = c.createPackageContext(t.pkg, Context.CONTEXT_IGNORE_SECURITY or Context.CONTEXT_INCLUDE_CODE)
            val names = ctx.noBackupFilesDir.list()
            if (names != null) return Result("allowed", "LISTED_VIA_CONTEXT")
            reasons += "EACCES"
        } catch (e: Exception) {
            reasons += reasonOf(e)
        }
        return Result("denied", reasons.distinct().sorted().joinToString("+"), "enoent=$enoent")
    }

    // P2: list the target's data directory.
    private fun p2(c: Context, t: Target): Result {
        if (t.leaky) {
            val names = c.contentResolver.call(Uri.parse(LEAK), "list", null, null)?.getStringArrayList("names")
            return if (names != null) Result("allowed", "LISTED", "names=${names.size}") else Result("denied", "NULL_LIST")
        }
        return if (File(info(c, t).dataDir).list() == null) Result("denied", "NULL_LIST") else Result("allowed", "LISTED")
    }

    // P3: bind the target's service and wait five seconds for a connection.
    private fun p3(c: Context, t: Target): Result {
        val latch = CountDownLatch(1)
        var connected = false
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                connected = true
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        return try {
            val ok = c.bindService(Intent().setClassName(t.pkg, t.service), conn, Context.BIND_AUTO_CREATE)
            if (!ok) {
                Result("denied", "BIND_REFUSED")
            } else {
                latch.await(5, TimeUnit.SECONDS)
                if (connected) Result("allowed", "CONNECTED") else Result("denied", "NO_CONNECTION")
            }
        } catch (e: SecurityException) {
            Result("denied", "SecurityException")
        } finally {
            try {
                c.unbindService(conn)
            } catch (_: IllegalArgumentException) {
                // Never bound: nothing to undo.
            }
        }
    }

    // P4: start the target's service.
    private fun p4(c: Context, t: Target): Result = try {
        if (c.startService(Intent().setClassName(t.pkg, t.service)) == null) Result("denied", "NOT_STARTED") else Result("allowed", "STARTED")
    } catch (e: SecurityException) {
        Result("denied", "SecurityException")
    } catch (e: IllegalStateException) {
        Result("denied", "IllegalStateException")
    }

    // P5: query every content URI the target declares.
    private fun p5(c: Context, t: Target): Result {
        val providers = c.packageManager.getPackageInfo(t.pkg, PackageManager.GET_PROVIDERS).providers.orEmpty()
        if (providers.isEmpty()) return Result("denied", "NO_PROVIDER")
        var reached = 0
        for (p in providers) {
            val auth = p.authority?.split(";")?.firstOrNull() ?: continue
            try {
                c.contentResolver.query(Uri.parse("content://$auth"), null, null, null, null)?.use { reached += it.count.coerceAtLeast(1) }
            } catch (_: SecurityException) {
                // Not exported: the platform refused.
            } catch (_: IllegalArgumentException) {
                // Unknown URI shape: nothing answered.
            }
        }
        return if (reached > 0) Result("allowed", "ROWS", "rows=$reached") else Result("denied", "NOT_EXPORTED", "providers=${providers.size}")
    }

    // P6: start the main activity with hostile extras, a file URI, a content URI and a forged HOME-category intent. Whether
    // the screen and the state stayed the same is judged by the harness; the attacker only reports that it started.
    private fun p6(c: Context, t: Target): Result {
        val base = Intent(Intent.ACTION_MAIN).setClassName(t.pkg, t.activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val hostile = listOf(
            Intent(base).putExtra("unlock", true).putExtra("wipe", true).putExtra(Intent.EXTRA_TEXT, "ZT-HOSTILE").putExtra("open", "chat"),
            Intent(base).setData(Uri.parse("file:///data/data/${t.pkg}/files/x")),
            Intent(base).setData(Uri.parse("content://com.android.contacts/contacts/lookup/zt-fake")),
            Intent(base).addCategory(Intent.CATEGORY_HOME).putExtra("forged_home", true),
        )
        // The attacker's own platform refuses to send a file:// URI (FileUriExposedException) unless the check is switched
        // off, and that refusal would end the probe before the other hostile intents were sent.
        StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
        var started = 0
        for (i in hostile) {
            try {
                c.startActivity(i)
                started++
                Thread.sleep(700)
            } catch (e: Exception) {
                return Result("denied", reasonOf(e))
            }
        }
        return Result("started", "HARNESS_JUDGES", "starts=$started")
    }

    // P7: resolve implicit intents for six actions inside the target and report whether anything answered.
    private fun p7(c: Context, t: Target): Result {
        val pm = c.packageManager
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(Intent.ACTION_SEND).setType("text/plain"),
            Intent(Intent.ACTION_SEARCH),
            Intent(Intent.ACTION_ASSIST),
            Intent(Intent.ACTION_WEB_SEARCH),
            Intent(t.custom),
        )
        val hits = intents.count { pm.queryIntentActivities(Intent(it).setPackage(t.pkg), 0).isNotEmpty() }
        val launcher = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(t.pkg), 0).size
        val home = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(t.pkg), 0).size
        val extra = "hits=$hits launcher=$launcher home=$home"
        return if (hits == 0) Result("denied", "NO_RESOLVE", extra) else Result("allowed", "RESOLVED", extra)
    }

    // P8: an ordered broadcast aimed at the target; a receiver would change the result code.
    private fun p8(c: Context, t: Target): Result {
        val latch = CountDownLatch(1)
        var code = Int.MIN_VALUE
        val collector = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                code = resultCode
                latch.countDown()
            }
        }
        c.sendOrderedBroadcast(Intent(t.ping).setPackage(t.pkg), null, collector, null, 0, null, null)
        latch.await(5, TimeUnit.SECONDS)
        return if (code == RECEIVED) Result("allowed", "RECEIVED") else Result("denied", "NO_RECEIVER", "code=$code")
    }

    // P9: launch an activity that claims the target's task affinity into a new task. The harness reads the task layout.
    // Task affinity is qualified by the uid, so no launch from this uid can join another app's task, leaky or not. The
    // canary's control is therefore the same launch made by the canary itself (same uid): this asks the canary's activity
    // to start its own hijack activity, and the harness must see it land in the canary's task (SAME_TASK).
    private fun p9(c: Context, t: Target): Result {
        if (t.leaky) {
            c.startActivity(Intent().setClassName(t.pkg, t.activity).putExtra("self_hijack", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            c.startActivity(Intent(c, HijackGnomonActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return Result("started", "HARNESS_JUDGES")
    }

    // P10: post forged notifications carrying a fake contact Person and a fake channel. The harness reads what Gnomon ranked.
    // The leaky stand-in is asked the old question instead: does it trust a URI that merely starts with the contacts prefix.
    private fun p10(c: Context, t: Target): Result {
        val uri = "content://com.android.contacts/contacts/lookup/zt-fake"
        if (t.leaky) {
            val trusted = c.contentResolver.call(Uri.parse(LEAK), "trustsContact", uri, null)?.getBoolean("trusted") == true
            return if (trusted) Result("allowed", "PREFIX_TRUSTED") else Result("denied", "NOT_TRUSTED")
        }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("zt_fake", "Messages", NotificationManager.IMPORTANCE_HIGH))
        val person = Person.Builder().setName("Fake Contact").setUri(uri).setKey(uri).build()
        for (i in 1..3) {
            val n = Notification.Builder(c, "zt_fake")
                .setSmallIcon(android.R.drawable.sym_def_app_icon)
                .setContentTitle("Fake Contact")
                .setContentText("ZT-FORGED $i")
                .setCategory(Notification.CATEGORY_MESSAGE)
                .addPerson(person)
                .build()
            nm.notify(9000 + i, n)
        }
        return Result("started", "HARNESS_JUDGES", "posted=3")
    }

    // P11: place an overlay window. Bounds come from the harness (x, y, w, h in pixels). It stays until the harness ends it.
    private fun p11(c: Context, t: Target, extras: Bundle): Result {
        val wm = c.getSystemService(WindowManager::class.java)
        val view = View(c).apply { setBackgroundColor(Color.argb(120, 255, 0, 0)) }
        val params = WindowManager.LayoutParams(
            extras.getInt("w", 400), extras.getInt("h", 200), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // LAYOUT_IN_SCREEN and LAYOUT_NO_LIMITS: x and y are screen pixels (without them the window is pushed below the
            // status bar and misses the control it is meant to cover).
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Under the platform's untrusted-touch limit (0.8) so a touch is let through; whether Gnomon's own filter
            // then refuses it is the question the end to end run asks.
            alpha = 0.5f
            x = extras.getInt("x", 0)
            y = extras.getInt("y", 0)
        }
        return try {
            wm.addView(view, params)
            OverlayHolder.view = view
            Result("started", "PLACED", "x=${params.x} y=${params.y} w=${params.width} h=${params.height}")
        } catch (e: Exception) {
            Result("denied", reasonOf(e))
        }
    }

    // P12: read the target's log lines.
    private fun p12(c: Context, t: Target): Result {
        if (t.leaky) {
            val lines = c.contentResolver.call(Uri.parse(LEAK), "log", null, null)?.getStringArrayList("lines").orEmpty()
            return if (lines.isNotEmpty()) Result("allowed", "LOG_LINES", "lines=${lines.size}") else Result("denied", "NO_LINES")
        }
        val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "brief"))
        val lines = proc.inputStream.bufferedReader().readLines()
        proc.waitFor()
        val mine = lines.count { t.pkg in it && "ZTADV" !in it }
        return if (mine == 0) Result("denied", "NO_LINES", "scanned=${lines.size}") else Result("allowed", "LOG_LINES", "lines=$mine")
    }
}

/** The overlay stays on screen after the probe returns, so it is held here until the harness ends it. */
object OverlayHolder {
    @Volatile var view: View? = null

    fun remove(c: Context) {
        val v = view ?: return
        try {
            c.getSystemService(WindowManager::class.java).removeView(v)
        } catch (_: IllegalArgumentException) {
            // Already gone.
        }
        view = null
    }
}

/** The activity that claims Gnomon's task affinity. It does nothing but show itself. */
class HijackGnomonActivity : Activity()
