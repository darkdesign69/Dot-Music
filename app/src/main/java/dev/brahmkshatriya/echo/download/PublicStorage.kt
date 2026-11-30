package dev.brahmkshatriya.echo.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File

/**
 * Copies a finished download into the phone's public Music/Dot Music folder through MediaStore, so
 * it shows up in the Files app and in every other music player, and is not deleted when the app is
 * uninstalled. Returns the new file, or a failure with the reason (the caller keeps the old file).
 */
object PublicStorage {
    private const val FOLDER = "Dot Music"

    /** Songs already in Music/Dot Music need no export. */
    fun isExported(file: File) = file.absolutePath.let {
        it.contains("/Music/$FOLDER/") || it.contains("/Download/$FOLDER/")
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

    /** Tries Music/Dot Music first, then Download/Dot Music, then (Android 9-) a plain file copy. */
    fun exportToMusic(context: Context, file: File, subFolder: String? = null): Result<File> {
        // A playlist's songs get their own folder inside Dot Music, named after the playlist.
        val name = subFolder?.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
            ?.trim(' ', '.')?.take(60)?.trim(' ', '.')?.takeIf { it.isNotEmpty() }
        val folder = if (name == null) FOLDER else "$FOLDER/$name"
        var last: Throwable = IllegalStateException("export failed")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val tries = listOf(
                Triple(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    "${Environment.DIRECTORY_MUSIC}/$folder", mimeOf(file)
                ),
                Triple(
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    "${Environment.DIRECTORY_DOWNLOADS}/$folder", mimeOf(file)
                ),
            )
            for ((collection, relative, mime) in tries) {
                val r = runCatching { exportQ(context, file, collection, relative, mime) }
                if (r.isSuccess) return r
                last = r.exceptionOrNull() ?: last
            }
            return Result.failure(last)
        }
        return runCatching { exportLegacy(context, file, folder) }
    }

    private fun exportQ(
        context: Context, file: File, collection: Uri, relative: String, mime: String,
    ): File {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("MediaStore refused the file")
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
        return File(
            path ?: File(
                Environment.getExternalStorageDirectory(), "$relative/${file.name}"
            ).absolutePath
        )
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(context: Context, file: File, folder: String): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), folder
        ).apply { mkdirs() }
        val target = File(dir, file.name)
        file.inputStream().use { i -> target.outputStream().use { i.copyTo(it) } }
        if (target.length() != file.length()) {
            target.delete()
            error("incomplete copy")
        }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
        return target
    }

    /** Short on-screen message so a failed save is never silent. */
    fun toast(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
        }
    }
}
