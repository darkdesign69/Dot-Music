package dev.brahmkshatriya.echo.ui.playlist.importlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.brahmkshatriya.echo.common.Extension
import dev.brahmkshatriya.echo.common.clients.LibraryFeedClient
import dev.brahmkshatriya.echo.common.clients.PlaylistEditClient
import dev.brahmkshatriya.echo.common.clients.PlaylistEditorListenerClient
import dev.brahmkshatriya.echo.common.clients.SearchFeedClient
import dev.brahmkshatriya.echo.common.models.Feed
import dev.brahmkshatriya.echo.common.models.Feed.Companion.loadAll
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.di.App
import dev.brahmkshatriya.echo.extensions.ExtensionLoader
import dev.brahmkshatriya.echo.extensions.ExtensionUtils.getAs
import dev.brahmkshatriya.echo.extensions.ExtensionUtils.isClient
import dev.brahmkshatriya.echo.extensions.builtin.unified.UnifiedExtension.Companion.UNIFIED_ID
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
import kotlinx.coroutines.withContext
import java.text.Normalizer

/**
 * Searches every song name on YouTube Music (or the first enabled music extension that can search),
 * then saves the found tracks to a new local playlist or an existing one.
 */
class ImportPlaylistViewModel(
    val app: App,
    val extensionLoader: ExtensionLoader,
) : ViewModel() {

    data class State(
        val running: Boolean = false,
        val finished: Boolean = false,
        val saving: Boolean = false,
        val saved: Saved? = null,
        val total: Int = 0,
        val done: Int = 0,
        val tracks: List<Track> = emptyList(),
        val missing: List<String> = emptyList(),
        /** Lines that added no song of their own: repeats, unreadable, or same result as another. */
        val skipped: List<String> = emptyList(),
    )

    data class Saved(val extensionId: String, val playlist: Playlist, val added: Int)

    /** An existing playlist: either local (Unified) or on the source's account. */
    data class Target(val local: Boolean, val playlist: Playlist, val label: String)

    val state = MutableStateFlow(State())
    private var source: Extension<*>? = null
    private var client: Any? = null

    fun reset() {
        if (!state.value.running && !state.value.saving) state.value = State()
    }

    // Only searches. Nothing is saved until the user picks where the songs go.
    // shortcut: results live in memory, persist them if losing them on app kill matters.
    fun start(rawList: String) {
        if (state.value.running) return
        val names = parse(rawList)
        if (names.isEmpty()) return
        val seen = mutableSetOf<String>()
        val unread = rawList.lines().filter { it.isNotBlank() }.filter {
            val one = parse(it).firstOrNull()
            one == null || !seen.add(one.lowercase())
        }.map { "$it (repeated or unreadable line)" }
        state.value = State(running = true, total = names.size)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val found = extensionLoader.music.value.let { list ->
                    list.find { it.id == YOUTUBE_MUSIC_ID && it.isEnabled && it.isClient<SearchFeedClient>() }
                        ?: list.firstOrNull { it.isEnabled && it.id != "unified" && it.isClient<SearchFeedClient>() }
                } ?: error("No music extension that can search is enabled")
                source = found
                client = found.clientOrNull<Any, Any> { this }

                val tracks = LinkedHashMap<String, Track>()
                val missing = mutableListOf<String>()
                val matched = mutableMapOf<String, String>()
                val same = mutableListOf<String>()
                var done = 0
                val permits = Semaphore(4)
                names.chunked(20).forEach { chunk ->
                    val results = coroutineScope {
                        chunk.map { name ->
                            async { name to permits.withPermit { search(found, name) } }
                        }.awaitAll()
                    }
                    results.forEach { (name, track) ->
                        if (track == null) missing.add(name) else {
                            val first = matched.getOrPut(track.id) { name }
                            if (first != name) same.add("$name (same song as $first)")
                            tracks[track.id] = track
                        }
                    }
                    done += chunk.size
                    state.value = state.value.copy(done = done, tracks = tracks.values.toList())
                }
                state.value = state.value.copy(
                    running = false, finished = true, missing = missing, skipped = unread + same
                )
            }.onFailure {
                app.throwFlow.emit(it)
                state.value = state.value.copy(running = false)
            }
        }
    }

    /** Playlists to add to, plus the account's error message if it could not be read. */
    suspend fun targets(): Pair<List<Target>, String?> = withContext(Dispatchers.IO) {
        var error: String? = null
        val local = runCatching {
            extensionLoader.unified.value.db.getCreatedPlaylists()
                .map { Target(true, it, "${it.title} (this phone)") }
        }.getOrElse {
            error = it.message
            emptyList()
        }
        val remote = source?.let { ext ->
            val editable = ext.getAs<PlaylistEditClient, List<Playlist>> {
                // Same call as the app's own "Save to playlist", which passes a track.
                listEditablePlaylists(state.value.tracks.firstOrNull()).map { it.first }
            }
            // The editable list can come back empty, so also offer what the Library shows.
            val library = ext.getAs<LibraryFeedClient, List<Playlist>> {
                playlistsIn(loadLibraryFeed())
            }
            (editable.exceptionOrNull() ?: library.exceptionOrNull())?.let {
                it.printStackTrace()
                error = it.message
            }
            (editable.getOrNull().orEmpty() + library.getOrNull().orEmpty())
                .distinctBy { it.id.removePrefix("VL") }
                .map { Target(false, it, "${it.title} (${ext.name})") }
        }.orEmpty()
        (remote + local) to error
    }

    private suspend fun playlistsIn(feed: Feed<Shelf>): List<Playlist> {
        val tab = feed.tabs.find { it.title.contains("playlist", true) } ?: feed.tabs.firstOrNull()
        return feed.getPagedData(tab).pagedData.loadAll().flatMap {
            when (it) {
                is Shelf.Item -> listOf(it.media)
                is Shelf.Lists.Items -> it.list
                else -> emptyList()
            }
        }.filterIsInstance<Playlist>()
    }

    // The account first, so it shows in the Library the user is looking at; this phone if that fails.
    fun createPlaylist(title: String) = save {
        runCatching {
            val ext = source!!
            ext.getAs<PlaylistEditClient, Saved> {
                val playlist = createPlaylist(title, "Imported song list")
                runCatching { addInChunks(this, playlist, emptyList(), state.value.tracks) }
                    .onFailure {
                        runCatching { deletePlaylist(playlist) }
                        throw it
                    }
                Saved(ext.id, playlist, state.value.tracks.size)
            }.getOrThrow()
        }.getOrElse {
            app.throwFlow.emit(it)
            val db = extensionLoader.unified.value.db
            val playlist = db.createPlaylist(title, "Imported song list")
            val tracks = localTracks()
            db.addTracksToPlaylist(playlist, 0, tracks)
            Saved(UNIFIED_ID, playlist, tracks.size)
        }
    }

    fun addTo(target: Target) = save {
        if (target.local) {
            val db = extensionLoader.unified.value.db
            val old = db.getTracks(target.playlist)
            val ids = old.map { it.id }.toSet()
            val new = localTracks().filter { it.id !in ids }
            db.addTracksToPlaylist(target.playlist, old.size, new)
            Saved(UNIFIED_ID, target.playlist, new.size)
        } else {
            val ext = source!!
            ext.getAs<PlaylistEditClient, Saved> {
                val loaded = loadPlaylist(target.playlist)
                check(loaded.isEditable) { "This playlist cannot be edited" }
                val old = loadTracks(loaded).loadAll()
                val ids = old.map { it.id }.toSet()
                val new = state.value.tracks.filter { it.id !in ids }
                addInChunks(this, loaded, old, new)
                Saved(ext.id, loaded, new.size)
            }.getOrThrow()
        }
    }

    private suspend fun addInChunks(
        client: PlaylistEditClient, playlist: Playlist, old: List<Track>, new: List<Track>,
    ) {
        if (new.isEmpty()) return
        val listener = client as? PlaylistEditorListenerClient
        listener?.onEnterPlaylistEditor(playlist, old)
        var current = old
        new.chunked(50).forEach {
            client.addTracksToPlaylist(playlist, current, current.size, it)
            current = current + it
        }
        listener?.onExitPlaylistEditor(playlist, current)
    }

    private fun localTracks() = state.value.tracks.map { it.withExtensionId(source!!.id, client) }

    private fun save(block: suspend () -> Saved) {
        if (state.value.saving) return
        state.value = state.value.copy(saving = true)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { block() }.onSuccess {
                state.value = state.value.copy(saving = false, saved = it)
            }.onFailure {
                // Found songs are kept so the user can retry or pick another playlist.
                app.throwFlow.emit(it)
                state.value = state.value.copy(saving = false)
            }
        }
    }

    // "Title - Artist" (either order): the result must be by that artist, otherwise the name is
    // reported as not found instead of adding someone else's song. Without " - " the top result wins.
    private suspend fun search(
        source: Extension<*>, name: String,
    ): Track? {
        val parts = name.split(" - ").map { words(it) }
        repeat(2) {
            val tracks = runCatching {
                val feed = source.client<SearchFeedClient, Feed<Shelf>> {
                    loadSearchFeed(name.replace(" - ", " "))
                }
                val tab = feed.tabs.find { it.title.contains("song", true) }
                    ?: feed.tabs.firstOrNull()
                feed.getPagedData(tab).pagedData.loadPage(null).data.flatMap { it.tracks() }
            }.getOrNull()
            if (!tracks.isNullOrEmpty()) {
                if (parts.size < 2) return tracks.first()
                return tracks.mapNotNull { track ->
                    val artists = track.artists.flatMap { words(it.name) }.toSet()
                    val artistPart = parts.indices.maxBy { i -> parts[i].count { it in artists } }
                    if (parts[artistPart].none { it in artists }) return@mapNotNull null
                    val title = words(track.title)
                    val wanted = parts.filterIndexed { i, _ -> i != artistPart }.flatten()
                    track to wanted.count { it in title }
                }.maxByOrNull { it.second }?.first // ties keep the search order
            }
        }
        return null
    }

    private fun words(text: String) = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("[\\u0300-\\u036f]"), "")
        .split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
        .filter { it.length > 1 && it != "the" }
        .toSet()

    private fun Shelf.tracks(): List<Track> = when (this) {
        is Shelf.Item -> listOfNotNull(media as? Track)
        is Shelf.Lists.Tracks -> list
        is Shelf.Lists.Items -> list.filterIsInstance<Track>()
        else -> emptyList()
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
