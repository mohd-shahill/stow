package app.reelsaver

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/**
 * Saves into the gallery: videos to Movies/Stow, photos to Pictures/Stow
 * (Android only accepts photos under Pictures or DCIM), audio to Music/Stow.
 * No storage permission needed on Android 10+.
 */
object GallerySaver {
    const val FOLDER = "Stow"

    /** The album's name before the app was renamed. */
    const val OLD_FOLDER = "Reel Saver"

    data class Saved(val uri: Uri, val mime: String, val sizeBytes: Long)

    data class ImageType(val mime: String, val extension: String)

    fun saveVideo(context: Context, file: File, displayName: String, mime: String = "video/mp4"): Saved =
        Saved(
            insert(
                context, file, displayName, mime, "${Environment.DIRECTORY_MOVIES}/$FOLDER",
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ),
            mime,
            file.length(),
        )

    fun saveImage(context: Context, file: File, displayName: String, type: ImageType): Saved =
        Saved(
            insert(
                context, file, displayName, type.mime, "${Environment.DIRECTORY_PICTURES}/$FOLDER",
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ),
            type.mime,
            file.length(),
        )

    /** M4A (AAC) into Music/Stow, where music apps find it. */
    fun saveAudio(context: Context, file: File, displayName: String, mime: String = "audio/mp4"): Saved =
        Saved(
            insert(
                context, file, displayName, mime, "${Environment.DIRECTORY_MUSIC}/$FOLDER",
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ),
            mime,
            file.length(),
        )

    /** Reads the file's first bytes, since Instagram's URLs all end in .jpg whatever the format. */
    fun imageType(file: File): ImageType {
        val h = ByteArray(12)
        val n = file.inputStream().use { it.read(h) }
        fun ascii(from: Int, len: Int) = if (n >= from + len) String(h, from, len, Charsets.ISO_8859_1) else ""
        return when {
            n >= 2 && h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() -> ImageType("image/jpeg", "jpg")
            n >= 4 && h[0] == 0x89.toByte() && ascii(1, 3) == "PNG" -> ImageType("image/png", "png")
            ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" -> ImageType("image/webp", "webp")
            ascii(4, 4) == "ftyp" && ascii(8, 4) in setOf("avif", "avis") -> ImageType("image/avif", "avif")
            ascii(4, 4) == "ftyp" && ascii(8, 4) in setOf("heic", "heix", "mif1", "msf1") -> ImageType("image/heic", "heic")
            else -> throw IOException("The site sent something that isn't a photo")
        }
    }

    private fun insert(
        context: Context,
        file: File,
        displayName: String,
        mime: String,
        relativePath: String,
        collection: Uri,
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Couldn't create the file in the gallery")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Couldn't write to the gallery")
            output.use { out -> file.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
