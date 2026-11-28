package dev.brahmkshatriya.echo.download.tasks

import android.content.Context
import android.media.MediaScannerConnection
import dev.brahmkshatriya.echo.download.Downloader
import dev.brahmkshatriya.echo.download.PublicStorage
import dev.brahmkshatriya.echo.download.db.models.TaskType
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
        val file = withDownloadExtension {
            tag(progressFlow, downloadContext, File(download.toTagFile!!))
        }
        // Move the finished song out of the app's private folder into public Music/Dot Music
        // (visible to the Files app and other players, survives uninstall). Keeps the old file on failure.
        val exported = if (PublicStorage.isPrivate(app, file)) PublicStorage.exportToMusic(app, file) else null
        val saved = exported ?: file
        if (exported != null) file.delete()
        dao.insertDownloadEntity(download.copy(finalFile = saved.toString()))
        MediaScannerConnection.scanFile(
            app, arrayOf(saved.toString()), null, null
        )
    }

}