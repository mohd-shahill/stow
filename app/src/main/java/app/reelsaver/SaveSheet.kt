package app.reelsaver

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

sealed interface SheetState {
    data class Working(val message: String) : SheetState
    data class Choosing(val post: Post, val savedBefore: Boolean) : SheetState
    data class Done(val message: String) : SheetState
    data class NeedsLogin(val site: Site, val message: String) : SheetState
    data class Failed(val message: String, val canRetry: Boolean = true) : SheetState
}

/** A sheet over whatever app the link came from. */
@Composable
fun SaveSheet(
    state: SheetState,
    usualQuality: Quality,
    onClose: () -> Unit,
    onLogin: (Site) -> Unit,
    onRetry: () -> Unit,
    onDownload: (Post, Format, VideoChoice?) -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(shown, enter = fadeIn(tween(200))) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close", onClick = onClose)
            )
        }
        AnimatedVisibility(shown, enter = slideInVertically(tween(280)) { it }) {
            Surface(
                modifier = Modifier.statusBarsPadding().widthIn(max = 560.dp).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(
                    Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp)
                        .animateContentSize(tween(220)),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Box(
                        Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                    when (state) {
                        is SheetState.Working -> Message("Getting it ready", state.message) {
                            CircularProgressIndicator(
                                Modifier.size(28.dp), strokeWidth = 3.dp,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                        }
                        is SheetState.Done -> Message(state.message, "You can carry on. It'll be in your library.") {
                            Icon(StowIcons.Check, null, tint = MaterialTheme.colorScheme.tertiary)
                        }
                        is SheetState.Choosing -> Chooser(state.post, state.savedBefore, usualQuality) { f, c -> onDownload(state.post, f, c) }
                        is SheetState.NeedsLogin -> {
                            Message("Log in to ${state.site.label}?", "${state.message} Your login stays on this phone.") {
                                Icon(StowIcons.Link, null)
                            }
                            Buttons("Log in", { onLogin(state.site) }, "Not now", onClose)
                        }
                        is SheetState.Failed -> {
                            Message("That didn't work", state.message) {
                                Icon(StowIcons.Warning, null, tint = MaterialTheme.colorScheme.error)
                            }
                            if (state.canRetry) Buttons("Try again", onRetry, "Close", onClose) else Buttons("Close", onClose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(title: String, detail: String, mark: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier.size(52.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLow),
            contentAlignment = Alignment.Center,
        ) { mark() }
        Column(
            Modifier.weight(1f).heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Buttons(main: String, onMain: () -> Unit, other: String? = null, onOther: () -> Unit = {}) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (other != null) {
            FilledTonalButton(onOther, Modifier.weight(1f).height(52.dp), shape = MaterialTheme.shapes.medium) { Text(other) }
        }
        Button(onMain, Modifier.weight(1f).height(52.dp), shape = MaterialTheme.shapes.medium) { Text(main) }
    }
}

@Composable
private fun Chooser(post: Post, savedBefore: Boolean, usual: Quality, onDownload: (Format, VideoChoice?) -> Unit) {
    val video = post.firstVideo
    val choices = video?.choices.orEmpty()
    val soundOnly = post.videos == 0
    val startWithSound = soundOnly || (usual == Quality.AUDIO && post.hasAudio)
    var format by remember(post) { mutableStateOf(if (startWithSound) Format.AUDIO else Format.VIDEO) }
    var picked by remember(post) {
        mutableIntStateOf(post.choiceFor(usual)?.let { choices.indexOf(it) }?.coerceAtLeast(0) ?: 0)
    }

    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(
            post.thumbnailUrl, if (soundOnly) StowIcons.Sound else StowIcons.Video,
            Modifier.size(76.dp).clip(MaterialTheme.shapes.medium),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                post.title ?: "Post by ${post.username ?: "unknown"}",
                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                SiteName(post.site)
                val single = post.items.singleOrNull()
                val facts = listOfNotNull(
                    if (single == null) post.summary else null,
                    single?.durationSec?.takeIf { it >= 1 }?.let { durationText(it) },
                    post.username?.takeIf { post.title != null },
                ).joinToString(" · ")
                Text(
                    facts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (!soundOnly && post.hasAudio) {
        Segments(
            Format.entries, format, { if (it == Format.VIDEO) "Video" else "Sound only" },
            icon = { if (it == Format.VIDEO) StowIcons.Video else StowIcons.Sound },
        ) { format = it }
    }

    if (format == Format.VIDEO) {
        if (choices.any { it.shortSide > 0 }) QualityList(choices, video?.durationSec ?: 0.0, picked) { picked = it }
        if (post.videos > 1) Note("The other videos in this post get the closest quality.")
    } else {
        Note(
            "Saved to Music as the original sound, not converted." +
                if (post.photos > 0) " Photos in this post are skipped." else ""
        )
    }
    if (savedBefore) Note("You've saved this post before.")

    Buttons(
        if (format == Format.AUDIO) "Save sound" else "Download",
        { onDownload(format, if (format == Format.VIDEO && picked > 0) choices.getOrNull(picked) else null) },
    )
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** The bar behind each row is its share of the biggest file, so size and quality read together. */
@Composable
private fun QualityList(choices: List<VideoChoice>, duration: Double, picked: Int, onPick: (Int) -> Unit) {
    val biggest = choices.maxOf { it.size(duration) }.coerceAtLeast(1)
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.heightIn(max = 300.dp).clip(shape).verticalScroll(rememberScrollState()).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        choices.forEachIndexed { i, c ->
            val on = i == picked
            val size = c.size(duration)
            val fill = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .drawBehind { drawRect(fill, size = Size(this.size.width * (size.toFloat() / biggest), this.size.height)) }
                    .border(1.5.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, shape)
                    .selectable(on, role = Role.RadioButton) { onPick(i) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (i == 0 && choices.size > 1) "${c.headline} · best" else c.headline,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (c.detail.isNotEmpty()) {
                        Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (size > 0) Text(sizeText(size.toDouble()), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
