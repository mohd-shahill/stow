package app.reelsaver

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.util.Size
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** The logo: a play triangle pointing down into a tray. Same geometry as the launcher icon. */
@Composable
fun StowMark(size: Dp, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onBackground
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.size(size)) {
        val u = this.size.width / 48f
        val tray = Path().apply {
            moveTo(7 * u, 27 * u)
            lineTo(7 * u, 33 * u)
            quadraticTo(7 * u, 41 * u, 15 * u, 41 * u)
            lineTo(33 * u, 41 * u)
            quadraticTo(41 * u, 41 * u, 41 * u, 33 * u)
            lineTo(41 * u, 27 * u)
        }
        drawPath(tray, ink, style = Stroke(5 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val play = Path().apply {
            moveTo(15.5f * u, 10 * u)
            lineTo(32.5f * u, 10 * u)
            lineTo(24 * u, 26 * u)
            close()
        }
        drawPath(play, accent)
        drawPath(play, accent, style = Stroke(5 * u, join = StrokeJoin.Round))
    }
}

/** White (or dark grey) block that groups related controls. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        action()
    }
}

/** Coloured dot and name. */
@Composable
fun SiteName(site: Site, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(Color(site.color)))
        Text(site.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Two to four options side by side. */
@Composable
fun <T> Segments(options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, icon: ((T) -> ImageVector)? = null, onSelect: (T) -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val on = option == selected
            Row(
                Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { onSelect(option) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                val color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                if (icon != null) Icon(icon(option), null, Modifier.size(18.dp), tint = color)
                Text(label(option), style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1)
            }
        }
    }
}

fun mediaIcon(mime: String): ImageVector = when {
    mime.startsWith("image/") -> StowIcons.Photo
    mime.startsWith("audio/") -> StowIcons.Sound
    else -> StowIcons.Video
}

fun durationText(seconds: Double): String {
    val s = seconds.toLong()
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

/** Small pictures for lists, kept in memory while the app runs. */
object Thumbnails {
    private val cache = object : LruCache<String, Bitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    fun cached(key: String?): Bitmap? = key?.let { cache.get(it) }

    /** A file saved on the phone (Android makes the thumbnail; songs without a cover have none). */
    suspend fun saved(context: Context, uri: String): Bitmap? = load(uri) {
        context.contentResolver.loadThumbnail(Uri.parse(uri), Size(512, 512), null)
    }

    suspend fun web(url: String): Bitmap? = load(url) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            val bytes = conn.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 480) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun load(key: String, make: () -> Bitmap?): Bitmap? =
        cache.get(key) ?: withContext(Dispatchers.IO) { runCatching(make).getOrNull()?.also { cache.put(key, it) } }
}

/** A picture, or a quiet placeholder with the kind of file while there isn't one. */
@Composable
fun Thumb(key: String?, placeholder: ImageVector, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(Thumbnails.cached(key)?.asImageBitmap(), key) {
        if (key != null && value == null) {
            val bitmap = if (key.startsWith("content:")) Thumbnails.saved(context, key) else Thumbnails.web(key)
            value = bitmap?.asImageBitmap()
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(placeholder, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Thumbnail, title and facts of one saved file. */
@Composable
fun SavedTile(item: SavedItem, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            Thumb(item.uri, mediaIcon(item.mime), Modifier.fillMaxWidth().aspectRatio(0.82f).clip(MaterialTheme.shapes.medium))
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xB3101317))
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(mediaIcon(item.mime), null, Modifier.size(14.dp), tint = Color.White)
                if (item.durationSec >= 1) {
                    Text(durationText(item.durationSec), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
        }
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(if (item.site == Site.OTHER) "" else item.site.label, sizeText(item.sizeBytes.toDouble())).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailing()
        }
    }
}

// ---------------------------------------------------------------- actions on saved files

fun openSaved(context: Context, item: SavedItem) {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.uri), item.mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }
        .onFailure { Toast.makeText(context, "No app on this phone can open this file", Toast.LENGTH_SHORT).show() }
}

fun shareSaved(context: Context, item: SavedItem) {
    context.startActivity(Intent.createChooser(Notifications.shareIntent(listOf(Uri.parse(item.uri) to item.mime)), null))
}

fun openLink(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { Toast.makeText(context, "No app on this phone can open this link", Toast.LENGTH_SHORT).show() }
}
