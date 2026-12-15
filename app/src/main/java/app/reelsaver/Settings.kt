package app.reelsaver

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What to save when the app doesn't ask, and what's preselected when it does. */
enum class Quality(val label: String, val maxShortSide: Int?) {
    BEST("Best available", null),
    P1080("Up to 1080p", 1080),
    P720("Up to 720p", 720),
    P480("Up to 480p", 480),
    AUDIO("Sound only", null),
}

enum class ThemeMode(val label: String) { SYSTEM("Auto"), LIGHT("Light"), DARK("Dark") }

data class Prefs(
    val askEachTime: Boolean = true,
    val quality: Quality = Quality.BEST,
    val wifiOnly: Boolean = false,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val phoneColors: Boolean = false,
)

object Settings {
    private val state = MutableStateFlow(Prefs())
    val prefs: StateFlow<Prefs> = state

    private fun store(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(context: Context) {
        val s = store(context)
        state.value = Prefs(
            askEachTime = s.getBoolean("ask_each_time", true),
            quality = Quality.entries.firstOrNull { it.name == s.getString("quality", null) } ?: Quality.BEST,
            wifiOnly = s.getBoolean("wifi_only", false),
            theme = ThemeMode.entries.firstOrNull { it.name == s.getString("theme", null) } ?: ThemeMode.SYSTEM,
            phoneColors = s.getBoolean("phone_colors", false),
        )
    }

    fun update(context: Context, change: (Prefs) -> Prefs) {
        val p = change(state.value)
        state.value = p
        store(context).edit()
            .putBoolean("ask_each_time", p.askEachTime)
            .putString("quality", p.quality.name)
            .putBoolean("wifi_only", p.wifiOnly)
            .putString("theme", p.theme.name)
            .putBoolean("phone_colors", p.phoneColors)
            .apply()
    }
}
