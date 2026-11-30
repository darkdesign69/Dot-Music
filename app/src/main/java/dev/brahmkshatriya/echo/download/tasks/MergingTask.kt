package dev.brahmkshatriya.echo.download.tasks

import android.content.Context
import dev.brahmkshatriya.echo.download.Downloader
import dev.brahmkshatriya.echo.download.db.models.TaskType
import kotlinx.coroutines.CancellationException
import java.io.File

class MergingTask(
    context: Context,
    downloader: Downloader,
    override val trackId: Long,
) : BaseTask(context, downloader, trackId) {
    override val type = TaskType.Merging

    override suspend fun work(trackId: Long) {
        val downloadContext = getDownloadContext()
        val download = getDownload()
        val files = download.toMergeFiles.map { File(it) }
        val file = runCatching {
            withDownloadExtension { merge(progressFlow, downloadContext, files) }
        }.getOrElse { error ->
            // With a single audio file there is nothing to merge, so keep it as it is.
            val only = files.singleOrNull()
            if (error is CancellationException || only == null || only.length() == 0L) throw error
            // Public storage needs a real audio extension.
            if (only.extension.lowercase() in AUDIO) only
            else File(only.parentFile, "${only.nameWithoutExtension}.m4a")
                .takeIf { only.renameTo(it) } ?: throw error
        }
        dao.insertDownloadEntity(download.copy(toTagFile = file.toString()))
    }

    private companion object {
        val AUDIO = setOf("m4a", "mp4", "mp3", "flac", "ogg", "opus", "webm", "aac", "wav")
    }

}