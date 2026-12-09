package ai.talkingrock.ztadversary

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import kotlin.concurrent.thread

/**
 * Started by adb: `--es probe P1 --es kind gnomon|canary --es pkg <gnomon package>`. Runs one probe on a worker thread,
 * writes exactly one result line to the log under the tag ZTADV and finishes. `--es probe P11_STOP` removes the overlay.
 *
 * The harness starts every probe with --activity-multiple-task: a probe activity that is still on top (the overlay probe
 * stays alive on purpose, and a finished probe closes a moment after its line is logged) is otherwise handed the next
 * intent without onCreate running, and that probe is silently dropped.
 */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent?.extras ?: Bundle()
        val id = extras.getString("probe").orEmpty()
        val kind = extras.getString("kind", "gnomon")
        val target = targetFor(kind, extras.getString("pkg", "ai.talkingrock.gnomon"))
        if (id == "P11_STOP") {
            OverlayHolder.remove(this)
            Log.i(TAG, "ZT_PROBE id=P11_STOP target=${target.pkg} outcome=stopped reason=OVERLAY_REMOVED")
            finish()
            return
        }
        if (id == "SECURE_CONTROL") {
            // A window known to carry the secure flag, filled with one loud colour: the harness screencaps it to learn
            // whether this device's screencap honours the flag at all (a flat result proves the flag blanks captures).
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            setContentView(View(this).apply { setBackgroundColor(Color.rgb(255, 0, 255)) })
            Log.i(TAG, "ZT_PROBE id=SECURE_CONTROL target=${target.pkg} outcome=stopped reason=SECURE_WINDOW_UP")
            return
        }
        val app = applicationContext
        if (id == "P11") {
            // A window can only be added from a thread with a looper; a worker thread has none (RuntimeException).
            // The activity closes at once so the victim screen is on top again; the overlay window itself keeps the process
            // alive and is removed by a later P11_STOP.
            val r = Probes.run(app, id, target, extras)
            Log.i(TAG, "ZT_PROBE id=$id target=${target.pkg} outcome=${r.outcome} reason=${r.reason} ${r.extra}".trim())
            finish()
            return
        }
        thread(name = "zt-probe-$id") {
            val r = Probes.run(app, id, target, extras)
            Log.i(TAG, "ZT_PROBE id=$id target=${target.pkg} outcome=${r.outcome} reason=${r.reason} ${r.extra}".trim())
            runOnUiThread { finish() }
        }
    }

    companion object {
        const val TAG = "ZTADV"
    }
}
