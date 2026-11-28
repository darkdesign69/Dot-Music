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

    // EchoDown ships native ffmpeg libs per ABI; only arm64 is bundled (keeps the upload under 25 MB)
    private fun abiAsset(): String? =
        if (Build.SUPPORTED_ABIS.contains("arm64-v8a")) "echodown_arm64.apk" else null

    // asset file -> installed file name
    private fun list() = listOfNotNull(
        "youtube_music.apk" to "bundled_youtube_music.apk",
        "spotify.apk" to "bundled_spotify.apk",
        "lrclib_lyrics.apk" to "bundled_lrclib_lyrics.apk",
        abiAsset()?.let { it to "bundled_echodown.apk" },
    )

    fun seed(context: Context, settings: SharedPreferences) {
        val dir = context.getExtensionsFileDir()
        var seededAny = false
        list().forEach { (asset, name) ->
            val key = "bundled_ext_${name}_v$VERSION"
            if (settings.getBoolean(key, false)) return@forEach
            runCatching {
                val tmp = File(context.cacheDir, "$name.tmp")
                context.assets.open("extensions/$asset").use { i ->
                    tmp.outputStream().use { o -> i.copyTo(o) }
                }
                val target = File(dir, name)
                dir.setWritable(true)
                target.setWritable(true)
                target.delete()
                // renameTo can fail across folders, so copy then delete the temp
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
                target.setWritable(false) // Android refuses to load writable dex files
                settings.edit { putBoolean(key, true) }
                seededAny = true
            }
        }
        dir.setReadOnly()
        // On a fresh install open straight into YouTube Music instead of the empty unified tab.
        if (seededAny && settings.getString(LAST_EXTENSION_KEY, null) == null)
            settings.edit { putString(LAST_EXTENSION_KEY, YOUTUBE_MUSIC_ID) }
    }
}
