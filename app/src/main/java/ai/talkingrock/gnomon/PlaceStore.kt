package ai.talkingrock.gnomon

/**
 * The picked place, stored beside the era through the same [EraSettings] interface under its own key. Only a pick is
 * stored: the value is the city's name and its coordinates rounded to 0.01 degree. A place derived from the time zone
 * is never written. A missing or corrupt value loads as no pick and never throws.
 */
class PlaceStore(private val settings: EraSettings) {
    fun load(): Place? {
        val stored = try {
            settings.read(KEY)
        } catch (_: RuntimeException) {
            null
        }
        return PlaceCodec.decode(stored)
    }

    fun save(place: Place) {
        if (place.source != PlaceSource.PICKED) return
        settings.write(KEY, PlaceCodec.encode(place))
    }

    /** Back to the time zone: an empty value is not a place, so it loads as no pick. */
    fun clear() {
        settings.write(KEY, "")
    }

    companion object {
        const val KEY = "place"
    }
}
