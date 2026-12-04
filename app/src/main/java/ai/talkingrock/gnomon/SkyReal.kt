package ai.talkingrock.gnomon

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The six bands of the sky, from the sun's elevation: night, astronomical, nautical and civil twilight, the golden
 * hour above the horizon, and day. Each era maps the bands into its own palette.
 */
enum class SkyBand {
    NIGHT, ASTRONOMICAL, NAUTICAL, CIVIL, GOLDEN, DAY;

    companion object {
        fun of(sunElevation: Double): SkyBand = when {
            sunElevation < -18.0 -> NIGHT
            sunElevation < -12.0 -> ASTRONOMICAL
            sunElevation < -6.0 -> NAUTICAL
            sunElevation < Astro.HORIZON -> CIVIL
            sunElevation < 6.0 -> GOLDEN
            else -> DAY
        }
    }
}

/** What the astronomy said for one frame: the sun, the moon, and which hemisphere the view faces. Plain data. */
class SkyScene(val sun: Astro.SunPos, val moon: Astro.MoonState, val southern: Boolean) {
    val band: SkyBand get() = SkyBand.of(sun.elevation)

    companion object {
        /** The only place the astronomy runs for a frame; the frame cache calls it on a cache miss and nowhere else. */
        fun at(place: Place, utcMillis: Long): SkyScene =
            SkyScene(Astro.sunPosition(utcMillis, place.lat, place.lon), Astro.moonState(utcMillis, place.lat, place.lon), place.lat < 0.0)
    }
}

/**
 * The instant a frame is for, given by the caller at the boundary: the UTC instant, the local date (as an epoch day)
 * and the local minute of the day. The date and the ten-minute step of the minute are what key the frame cache.
 */
class SkyMoment(val utcMillis: Long, val localDay: Long, val minuteOfDay: Int)

/**
 * Shared geometry of the real sky. The view faces the equator (south in the north, north in the south). Screen x is the
 * azimuth around the full circle with the equator-facing direction in the middle, so the sun rises on the left and sets
 * on the right in the north and the mirror in the south. Screen y is the elevation: the horizon is 70 percent of the
 * way down, 90 degrees is 12 percent down.
 */
object SkyReal {
    private const val HORIZON_FRACTION = 0.70
    private const val ZENITH_FRACTION = 0.12

    /** A disc is drawn while its centre is above this elevation, so it can rise out of the ridges. */
    private const val VISIBLE_BELOW = -1.0

    /** Column and row of a direction on a [width] by [height] frame. */
    fun cell(width: Int, height: Int, azimuth: Double, elevation: Double, southern: Boolean): IntArray {
        val equatorward = if (southern) 0.0 else 180.0
        val rel = ((azimuth - equatorward + 540.0) % 360.0) - 180.0
        val x = ((rel + 180.0) / 360.0 * width).toInt().coerceIn(0, width - 1)
        val y = (height * HORIZON_FRACTION - elevation / 90.0 * (height * (HORIZON_FRACTION - ZENITH_FRACTION))).toInt()
        return intArrayOf(x, y)
    }

    fun sunVisible(scene: SkyScene): Boolean = scene.sun.elevation > VISIBLE_BELOW

    fun moonVisible(moon: Astro.MoonState): Boolean = moon.elevation > VISIBLE_BELOW

    fun sunCell(width: Int, height: Int, scene: SkyScene): IntArray? =
        if (sunVisible(scene)) cell(width, height, scene.sun.azimuth, scene.sun.elevation, scene.southern) else null

    fun moonCell(width: Int, height: Int, scene: SkyScene): IntArray? =
        if (moonVisible(scene.moon)) cell(width, height, scene.moon.azimuth, scene.moon.elevation, scene.southern) else null

    /** Stars show while the sun is below the nautical twilight edge. */
    fun starsShown(scene: SkyScene): Boolean = scene.band <= SkyBand.NAUTICAL

    /**
     * Whether the moon-disc pixel ([dx], [dy] from the centre, y down) of radius [r] is lit. The pixel's sphere normal
     * is tested against the direction of the sun, built from the phase angle and the sun's direction in the screen
     * frame: an exact elliptical terminator, with the bright limb toward the sun in either hemisphere.
     */
    fun moonLit(dx: Int, dy: Int, r: Int, moon: Astro.MoonState): Boolean {
        val u = dx / (r + 0.5)
        val v = -dy / (r + 0.5)
        val z = sqrt((1.0 - u * u - v * v).coerceAtLeast(0.0))
        val phase = Math.toRadians(moon.phaseAngle)
        val towardSun = u * sin(moon.litDirection) + v * cos(moon.litDirection)
        return sin(phase) * towardSun + cos(phase) * z > 1e-9
    }

    /** Calls [paint] for every cell of the disc of radius [r] at ([cx], [cy]) that lies in rows above [limit]. */
    inline fun disc(width: Int, limit: Int, cx: Int, cy: Int, r: Int, paint: (x: Int, y: Int, dx: Int, dy: Int) -> Unit) {
        for (dy in -r..r) for (dx in -r..r) {
            val x = cx + dx
            val y = cy + dy
            if (dx * dx + dy * dy <= r * r && x in 0 until width && y in 0 until limit) paint(x, y, dx, dy)
        }
    }

    /** Draws the lit part of the moon, if it is above the horizon: [colourAt] gives each lit pixel's colour. */
    fun drawMoon(px: IntArray, width: Int, height: Int, limit: Int, scene: SkyScene, r: Int, colourAt: (dx: Int, dy: Int) -> Int) {
        val c = moonCell(width, height, scene) ?: return
        disc(width, limit, c[0], c[1], r) { x, y, dx, dy ->
            if (moonLit(dx, dy, r, scene.moon)) px[y * width + x] = colourAt(dx, dy)
        }
    }

    /** Draws the sun disc, if it is above the horizon: [colourAt] gives each pixel's colour. */
    fun drawSun(px: IntArray, width: Int, height: Int, limit: Int, scene: SkyScene, r: Int, colourAt: (dx: Int, dy: Int) -> Int) {
        val c = sunCell(width, height, scene) ?: return
        disc(width, limit, c[0], c[1], r) { x, y, dx, dy -> px[y * width + x] = colourAt(dx, dy) }
    }

    /** The era ridges' own sky phase for a band, for the colours that vary with the light. */
    fun phaseOf(band: SkyBand): SkyPhase = when (band) {
        SkyBand.NIGHT, SkyBand.ASTRONOMICAL -> SkyPhase.NIGHT
        SkyBand.NAUTICAL, SkyBand.CIVIL, SkyBand.GOLDEN -> SkyPhase.DUSK
        SkyBand.DAY -> SkyPhase.DAY
    }
}
