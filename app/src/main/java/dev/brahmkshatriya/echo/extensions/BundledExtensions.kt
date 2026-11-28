package dev.brahmkshatriya.echo.extensions

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import dev.brahmkshatriya.echo.extensions.ExtensionLoader.Companion.LAST_EXTENSION_KEY
import dev.brahmkshatriya.echo.extensions.repo.FileRepository.Companion.getExtensionsFileDir
import java.io.File

/**
 * Pre-installs the extensions shipped in assets/extensions (YouTube Music, Spotify, LRCLIB lyrics, EchoDown)
 * into the normal extensions folder, once per [VERSION]. They then behave like any installed
 * extension: the user can still disable or remove them from the Extensions screen.
 * To update one, replace its file in assets/extensions and bump [VERSION]; a brand-new file just needs
 * an entry in [list] (each file is seeded once under its own key).
 */
object BundledExtensions {
    private const val VERSION = 1
    private const val YOUTUBE_MUSIC_ID = "Youtube_music"

    /** Extension ids that ship inside the app. Their update checks fail silently (see ExtensionsViewModel). */
    val IDS = setOf(YOUTUBE_MUSIC_ID, "spotify", "lrclib_lyrics", "echodown")

    // EchoDown ships native ffmpeg libs per ABI; only arm64 is bundled (keeps the upload under 25 MB)
    private fun abiAsset(): String? =
        if (Build.SUPPORTED_ABIS.contains("arm64-v8a")) "echodown_arm64.apk" else null

    // asset file -> extension id. The installed file is "<id>.apk", the same name the updater and
    // the uninstall button use, so updating or removing a bundled extension behaves like any other.
    private fun list() = listOfNotNull(
        "youtube_music.apk" to YOUTUBE_MUSIC_ID,
        "spotify.apk" to "spotify",
        "lrclib_lyrics.apk" to "lrclib_lyrics",
        abiAsset()?.let { it to "echodown" },
    )

    fun seed(context: Context, settings: SharedPreferences) {
        val dir = context.getExtensionsFileDir()
        dir.setWritable(true)
        // Earlier patch seeded "bundled_<name>.apk"; drop those so there are no duplicates.
        dir.listFiles { f -> f.name.startsWith("bundled_") }?.forEach {
            it.setWritable(true)
            it.delete()
        }
        var seededAny = false
        list().forEach { (asset, id) ->
            val key = "bundled_ext_${id}_v$VERSION"
            if (settings.getBoolean(key, false)) return@forEach
            runCatching {
                val target = File(dir, "$id.apk")
                // Already installed by hand (or a newer version from the updater): leave it alone.
                if (!target.exists()) {
                    val tmp = File(context.cacheDir, "$id.apk.tmp")
                    context.assets.open("extensions/$asset").use { i ->
                        tmp.outputStream().use { o -> i.copyTo(o) }
                    }
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                    target.setWritable(false) // Android refuses to load writable dex files
                    seededAny = true
                }
                settings.edit { putBoolean(key, true) }
            }
        }
        dir.setReadOnly()
        // On a fresh install open straight into YouTube Music instead of the empty unified tab.
        if (seededAny && settings.getString(LAST_EXTENSION_KEY, null) == null)
            settings.edit { putString(LAST_EXTENSION_KEY, YOUTUBE_MUSIC_ID) }
    }
}
