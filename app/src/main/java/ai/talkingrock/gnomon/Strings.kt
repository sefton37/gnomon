package ai.talkingrock.gnomon

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/**
 * Every user-facing sentence is looked up through this, never written in code. The real implementation reads Android
 * resources; the unit tests read every strings.xml under res, so the copy functions stay pure and the truthfulness tests run
 * against the text the app ships. A count is always a plural lookup, never a number word built in code.
 */
interface Strings {
    /** The string [id], with [args] filled into its numbered placeholders. */
    fun text(@StringRes id: Int, vararg args: Any): String

    /** The plural form of [id] for [quantity]; [args] fill the placeholders, the count included. */
    fun count(@PluralsRes id: Int, quantity: Int, vararg args: Any): String
}

/** [Strings] over a [Resources], which picks the app's current language. */
class ResourceStrings(private val resources: Resources) : Strings {
    override fun text(id: Int, vararg args: Any): String =
        if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)

    override fun count(id: Int, quantity: Int, vararg args: Any): String =
        resources.getQuantityString(id, quantity, *args)
}

/**
 * The language the screen is in. The platform can report an empty list or a null first entry for a per-app language
 * the app has no resources for (seen on the emulator); the root locale, which draws Latin digits, stands in then.
 */
@Composable
fun currentLocale(): Locale {
    val list = LocalConfiguration.current.locales
    return (if (list.isEmpty) null else list[0]) ?: Locale.ROOT
}

/** The strings for the current configuration; a language change recomposes whatever reads them. */
@Composable
fun rememberStrings(): Strings {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(configuration) { ResourceStrings(context.resources) }
}
