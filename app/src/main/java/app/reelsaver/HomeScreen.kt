package app.reelsaver

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val Featured = listOf(
    Site.INSTAGRAM, Site.YOUTUBE, Site.TIKTOK, Site.X, Site.REDDIT, Site.FACEBOOK, Site.PINTEREST, Site.SOUNDCLOUD,
    Site.TWITCH, Site.BLUESKY, Site.VIMEO, Site.DAILYMOTION, Site.LINKEDIN, Site.STREAMABLE, Site.IMGUR,
)

@Composable
fun HomeScreen(
    jobs: List<Job>,
    saved: List<SavedItem>,
    padding: PaddingValues,
    readClipboard: () -> String?,
    onDownload: (List<PostLink>) -> Unit,
    onCancel: (Job) -> Unit,
    onRetry: (Job) -> Unit,
    onClear: () -> Unit,
    onOpen: (SavedItem) -> Unit,
    onSeeAll: () -> Unit,
) {
    val active = jobs.filter { it.state != Job.State.DONE }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = padding.calculateTopPadding() + 12.dp, bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StowMark(26.dp)
                    Text("Stow", style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.height(28.dp))
                Text("Paste a link,\nkeep the video.", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(20.dp))
                LinkBox(readClipboard, onDownload)
            }
        }
        if (active.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTitle("Downloads") {
                        if (active.any { it.state == Job.State.FAILED }) TextButton(onClick = onClear) { Text("Clear failed") }
                    }
                    Panel {
                        Column(Modifier.padding(vertical = 6.dp).animateContentSize()) {
                            active.forEach { JobRow(it, onCancel, onRetry) }
                        }
                    }
                }
            }
        }
        if (saved.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTitle("Saved lately") { TextButton(onClick = onSeeAll) { Text("See all") } }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(saved.take(12), key = { it.id }) { item ->
                            SavedTile(item, Modifier.width(140.dp).clip(MaterialTheme.shapes.medium).clickable { onOpen(item) })
                        }
                    }
                }
            }
        } else if (active.isEmpty()) {
            item { ShareTip() }
        }
        item { WorksWith() }
    }
}

@Composable
private fun LinkBox(readClipboard: () -> String?, onDownload: (List<PostLink>) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val links = remember(text) { Links.parseAll(text) }
    val focus = LocalFocusManager.current
    Panel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).padding(top = 4.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 4,
                    decorationBox = { field ->
                        Box {
                            if (text.isEmpty()) {
                                Text(
                                    "Link to a post or video. Several links work too.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            field()
                        }
                    },
                )
                if (text.isNotEmpty()) {
                    IconButton(onClick = { text = "" }, Modifier.size(32.dp)) {
                        Icon(StowIcons.Close, contentDescription = "Clear", Modifier.size(20.dp))
                    }
                }
            }
            if (links.size == 1) SiteName(links[0].site)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(
                    onClick = {
                        val pasted = readClipboard()?.trim().orEmpty()
                        if (pasted.isNotEmpty()) text = if (text.isBlank()) pasted else "${text.trimEnd()}\n$pasted"
                    },
                    modifier = Modifier.height(50.dp),
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(horizontal = 18.dp),
                ) {
                    Icon(StowIcons.Paste, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Paste")
                }
                Button(
                    onClick = {
                        focus.clearFocus()
                        onDownload(links)
                        text = ""
                    },
                    enabled = links.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Text(if (links.size > 1) "Download ${links.size} links" else "Download")
                }
            }
        }
    }
}

@Composable
private fun JobRow(job: Job, onCancel: (Job) -> Unit, onRetry: (Job) -> Unit) {
    val failed = job.state == Job.State.FAILED
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Thumb(job.thumbnailUrl, if (failed) StowIcons.Warning else StowIcons.Video, Modifier.size(52.dp).clip(MaterialTheme.shapes.small))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(job.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (job.percent != null && !failed) "${job.message} · ${job.percent}%" else job.message,
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (failed) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (job.state == Job.State.RUNNING) {
                val bar = Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).clip(CircleShape)
                val track = MaterialTheme.colorScheme.surfaceContainerHighest
                if (job.percent == null) LinearProgressIndicator(bar, trackColor = track)
                else LinearProgressIndicator(progress = { job.percent / 100f }, modifier = bar, trackColor = track, gapSize = 0.dp, drawStopIndicator = {})
            }
        }
        if (failed) {
            IconButton(onClick = { onRetry(job) }, enabled = job.sourceUrl.isNotBlank()) {
                Icon(StowIcons.Retry, contentDescription = "Try again")
            }
        } else {
            IconButton(onClick = { onCancel(job) }) { Icon(StowIcons.Close, contentDescription = "Cancel download") }
        }
    }
}

@Composable
private fun ShareTip() {
    Panel {
        Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(44.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(StowIcons.Share, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Quicker: share it to Stow", style = MaterialTheme.typography.titleSmall)
                Text(
                    "In Instagram, YouTube or any other app, tap Share and pick Stow.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorksWith() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("Works with")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Featured.forEach { site ->
                SiteName(
                    site,
                    Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Text(
            "Many other sites work too. Paste the link and see.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
