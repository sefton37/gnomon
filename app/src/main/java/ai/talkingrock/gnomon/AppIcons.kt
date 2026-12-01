package ai.talkingrock.gnomon

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * What names one icon picture: the component, the package's last-update time (an update can change the picture) and the
 * screen density. Two apps of one package, or one app before and after an update, never share a picture.
 */
data class IconKey(val packageName: String, val activityClass: String, val updatedAt: Long, val density: Int)

/**
 * A byte-bounded cache of pictures, filled on [executor] and never on the caller's thread. [peek] answers at once from
 * memory or with null; a picture that is not there yet (or that could not be loaded) is null, never another app's
 * picture, and the tile stays empty until [request] has delivered it. [deliver] runs the ready callbacks (the main
 * thread on a phone). The class is generic over the picture type so the unit tests can use plain values.
 */
class IconCache<V : Any>(
    maxBytes: Int,
    sizeOf: (V) -> Int,
    private val executor: Executor,
    private val load: (IconKey) -> V?,
    private val deliver: (Runnable) -> Unit = { it.run() },
) {
    private val measure = sizeOf
    private val cache = object : LruCache<IconKey, V>(maxBytes) {
        override fun sizeOf(key: IconKey, value: V): Int = measure(value)
    }
    private val waiting = HashMap<IconKey, MutableList<() -> Unit>>()
    private val missing = HashSet<IconKey>()

    /** The picture if it is in memory now. */
    fun peek(key: IconKey): V? = cache.get(key)

    /** Bytes held now; never more than the bound given at construction. */
    fun bytes(): Int = cache.size()

    /** Loads [key] off the calling thread unless it is cached, known missing or already loading; then calls [ready]. */
    fun request(key: IconKey, ready: () -> Unit) {
        if (cache.get(key) != null) return
        synchronized(waiting) {
            if (key in missing) return
            val list = waiting[key]
            if (list != null) {
                list += ready
                return
            }
            waiting[key] = mutableListOf(ready)
        }
        executor.execute {
            val picture = try {
                load(key)
            } catch (_: RuntimeException) {
                null
            }
            val callbacks = synchronized(waiting) {
                if (picture == null) missing += key else cache.put(key, picture)
                waiting.remove(key).orEmpty()
            }
            if (picture != null) deliver(Runnable { callbacks.forEach { it() } })
        }
    }
}

/** The launcher-API side: reads app icons for the personal profile and keeps one bounded cache for the whole app. */
class AppIcons(context: Context, executor: Executor = Executors.newFixedThreadPool(2)) {
    private val app = context.applicationContext
    private val pm = app.packageManager
    private val launcherApps = app.getSystemService(LauncherApps::class.java)
    private val densityDpi = app.resources.displayMetrics.densityDpi
    private val pixels = (ICON_DP * app.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private val updated = ConcurrentHashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())

    val cache = IconCache<Bitmap>(CACHE_BYTES, { it.byteCount }, executor, ::loadPicture) { main.post(it) }

    /** Forget the remembered update times, so the next lookups see an app that was updated while Gnomon was away. */
    fun refresh() {
        updated.clear()
    }

    fun keyFor(entry: AppEntry): IconKey =
        IconKey(entry.packageName, entry.activityClass, updated.getOrPut(entry.packageName) { updateTime(entry.packageName) }, densityDpi)

    private fun updateTime(pkg: String): Long = try {
        pm.getPackageInfo(pkg, 0).lastUpdateTime
    } catch (_: Exception) {
        0L
    }

    private fun loadPicture(key: IconKey): Bitmap? {
        val component = ComponentName(key.packageName, key.activityClass)
        val drawable: Drawable? = try {
            launcherApps?.getActivityList(key.packageName, Process.myUserHandle())
                ?.firstOrNull { it.componentName == component }?.getIcon(densityDpi)
        } catch (_: RuntimeException) {
            null
        } ?: try {
            pm.getActivityInfo(component, 0).loadIcon(pm)
        } catch (_: Exception) {
            null
        }
        return drawable?.let { draw(it) }
    }

    /** The drawable as the launcher supplied it (an adaptive icon keeps both layers), drawn at the tile's pixel size. */
    private fun draw(d: Drawable): Bitmap {
        val bmp = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, pixels, pixels)
        d.draw(Canvas(bmp))
        return bmp
    }

    companion object {
        const val ICON_DP = 48
        const val CACHE_BYTES = 4 * 1024 * 1024
    }
}

/** The app-wide icon source; null in a preview or a test, where tiles stay empty. */
val LocalAppIcons = compositionLocalOf<AppIcons?> { null }

/**
 * An app's icon in a tile that wears the era's border and ground. The picture is the app's own, never recoloured. The
 * tile is empty until the picture has loaded off the main thread, and never shows another app's picture.
 */
@Composable
fun AppIcon(app: AppEntry, size: Dp, modifier: Modifier = Modifier) {
    val icons = LocalAppIcons.current
    var loaded by remember { mutableIntStateOf(0) }
    val key = remember(app, icons) { icons?.keyFor(app) }
    val picture = if (icons != null && key != null) {
        loaded.let { icons.cache.peek(key) }
    } else {
        null
    }
    LaunchedEffect(key) {
        if (icons != null && key != null && icons.cache.peek(key) == null) icons.cache.request(key) { loaded++ }
    }
    Box(
        modifier
            .size(size)
            .testTag("app_icon")
            .background(Color(Theme.PANEL))
            .eraBorder(Color(Theme.RULE))
            .padding(2.dp),
    ) {
        if (picture != null) {
            val image = remember(picture) { picture.asImageBitmap() }
            Image(bitmap = image, contentDescription = null, modifier = Modifier.fillMaxSize())
        }
    }
}
