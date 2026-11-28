package dev.brahmkshatriya.echo.extensions.builtin.download

import android.content.Context
import android.os.Environment
import dev.brahmkshatriya.echo.common.MusicExtension
import dev.brahmkshatriya.echo.common.clients.AlbumClient
import dev.brahmkshatriya.echo.common.clients.DownloadClient
import dev.brahmkshatriya.echo.common.clients.PlaylistClient
import dev.brahmkshatriya.echo.common.clients.RadioClient
import dev.brahmkshatriya.echo.common.models.Album
import dev.brahmkshatriya.echo.common.models.DownloadContext
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.ExtensionType
import dev.brahmkshatriya.echo.common.models.Feed.Companion.loadAll
import dev.brahmkshatriya.echo.common.models.ImportType
import dev.brahmkshatriya.echo.common.models.Metadata
import dev.brahmkshatriya.echo.common.models.NetworkRequest.Method.GET
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.Progress
import dev.brahmkshatriya.echo.common.models.Radio
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.common.providers.MusicExtensionsProvider
import dev.brahmkshatriya.echo.common.settings.Setting
import dev.brahmkshatriya.echo.common.settings.Settings
import dev.brahmkshatriya.echo.extensions.ExtensionUtils.getAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.InputStream

/**
 * Built-in downloader: saves the best plain (non-DRM, non-HLS/DASH) audio source of a track
 * to the app's Music folder. Without it, the download button needs a separate extension.
 */
class DownloadExtension(
    val context: Context
) : DownloadClient, MusicExtensionsProvider {

    companion object {
        val metadata = Metadata(
            "DownloadExtension",
            "",
            ImportType.BuiltIn,
            ExtensionType.MISC,
            "local_download",
            "Local Downloader",
            "1.0.0",
            "Saves songs to your phone's Music folder.",
            "Dot Music",
        )
    }

    private val client = OkHttpClient()

    override val concurrentDownloads = 2

    override suspend fun selectServer(context: DownloadContext): Streamable =
        context.track.servers.maxBy { it.quality }

    override suspend fun selectSources(
        context: DownloadContext, server: Streamable.Media.Server
    ): List<Streamable.Source> {
        val plain = server.sources.filter {
            !it.isLive && (it !is Streamable.Source.Http ||
                    (it.type == Streamable.SourceType.Progressive && it.decryption == null))
        }
        val best = plain.filter { !it.isVideo }.ifEmpty { plain }.maxByOrNull { it.quality }
            ?: throw Exception("No downloadable source (only live, HLS, DASH or DRM streams)")
        return listOf(best)
    }

    override suspend fun download(
        progressFlow: MutableStateFlow<Progress>,
        context: DownloadContext,
        source: Streamable.Source
    ): File = withContext(Dispatchers.IO) {
        val dir = (this@DownloadExtension.context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            ?: this@DownloadExtension.context.filesDir).resolve("Echo").apply { mkdirs() }
        val track = context.track
        val name = "${track.artists.joinToString(", ") { it.name }} - ${track.title}"
            .replace(Regex("""[\\/:*?"<>|\n\r]"""), "_").take(120)
        val part = File(dir, "$name.part")
        var done = false
        try {
            val ext = when (source) {
                is Streamable.Source.Http -> {
                    val request = source.request
                    val body = request.body?.toRequestBody() ?: ByteArray(0).toRequestBody()
                    val call = client.newCall(
                        Request.Builder().url(request.url).apply {
                            request.headers.forEach { (k, v) -> header(k, v) }
                            if (request.method == GET) get() else method(request.method.name, body)
                        }.build()
                    )
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw Exception("Download failed: HTTP ${response.code}")
                        val type = response.header("Content-Type").orEmpty()
                        copy(response.body.byteStream(), response.body.contentLength(), part, progressFlow)
                        extensionOf(type)
                    }
                }

                is Streamable.Source.Raw -> {
                    val provider = source.streamProvider ?: throw Exception("Empty source")
                    val (stream, size) = provider.provide(0, -1)
                    stream.use { copy(it, size, part, progressFlow) }
                    "m4a"
                }
            }
            val file = File(dir, "$name.$ext")
            file.delete()
            if (!part.renameTo(file)) throw Exception("Could not save ${file.name}")
            done = true
            // Final copy goes to the phone's public Music folder: files there are NOT deleted when
            // the app is uninstalled or its data is cleared. Falls back to the app folder on failure.
            publicCopy(file) ?: file
        } finally {
            if (!done) part.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun publicCopy(file: File): File? = runCatching {
        val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            .resolve("Dot Music").apply { mkdirs() }
        val target = File(publicDir, file.name)
        file.inputStream().use { i -> target.outputStream().use { o -> i.copyTo(o) } }
        if (target.length() != file.length()) {
            target.delete()
            return null
        }
        file.delete()
        target
    }.getOrNull()

    private suspend fun copy(
        input: InputStream, size: Long, to: File, progressFlow: MutableStateFlow<Progress>
    ) {
        val start = System.currentTimeMillis()
        var total = 0L
        input.use { source ->
            to.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive() // lets a cancelled download stop
                    val read = source.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    total += read
                    val seconds = (System.currentTimeMillis() - start) / 1000
                    progressFlow.value = Progress(maxOf(size, 0L), total, if (seconds > 0) total / seconds else 0)
                }
            }
        }
        if (total == 0L) throw Exception("Downloaded file is empty")
        if (size > 0 && total != size) throw Exception("Download incomplete ($total of $size bytes)")
    }

    private fun extensionOf(contentType: String) = when {
        "mpeg" in contentType || "mp3" in contentType -> "mp3"
        "webm" in contentType -> "webm"
        "ogg" in contentType || "opus" in contentType -> "ogg"
        "flac" in contentType -> "flac"
        "wav" in contentType -> "wav"
        else -> "m4a"
    }

    // shortcut: a single source is downloaded per track, so there is nothing to merge
    override suspend fun merge(
        progressFlow: MutableStateFlow<Progress>,
        context: DownloadContext,
        files: List<File>
    ) = files.singleOrNull() ?: throw Exception("Merging several files is not supported")

    // shortcut: no ID3 tagging (needs a tagging library); Echo shows its own saved metadata
    override suspend fun tag(
        progressFlow: MutableStateFlow<Progress>,
        context: DownloadContext,
        file: File
    ) = file

    override suspend fun getDownloadTracks(
        extensionId: String,
        item: EchoMediaItem,
        context: EchoMediaItem?
    ): List<DownloadContext> {
        return when (item) {
            is Track -> listOf(DownloadContext(extensionId, item))
            is EchoMediaItem.Lists -> {
                val ext = exts.first { it.id == extensionId }
                val tracks = when (item) {
                    is Album -> ext.getAs<AlbumClient, List<Track>> {
                        loadTracks(loadAlbum(item))!!.loadAll()
                    }

                    is Playlist -> ext.getAs<PlaylistClient, List<Track>> {
                        loadTracks(loadPlaylist(item)).loadAll()
                    }

                    is Radio -> ext.getAs<RadioClient, List<Track>> {
                        loadTracks(loadRadio(item)).loadAll()
                    }

                }.getOrThrow()
                tracks.mapIndexed { index, track ->
                    DownloadContext(extensionId, track, index, item)
                }
            }

            else -> listOf()
        }
    }

    override suspend fun getSettingItems() = listOf<Setting>()
    override fun setSettings(settings: Settings) {}
    override val requiredMusicExtensions = listOf<String>()

    private lateinit var exts: List<MusicExtension>
    override fun setMusicExtensions(extensions: List<MusicExtension>) {
        exts = extensions
    }
}
