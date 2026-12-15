package app.reelsaver

import android.Manifest
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Download", StowIcons.Save), LIBRARY("Library", StowIcons.Grid), SETTINGS("Settings", StowIcons.Tune)
}

class MainActivity : ComponentActivity() {

    private var loggedIn by mutableStateOf(emptySet<Site>())
    private var engineVersion by mutableStateOf<String?>(null)
    private var engineStatus by mutableStateOf<String?>(null)
    private var updating by mutableStateOf(false)
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 && !Notifications.canPost(this)) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { AppTheme { Screens() } }
    }

    override fun onResume() {
        super.onResume()
        loggedIn = Site.entries.filter { it.canLogIn && Accounts.isLoggedIn(it) }.toSet()
        engineVersion = YtDlp.version(this)
        lifecycleScope.launch { Library.refresh(applicationContext) }
    }

    @Composable
    private fun Screens() {
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        val saved by Library.items.collectAsState()
        val prefs by Settings.prefs.collectAsState()
        val jobs by remember { DownloadQueue.jobs(applicationContext) }.collectAsState(initial = emptyList())
        val appVersion = remember { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }
        val holder = rememberSaveableStateHolder()
        BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(t.icon, null, Modifier.size(24.dp)) },
                            label = { Text(t.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        )
                    }
                }
            },
        ) { padding ->
            holder.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.HOME -> HomeScreen(
                        jobs = jobs,
                        saved = saved,
                        padding = padding,
                        readClipboard = ::clipboardText,
                        onDownload = { links -> startActivity(ShareActivity.intent(this, links.map { it.url })) },
                        onCancel = { DownloadQueue.cancel(applicationContext, it.id) },
                        onRetry = {
                            DownloadQueue.clearFinished(applicationContext)
                            startActivity(ShareActivity.intent(this, listOf(it.sourceUrl)))
                        },
                        onClear = { DownloadQueue.clearFinished(applicationContext) },
                        onOpen = { openSaved(this, it) },
                        onSeeAll = { tab = Tab.LIBRARY },
                    )
                    Tab.LIBRARY -> LibraryScreen(
                        saved = saved,
                        padding = padding,
                        onOpen = { openSaved(this, it) },
                        onShare = { shareSaved(this, it) },
                        onSource = { openLink(this, it.sourceUrl) },
                        onDelete = ::delete,
                    )
                    Tab.SETTINGS -> SettingsScreen(
                        prefs = prefs,
                        loggedIn = loggedIn,
                        engineVersion = engineVersion,
                        engineStatus = engineStatus,
                        updating = updating,
                        appVersion = appVersion,
                        padding = padding,
                        onChange = { change -> Settings.update(applicationContext, change) },
                        onLogIn = { startActivity(LoginActivity.intent(this, it)) },
                        onLogOut = {
                            Accounts.logOut(it)
                            loggedIn = loggedIn - it
                        },
                        onUpdateEngine = ::updateEngine,
                    )
                }
            }
        }
    }

    private fun delete(item: SavedItem) {
        lifecycleScope.launch {
            if (!Library.delete(applicationContext, item)) {
                Toast.makeText(this@MainActivity, "Couldn't delete it. Try from your gallery app.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateEngine() {
        updating = true
        engineStatus = null
        lifecycleScope.launch {
            val result = YtDlp.updateNow(applicationContext)
            engineVersion = YtDlp.version(this@MainActivity)
            engineStatus = listOfNotNull(engineVersion, result).joinToString(" · ")
            updating = false
        }
    }

    private fun clipboardText(): String? =
        getSystemService(ClipboardManager::class.java)
            ?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
}
