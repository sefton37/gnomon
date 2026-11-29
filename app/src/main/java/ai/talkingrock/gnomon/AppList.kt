package ai.talkingrock.gnomon

/** One launchable app: what the drawer shows and what it starts. */
data class AppEntry(val label: String, val packageName: String, val activityClass: String)

/** The drawer list: Gnomon itself left out, sorted by label ignoring case, then filtered by a label substring. */
fun drawerApps(all: List<AppEntry>, ownPackage: String, query: String): List<AppEntry> {
    val q = query.trim()
    return all
        .filter { it.packageName != ownPackage }
        .filter { q.isEmpty() || it.label.contains(q, ignoreCase = true) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
}
