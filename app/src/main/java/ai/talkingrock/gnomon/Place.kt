package ai.talkingrock.gnomon

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Where a place came from: the time zone's representative point, or a city the person picked. */
enum class PlaceSource { ZONE, PICKED }

/** A named point on the earth. Degrees, north and east positive. */
class Place(val name: String, val lat: Double, val lon: Double, val source: PlaceSource) {
    /** Identity for the frame cache: the name and the point at the precision that is stored. */
    val key: String get() = PlaceCodec.encode(this)
}

class ZoneRow(val id: String, val country: String, val lat: Double, val lon: Double)

/**
 * The bundled time-zone points (tz database zone.tab plus link aliases, public domain): one representative point per
 * zone id. Tab separated: id, country, latitude, longitude; '#' lines are comments.
 */
class ZoneTable private constructor(val rows: List<ZoneRow>) {
    private val byId: Map<String, ZoneRow> = rows.associateBy { it.id }

    fun find(zoneId: String?): ZoneRow? = if (zoneId == null) null else byId[zoneId]

    companion object {
        fun parse(text: String): ZoneTable {
            val rows = ArrayList<ZoneRow>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split('\t')
                if (f.size != 4) continue
                val lat = f[2].toDoubleOrNull() ?: continue
                val lon = f[3].toDoubleOrNull() ?: continue
                rows += ZoneRow(f[0], f[1], lat, lon)
            }
            return ZoneTable(rows)
        }
    }
}

class CityRow(val name: String, val country: String, val lat: Double, val lon: Double) {
    fun toPlace(): Place = Place(name, lat, lon, PlaceSource.PICKED)
}

/** The bundled picker list: Natural Earth populated places (public domain), ASCII names. Same four columns as the zones. */
class CityTable private constructor(val rows: List<CityRow>) {
    /** Names that start with [query] first, then names that contain it, at most [limit]; a blank query finds nothing. */
    fun search(query: String, limit: Int): List<CityRow> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty() || limit <= 0) return emptyList()
        val starts = ArrayList<CityRow>()
        val contains = ArrayList<CityRow>()
        for (r in rows) {
            val n = r.name.lowercase(Locale.ROOT)
            if (n.startsWith(q)) { starts += r; if (starts.size >= limit) break } else if (contains.size < limit && n.contains(q)) contains += r
        }
        return (starts + contains).take(limit)
    }

    companion object {
        fun parse(text: String): CityTable {
            val rows = ArrayList<CityRow>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split('\t')
                if (f.size != 4) continue
                val lat = f[2].toDoubleOrNull() ?: continue
                val lon = f[3].toDoubleOrNull() ?: continue
                rows += CityRow(f[0], f[1], lat, lon)
            }
            return CityTable(rows)
        }
    }
}

/** The stored form of a picked place: `name|lat|lon`, coordinates at 0.01 degree. Anything else is not a place. */
object PlaceCodec {
    private val SHAPE = Regex("^([ -{}-~]{1,80})\\|(-?\\d{1,2}\\.\\d{2})\\|(-?\\d{1,3}\\.\\d{2})$")

    fun encode(place: Place): String =
        place.name + "|" + String.format(Locale.ROOT, "%.2f", place.lat) + "|" + String.format(Locale.ROOT, "%.2f", place.lon)

    /** A picked place, or null for a missing, malformed or out-of-range value. Never throws. */
    fun decode(raw: String?): Place? {
        if (raw == null || raw.length > 120) return null
        val m = SHAPE.matchEntire(raw) ?: return null
        val lat = m.groupValues[2].toDouble()
        val lon = m.groupValues[3].toDouble()
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Place(m.groupValues[1], lat, lon, PlaceSource.PICKED)
    }
}

object Places {
    /**
     * The place the sky is drawn for: a valid pick wins, else the zone point for [zoneId], else none. Pure: both inputs
     * are arguments. A zone the table does not hold (UTC, a custom offset, an unknown id) gives no place, and the sky
     * falls back to the clock mapping rather than inventing a location.
     */
    fun resolve(zoneId: String?, picked: Place?, zones: ZoneTable): Place? {
        if (picked != null) return picked
        val row = zones.find(zoneId) ?: return null
        return Place(row.id.substringAfterLast('/').replace('_', ' '), row.lat, row.lon, PlaceSource.ZONE)
    }
}

/** The place the home sky is drawn for, as Compose state: the sky redraws when it changes. Null means the clock fallback. */
object SkyPlace {
    private var place: Place? by mutableStateOf(null)

    var current: Place?
        get() = place
        set(value) { place = value }
}
