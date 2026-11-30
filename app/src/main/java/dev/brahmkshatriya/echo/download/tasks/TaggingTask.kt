package dev.brahmkshatriya.echo.download.tasks

import android.content.Context
import android.media.MediaScannerConnection
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.download.Downloader
import dev.brahmkshatriya.echo.download.PublicStorage
import dev.brahmkshatriya.echo.download.db.models.TaskType
import kotlinx.coroutines.CancellationException
import java.io.File

class TaggingTask(
    private val app: Context,
    downloader: Downloader,
    override val trackId: Long,
) : BaseTask(app, downloader, trackId) {

    override val type = TaskType.Tagging

    override suspend fun work(trackId: Long) {
        val downloadContext = getDownloadContext()
        val download = getDownload()
        val untagged = File(download.toTagFile!!)
        val file = runCatching {
            withDownloadExtension { tag(progressFlow, downloadContext, untagged) }
        }.getOrElse {
            if (it is CancellationException || untagged.length() == 0L) throw it
            // Better a song without cover art or lyrics tags than no song.
            PublicStorage.toast(app, "Saved without tags: ${untagged.name}")
            untagged
        }
        // Copy the finished song into public Music/Dot Music (visible to the Files app and other
        // players, survives uninstall). On failure keep the old file and say why on screen.
        var saved = file
        if (!PublicStorage.isExported(file)) {
            val playlist = (downloadContext.context as? Playlist)?.title
            val result = PublicStorage.exportToMusic(app, file, playlist)
            val exported = result.getOrNull()
            if (exported != null) {
                file.delete()
                saved = exported
                // MediaStore may fall back to Download/, so show where it really went.
                PublicStorage.toast(app, "Saved to ${exported.parent}")
            } else {
                PublicStorage.toast(
                    app, "Could not save to phone storage: ${result.exceptionOrNull()?.message}"
                )
            }
        }
        dao.insertDownloadEntity(download.copy(finalFile = saved.toString()))
        MediaScannerConnection.scanFile(
            app, arrayOf(saved.toString()), null, null
        )
    }

}