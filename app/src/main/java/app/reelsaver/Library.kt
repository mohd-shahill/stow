package app.reelsaver

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One file the app saved to the phone. */
data class SavedItem(
    val uri: String,
    val mime: String,
    val title: String,
    val author: String?,
    val site: Site,
    val sourceUrl: String,
    val postId: String,
    val quality: String,
    val sizeBytes: Long,
    val durationSec: Double,
    val savedAt: Long,
    val id: String = UUID.randomUUID().toString(),
) {
    val isVideo: Boolean get() = mime.startsWith("video/")
    val isPhoto: Boolean get() = mime.startsWith("image/")
    val isAudio: Boolean get() = mime.startsWith("audio/")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("uri", uri).put("mime", mime).put("title", title)
        .put("author", author ?: JSONObject.NULL).put("site", site.name).put("sourceUrl", sourceUrl)
        .put("postId", postId).put("quality", quality).put("sizeBytes", sizeBytes)
        .put("durationSec", durationSec).put("savedAt", savedAt)

    companion object {
        fun fromJson(o: JSONObject) = SavedItem(
            uri = o.getString("uri"),
            mime = o.getString("mime"),
            title = o.optString("title"),
            author = o.str("author"),
            site = Site.named(o.str("site")),
            sourceUrl = o.optString("sourceUrl"),
            postId = o.optString("postId"),
            quality = o.optString("quality"),
            sizeBytes = o.optLong("sizeBytes"),
            durationSec = o.optDouble("durationSec", 0.0),
            savedAt = o.optLong("savedAt"),
            id = o.optString("id"),
        )
    }
}

/** Everything the app has saved, newest first. A small JSON file in the app's private storage. */
object Library {
    private const val TAG = "Stow"
    private val state = MutableStateFlow<List<SavedItem>>(emptyList())
    val items: StateFlow<List<SavedItem>> = state

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "library.json"))

    fun load(context: Context) {
        val f = file(context)
        if (!f.baseFile.exists()) return
        state.value = try {
            val arr = JSONArray(f.readFully().toString(Charsets.UTF_8))
            (0 until arr.length()).map { SavedItem.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read the library", e)
            emptyList()
        }
    }

    @Synchronized
    private fun change(context: Context, update: (List<SavedItem>) -> List<SavedItem>) {
        val list = update(state.value)
        state.value = list
        val f = file(context)
        val out = f.startWrite()
        try {
            out.write(JSONArray(list.map { it.toJson() }).toString().toByteArray())
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "Couldn't save the library", e)
        }
    }

    fun add(context: Context, item: SavedItem) = change(context) { listOf(item) + it }

    /** The newest file saved from the same post, if any. */
    fun previous(site: Site, postId: String): SavedItem? =
        state.value.firstOrNull { it.site == site && it.postId == postId }

    /** Deletes the file from the phone and the list. The app owns these files, so Android doesn't ask. */
    suspend fun delete(context: Context, item: SavedItem): Boolean = withContext(Dispatchers.IO) {
        val gone = runCatching { context.contentResolver.delete(Uri.parse(item.uri), null, null); !exists(context, item.uri) }
            .getOrDefault(false)
        if (gone) change(context) { list -> list.filter { it.id != item.id } }
        gone
    }

    private fun exists(context: Context, uri: String): Boolean =
        context.contentResolver.query(Uri.parse(uri), arrayOf(MediaStore.MediaColumns._ID), null, null, null)
            ?.use { it.moveToFirst() } ?: false

    /** Drops files deleted in the gallery, and on the first run adds files saved by older versions of the app. */
    suspend fun refresh(context: Context): Unit = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("imported", false)) {
            val known = state.value.map { it.uri }.toSet()
            val older = runCatching { findSavedFiles(context) }.getOrDefault(emptyList()).filter { it.uri !in known }
            if (older.isNotEmpty()) change(context) { list -> (list + older).sortedByDescending { it.savedAt } }
            prefs.edit().putBoolean("imported", true).apply()
        }
        val missing = state.value.filter { runCatching { !exists(context, it.uri) }.getOrDefault(false) }.map { it.id }.toSet()
        if (missing.isNotEmpty()) change(context) { list -> list.filter { it.id !in missing } }
    }

    private fun findSavedFiles(context: Context): List<SavedItem> {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        return listOf(
            MediaStore.Video.Media.getContentUri(volume),
            MediaStore.Images.Media.getContentUri(volume),
            MediaStore.Audio.Media.getContentUri(volume),
        ).flatMap { collection ->
            val columns = arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
            )
            val found = mutableListOf<SavedItem>()
            context.contentResolver.query(
                collection, columns,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("%/${GallerySaver.OLD_FOLDER}/%", "%/${GallerySaver.FOLDER}/%"), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1).orEmpty().substringBeforeLast('.')
                    found += SavedItem(
                        uri = Uri.withAppendedPath(collection, c.getLong(0).toString()).toString(),
                        mime = c.getString(2) ?: continue,
                        title = name,
                        author = null,
                        site = Site.OTHER,
                        sourceUrl = "",
                        postId = "",
                        quality = "",
                        sizeBytes = c.getLong(3),
                        durationSec = 0.0,
                        savedAt = c.getLong(4) * 1000,
                    )
                }
            }
            found
        }
    }
}
