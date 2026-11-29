package dev.brahmkshatriya.echo.ui.playlist.importlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.brahmkshatriya.echo.common.Extension
import dev.brahmkshatriya.echo.common.clients.SearchFeedClient
import dev.brahmkshatriya.echo.common.models.Feed
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.di.App
import dev.brahmkshatriya.echo.extensions.ExtensionLoader
import dev.brahmkshatriya.echo.extensions.ExtensionUtils.isClient
import dev.brahmkshatriya.echo.extensions.builtin.unified.UnifiedExtension.Companion.client
import dev.brahmkshatriya.echo.extensions.builtin.unified.UnifiedExtension.Companion.clientOrNull
import dev.brahmkshatriya.echo.extensions.builtin.unified.UnifiedExtension.Companion.withExtensionId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Turns a list of song names into a playlist: every name is searched on YouTube Music (or the first
 * enabled music extension that can search), the best track is added to a new local playlist.
 * The playlist can then be downloaded in one go with the normal playlist Download action.
 */
class ImportPlaylistViewModel(
    val app: App,
    val extensionLoader: ExtensionLoader,
) : ViewModel() {

    data class State(
        val running: Boolean = false,
        val finished: Boolean = false,
        val title: String = "",
        val total: Int = 0,
        val done: Int = 0,
        val found: Int = 0,
        val missing: List<String> = emptyList(),
        val playlist: Playlist? = null,
    )

    val state = MutableStateFlow(State())

    fun reset() {
        if (!state.value.running) state.value = State()
    }

    fun start(title: String, rawList: String) {
        if (state.value.running) return
        val names = parse(rawList)
        if (names.isEmpty()) return
        state.value = State(running = true, title = title, total = names.size)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val source = extensionLoader.music.value.let { list ->
                    list.find { it.id == YOUTUBE_MUSIC_ID && it.isEnabled && it.isClient<SearchFeedClient>() }
                        ?: list.firstOrNull { it.isEnabled && it.id != "unified" && it.isClient<SearchFeedClient>() }
                } ?: error("No music extension that can search is enabled")
                val client = source.clientOrNull<Any, Any> { this }
                val unified = extensionLoader.unified.value
                val playlist = unified.db.createPlaylist(title, "Imported song list")
                state.value = state.value.copy(playlist = playlist)

                val seen = HashSet<String>()
                val missing = mutableListOf<String>()
                var found = 0
                var done = 0
                val permits = Semaphore(4)
                names.chunked(20).forEach { chunk ->
                    val results = coroutineScope {
                        chunk.map { name ->
                            async { name to permits.withPermit { search(source, client, name) } }
                        }.awaitAll()
                    }
                    val tracks = mutableListOf<Track>()
                    results.forEach { (name, track) ->
                        when {
                            track == null -> missing.add(name)
                            seen.add(track.id) -> tracks.add(track)
                        }
                    }
                    // Saved every chunk, so a stopped import still keeps what it found.
                    if (tracks.isNotEmpty()) {
                        unified.db.addTracksToPlaylist(playlist, found, tracks)
                        found += tracks.size
                    }
                    done += chunk.size
                    state.value = state.value.copy(done = done, found = found)
                }
                state.value = state.value.copy(
                    running = false, finished = true, missing = missing, done = names.size
                )
            }.onFailure {
                app.throwFlow.emit(it)
                state.value = state.value.copy(running = false)
            }
        }
    }

    private suspend fun search(
        source: Extension<*>, client: Any?, name: String,
    ): Track? {
        repeat(2) {
            val track = runCatching {
                val feed = source.client<SearchFeedClient, Feed<Shelf>> { loadSearchFeed(name) }
                val data = feed.run { getPagedData(feed.tabs.firstOrNull()) }
                data.pagedData.loadPage(null).data.firstNotNullOfOrNull { it.firstTrack() }
            }.getOrNull()
            if (track != null) return track.withExtensionId(source.id, client)
        }
        return null
    }

    private fun Shelf.firstTrack(): Track? = when (this) {
        is Shelf.Item -> media as? Track
        is Shelf.Lists.Tracks -> list.firstOrNull()
        is Shelf.Lists.Items -> list.firstNotNullOfOrNull { it as? Track }
        else -> null
    }

    companion object {
        private const val YOUTUBE_MUSIC_ID = "Youtube_music"

        /** One song per line; strips file-name junk like "(128k)", "_ltgr", "(1)" and duplicates. */
        fun parse(raw: String): List<String> = raw.lines()
            .map { clean(it) }
            .filter { line -> line.any { it.isLetterOrDigit() } && !line.contains("??") }
            .distinctBy { it.lowercase() }

        private fun clean(line: String) = line
            .replace('_', ' ')
            .replace(Regex("\\((?:MP3 ?\\d+K|\\d+k)\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\(\\d\\)\\s*$"), "")
            .replace(Regex("\\s+ltgr\\s*$"), "")
            .replace(Regex("^x2mate\\.com\\s*-\\s*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
