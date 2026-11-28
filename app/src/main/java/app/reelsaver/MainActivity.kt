package app.reelsaver

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var loggedIn by mutableStateOf(false)
    private var askEachTime by mutableStateOf(true)
    private var ytVersion by mutableStateOf<String?>(null)
    private var ytStatus by mutableStateOf<String?>(null)
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 && !Notifications.canPost(this)) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            AppTheme {
                MainScreen(
                    loggedIn = loggedIn,
                    askEachTime = askEachTime,
                    ytVersion = ytVersion,
                    ytStatus = ytStatus,
                    onUpdateYouTube = ::updateYouTube,
                    onAskEachTimeChange = {
                        askEachTime = it
                        Settings.setAskEachTime(this, it)
                    },
                    onDownload = ::startDownload,
                    readClipboard = ::clipboardText,
                    onLogin = { startActivity(Intent(this, LoginActivity::class.java)) },
                    onLogout = { Session.logOut { loggedIn = false } },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loggedIn = Session.isLoggedIn()
        askEachTime = Settings.askEachTime(this)
        ytVersion = YouTubeEngine.version(this)
    }

    private fun updateYouTube() {
        ytStatus = UPDATING
        lifecycleScope.launch {
            ytStatus = YouTubeEngine.updateNow(this@MainActivity)
            ytVersion = YouTubeEngine.version(this@MainActivity)
        }
    }

    private fun startDownload(link: String) {
        startActivity(
            Intent(this, ShareActivity::class.java)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, link)
        )
    }

    private fun clipboardText(): String? =
        getSystemService(ClipboardManager::class.java)
            ?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
}

private const val UPDATING = "Updating…"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    loggedIn: Boolean,
    askEachTime: Boolean,
    ytVersion: String?,
    ytStatus: String?,
    onUpdateYouTube: () -> Unit,
    onAskEachTimeChange: (Boolean) -> Unit,
    onDownload: (String) -> Unit,
    readClipboard: () -> String?,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    var link by rememberSaveable { mutableStateOf("") }
    val workFlow = remember { WorkManager.getInstance(context).getWorkInfosByTagFlow(DownloadQueue.TAG) }
    val jobs by workFlow.collectAsState(initial = emptyList())
    val recent = jobs.sortedByDescending { info ->
        info.tags.firstOrNull { it.startsWith(DownloadQueue.TIME_PREFIX) }
            ?.removePrefix(DownloadQueue.TIME_PREFIX)?.toLongOrNull() ?: 0L
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Reel Saver") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Download from Instagram, X or YouTube", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = link,
                            onValueChange = { link = it },
                            label = { Text("Instagram, X or YouTube link") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { readClipboard()?.let { link = it.trim() } }) { Text("Paste") }
                            Button(
                                onClick = { onDownload(link) },
                                enabled = Links.parse(link) != null,
                            ) { Text("Download") }
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Fastest way", style = MaterialTheme.typography.titleMedium)
                        Text("1. Open the reel, video or post in Instagram, X or YouTube.")
                        Text("2. Instagram: tap Share (the paper plane), then Share to… or More. X: tap Share, then Share via…. YouTube: tap Share.")
                        Text("3. Pick Reel Saver, then the format and quality. Videos go to Movies/${GallerySaver.FOLDER}, " +
                            "photos to Pictures/${GallerySaver.FOLDER}, audio to Music/${GallerySaver.FOLDER}.")
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Ask for format and quality", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (askEachTime) "On: choose MP4 or M4A and the resolution each time."
                                else "Off: always saves the best-quality video, no questions.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(checked = askEachTime, onCheckedChange = onAskEachTimeChange)
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Instagram account", style = MaterialTheme.typography.titleMedium)
                        if (loggedIn) {
                            Text("Logged in. The app uses your login to fetch posts, including private accounts you follow.")
                            OutlinedButton(onClick = onLogout) { Text("Log out") }
                        } else {
                            Text("Not logged in. Public posts download without an account. If Instagram blocks a download, log in here once.")
                            Button(onClick = onLogin) { Text("Log in (optional)") }
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("YouTube engine", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "yt-dlp ${ytVersion ?: "(updates itself on your first YouTube link)"}. " +
                                "It checks for a new version once a day. If a YouTube download fails, update it here.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (ytStatus != null) Text(ytStatus, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = onUpdateYouTube, enabled = ytStatus != UPDATING) {
                            Text("Update YouTube engine")
                        }
                    }
                }
            }
            if (recent.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Recent downloads", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { WorkManager.getInstance(context).pruneWork() }) { Text("Clear") }
                    }
                }
                items(recent, key = { it.id.toString() }) { JobRow(it) }
            }
        }
    }
}

@Composable
private fun JobRow(info: WorkInfo) {
    val title = info.tags.firstOrNull { it.startsWith(DownloadQueue.TITLE_PREFIX) }
        ?.removePrefix(DownloadQueue.TITLE_PREFIX) ?: "Download"
    val status = when (info.state) {
        WorkInfo.State.RUNNING -> info.progress.getString(DownloadWorker.KEY_PROGRESS) ?: "Downloading…"
        WorkInfo.State.SUCCEEDED -> info.outputData.getString(DownloadWorker.KEY_MESSAGE) ?: "Saved"
        WorkInfo.State.FAILED -> "Failed: " + (info.outputData.getString(DownloadWorker.KEY_MESSAGE) ?: "unknown error")
        WorkInfo.State.CANCELLED -> "Cancelled"
        else -> "Waiting…"
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
    }
}
