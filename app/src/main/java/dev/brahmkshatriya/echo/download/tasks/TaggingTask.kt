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
        // Copy the finished song into public Music/Dot Music (visible to the Files app and other
        // players, survives uninstall). On failure keep the old file and say why on screen.
        var saved = file
        if (!PublicStorage.isExported(file)) {
            val result = PublicStorage.exportToMusic(app, file)
            val exported = result.getOrNull()
            if (exported != null) {
                file.delete()
                saved = exported
                PublicStorage.toast(app, "Saved to phone storage: Music/Dot Music")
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