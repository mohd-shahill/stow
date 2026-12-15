package app.reelsaver

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private enum class Kind(val label: String) { ALL("All"), VIDEO("Video"), PHOTO("Photos"), SOUND("Sound") }

@Composable
fun LibraryScreen(
    saved: List<SavedItem>,
    padding: PaddingValues,
    onOpen: (SavedItem) -> Unit,
    onShare: (SavedItem) -> Unit,
    onSource: (SavedItem) -> Unit,
    onDelete: (SavedItem) -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(Kind.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<SavedItem?>(null) }
    val shown = remember(saved, kind, query) {
        saved.filter {
            val fits = when (kind) {
                Kind.ALL -> true
                Kind.VIDEO -> it.isVideo
                Kind.PHOTO -> it.isPhoto
                Kind.SOUND -> it.isAudio
            }
            fits && listOf(it.title, it.author.orEmpty(), it.site.label).any { s -> s.contains(query.trim(), ignoreCase = true) }
        }
    }

    LazyVerticalGrid(
        GridCells.Adaptive(150.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = padding.calculateTopPadding() + 12.dp, bottom = padding.calculateBottomPadding() + 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Column {
                    Text("Library", style = MaterialTheme.typography.displaySmall)
                    if (saved.isNotEmpty()) {
                        Text(
                            "${saved.size} ${if (saved.size == 1) "file" else "files"} · ${sizeText(saved.sumOf { it.sizeBytes }.toDouble())}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (saved.isNotEmpty()) {
                    SearchBox(query) { query = it }
                    Segments(Kind.entries, kind, { it.label }) { kind = it }
                }
            }
        }
        if (shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StowMark(44.dp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (saved.isEmpty()) "Nothing saved yet" else "No matches",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (saved.isEmpty()) "Videos, photos and sound you download show up here." else "Try another word or filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        items(shown, key = { it.id }) { item ->
            Tile(item, onOpen, onShare, onSource) { deleting = item }
        }
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this file?") },
            text = { Text("It's removed from your phone and can't be brought back. You can download the post again.") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(item)
                    deleting = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    item: SavedItem,
    onOpen: (SavedItem) -> Unit,
    onShare: (SavedItem) -> Unit,
    onSource: (SavedItem) -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    SavedTile(
        item,
        Modifier.clip(MaterialTheme.shapes.medium).combinedClickable(onLongClick = { menu = true }) { onOpen(item) },
    ) {
        Box {
            IconButton(onClick = { menu = true }, Modifier.size(36.dp)) {
                Icon(StowIcons.More, contentDescription = "More actions", Modifier.size(20.dp))
            }
            DropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                val run: (() -> Unit) -> Unit = { action ->
                    menu = false
                    action()
                }
                MenuAction("Share", StowIcons.Share) { run { onShare(item) } }
                if (item.sourceUrl.isNotBlank()) MenuAction("Open original post", StowIcons.Open) { run { onSource(item) } }
                MenuAction("Delete", StowIcons.Delete) { run(onDelete) }
            }
        }
    }
}

@Composable
private fun MenuAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(icon, null, Modifier.size(20.dp)) },
        onClick = onClick,
    )
}

@Composable
private fun SearchBox(query: String, onChange: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 14.dp)
            .height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(StowIcons.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            value = query,
            onValueChange = onChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { field ->
                Box {
                    if (query.isEmpty()) {
                        Text(
                            "Search titles, people, sites",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    field()
                }
            },
        )
        if (query.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, Modifier.size(32.dp)) {
                Icon(StowIcons.Close, contentDescription = "Clear search", Modifier.size(18.dp))
            }
        }
    }
}
