package dev.brahmkshatriya.echo.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/**
 * Copies a finished download into the phone's public Music/Dot Music folder through MediaStore, so
 * it shows up in the Files app and in every other music player, and is not deleted when the app is
 * uninstalled. Returns the new file, or null if anything fails (the caller then keeps the old file).
 */
object PublicStorage {
    private const val FOLDER = "Dot Music"

    /** True for files inside the app's own (private) folders, which are wiped on uninstall. */
    fun isPrivate(context: Context, file: File): Boolean {
        val path = file.absolutePath
        return path.startsWith(context.filesDir.absolutePath)
                || path.startsWith(context.cacheDir.absolutePath)
                || path.contains("/Android/data/")
    }

    private fun mimeOf(file: File): String = when (val ext = file.extension.lowercase()) {
        "m4a", "mp4" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "webm" -> "audio/webm"
        "aac" -> "audio/aac"
        "wav" -> "audio/x-wav"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "audio/*"
    }

    fun exportToMusic(context: Context, file: File): File? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) exportQ(context, file)
        else exportLegacy(context, file)
    }.getOrNull()

    private fun exportQ(context: Context, file: File): File? {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(file))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        try {
            val out = resolver.openOutputStream(uri) ?: error("no output stream")
            val copied = out.use { o -> file.inputStream().use { it.copyTo(o) } }
            if (copied != file.length()) error("incomplete copy")
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        // The copy succeeded, so the song is safely in public storage from here on. Ask MediaStore for
        // the real path (it may have renamed a duplicate); if it won't tell us, build the expected one.
        val path = resolver.query(
            uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
        @Suppress("DEPRECATION")
        return File(path ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "$FOLDER/${file.name}"
        ).absolutePath)
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(context: Context, file: File): File? {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER
        ).apply { mkdirs() }
        val target = File(dir, file.name)
        file.inputStream().use { i -> target.outputStream().use { i.copyTo(it) } }
        if (target.length() != file.length()) {
            target.delete()
            return null
        }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
        return target
    }
}
