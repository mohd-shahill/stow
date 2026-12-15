package app.reelsaver

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
fun SettingsScreen(
    prefs: Prefs,
    loggedIn: Set<Site>,
    engineVersion: String?,
    engineStatus: String?,
    updating: Boolean,
    appVersion: String,
    padding: PaddingValues,
    onChange: ((Prefs) -> Prefs) -> Unit,
    onLogIn: (Site) -> Unit,
    onLogOut: (Site) -> Unit,
    onUpdateEngine: () -> Unit,
) {
    var pickQuality by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = padding.calculateTopPadding() + 12.dp, bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item { Text("Settings", style = MaterialTheme.typography.displaySmall) }
        item {
            Group("Downloads") {
                Toggle("Ask before each download", "Choose video or sound, and the quality.", prefs.askEachTime) { on ->
                    onChange { it.copy(askEachTime = on) }
                }
                Line()
                Choice(
                    "Usual quality",
                    if (prefs.askEachTime) "Already picked when Stow asks, and used when you paste several links." else "Used for every download.",
                    prefs.quality.label,
                ) { pickQuality = true }
                Line()
                Toggle("Wi-Fi only", "Downloads wait until you're on Wi-Fi.", prefs.wifiOnly) { on -> onChange { it.copy(wifiOnly = on) } }
            }
        }
        item {
            Group("Look") {
                Segments(ThemeMode.entries, prefs.theme, { it.label }, Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { mode ->
                    onChange { it.copy(theme = mode) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Line()
                    Toggle("Use my phone's colours", "Match your wallpaper instead of Stow's own colours.", prefs.phoneColors) { on ->
                        onChange { it.copy(phoneColors = on) }
                    }
                }
            }
        }
        item {
            Group("Logins", "Only needed for posts a site hides from visitors. Logins stay on this phone.") {
                Site.entries.filter { it.canLogIn }.forEachIndexed { i, site ->
                    if (i > 0) Line()
                    val on = site in loggedIn
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SiteName(site, Modifier.weight(1f))
                        TextButton(onClick = { if (on) onLogOut(site) else onLogIn(site) }) { Text(if (on) "Log out" else "Log in") }
                    }
                }
            }
        }
        item {
            Group("Downloader", "Sites change often. If downloads start failing, update this first. It also checks once a day.") {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("yt-dlp", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            engineStatus ?: engineVersion ?: "Updates itself on your first download",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onUpdateEngine, enabled = !updating) { Text(if (updating) "Updating…" else "Update") }
                }
            }
        }
        item {
            Text(
                "Stow $appVersion\nFiles are saved to the ${GallerySaver.FOLDER} folder in Movies, Pictures and Music.",
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (pickQuality) {
        AlertDialog(
            onDismissRequest = { pickQuality = false },
            title = { Text("Usual quality") },
            text = {
                Column(Modifier.selectableGroup()) {
                    Quality.entries.forEach { q ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(q == prefs.quality, role = Role.RadioButton) {
                                onChange { it.copy(quality = q) }
                                pickQuality = false
                            },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(q == prefs.quality, onClick = null)
                            Text(q.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickQuality = false }) { Text("Cancel") } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        )
    }
}

@Composable
private fun Group(title: String, note: String? = null, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(title)
        Panel { Column { content() } }
        if (note != null) {
            Text(
                note, Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Line() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onCheckedChange = null)
    }
}

@Composable
private fun Choice(title: String, detail: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}
