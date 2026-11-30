# Dot Music: handoff for Claude

Read this first. It lets any Claude session continue where the last one stopped.
## Rule for every session
After ANY change to the project (code, workflows, settings), update this file in the same reply:
move finished items into "Done", fix "Not verified / next steps", and add new decisions or gotchas.
Never end a session with this file out of date. The owner will not remind you.
## What this is
Dot Music is a fork of Echo Nightly (github.com/brahmkshatriya/echo, GPLv3 + UPL: this repo must stay public).
Android app, Kotlin, Media3. The owner (darkdesign69) maintains it by uploading zips; keep code simple and minimal
(ponytail style: smallest complete change, name what was skipped).

## Done (all written without a compiler, so first CI build is the real test)
- Renamed to Dot Music, applicationId `com.darkdesign.dotmusic` (namespace stays `dev.brahmkshatriya.echo`).
- Fixed signing key `app/dotmusic.jks` (passwords in `app/build.gradle.kts`) so updates install over old versions.
  Public repo means public key: fine for a hobby app, swap for secrets if that ever matters.
  versionCode = `GITHUB_RUN_NUMBER` (falls back to git commit count).
- Built-in downloader: `extensions/builtin/download/DownloadExtension.kt`, registered in `ExtensionLoader`.
  Plain progressive/raw audio only (no HLS/DASH/DRM), saves to the app Music folder, no ID3 tagging, no merging.
- Download fixes: strong maps instead of WeakHashMap in `Downloader`, `APPEND_OR_REPLACE` work policy,
  non-fatal `setForeground` in `DownloadWorker`.
- Bundled extensions: `extensions/BundledExtensions.kt` copies `assets/extensions/*.apk` (YouTube Music =
  Abhishek890/Eco-Youtube_Music `vba0fa73`, Spotify = itsmechinmoy/echo-spotify-extension `vce35dbf`, LRCLIB lyrics = shub39/echo-lrclib-extension `vb4a08d5`,
  EchoDown arm64 = LuftVerbot/echo-echodown-extension `v2286751`) into `filesDir/extensions/<id>.apk` (same name the updater/uninstall use; skipped if already installed; old
  `bundled_*.apk` files are deleted) once per `VERSION`, called from `ExtensionLoader` before the repository is built. Fresh installs open on YouTube Music
  (`last_extension` = `Youtube_music`, id confirmed against the Echo extension list). Users can still disable/remove them.
  To update one: replace the file in assets and bump `VERSION`. arm32 EchoDown skipped (25 MB upload limit);
  32-bit phones just get no EchoDown, the built-in Local Downloader still works.
- Bundled extensions never show "Error while updating": `ExtensionsViewModel.getExtensionUpdate` swallows background
  update failures for `BundledExtensions.IDS` (manual update from the extension page still shows errors) and the
  update HTTP client has 30s/90s timeouts for slow mobile data.
- Downloads go to public storage: `download/PublicStorage.kt` copies EVERY finished song (whatever folder the download
  extension used) into `Music/Dot Music` via MediaStore, falling back to `Download/Dot Music`; a toast says
  "Saved to phone storage" or the exact error. Songs already in those folders are skipped (scoped-storage safe; File copy + scan on Android 9-), called from
  `TaggingTask`. Visible in the Files app and other players, survives uninstall. If both exports fail the
  original file is kept.
  `Downloader.init` also moves songs downloaded by older builds out of the private folder once (DB `finalFile`
  updated). EchoDown size = Extensions > EchoDown > Download Quality.
- EchoDown is the default downloader: `Downloader.downloadExtension()` prefers id `echodown` when enabled and only
  falls back to the built-in Local Downloader otherwise (no settings change needed). `ExtensionParser` shows it as
  "Dot Downloader" (display name/description only, id unchanged so updates keep working).
- Import playlist from a song list: Library > + (Create Playlist) > "Import songs from a list" opens
  `ui/playlist/importlist/ImportPlaylistBottomSheet` (built in code, no XML). `ImportPlaylistViewModel` (activity-
  scoped Koin VM) searches every name on YouTube Music (`Youtube_music`, else first searchable music extension)
  4 at a time, takes the first Track found, tags it with `withExtensionId`, and saves in chunks of 20 into a new
  Unified playlist (`unified.db`). Empty text box = built-in list `assets/import/my_songs.txt` (the user's 598
  songs). `parse()` strips file-name junk ("(128k)", "_ltgr", "(1)", "x2mate.com -"), garbled "??" lines and
  duplicates. The "Download all songs" button calls `DownloadViewModel.addToDownload(activity, UNIFIED_ID, playlist)`.
  NOT compiled or run on a device. Check: search result quality, rate limits, YouTube extension login needs.
- `DownloadViewModel.downloadExtensions` is sorted so EchoDown is first (UI downloads used the FIRST enabled download
  extension, which ignored `Downloader.downloadExtension()` and could be Local Downloader).
- Signing: `nightly` (what CI builds) uses the committed `app/dotmusic.jks`, so new builds install over old ones
  and keep app data. Only a build signed with a different key forces an uninstall.
- App self-update is disabled (`AppUpdater.SELF_UPDATE_ENABLED = false`): `app_github_repo` still says
  `brahmkshatriya/echo`, so the nightly updater tried to download Echo's build and showed "zip END header not
  found". To enable, set `app_github_repo` to this app's repo and make the workflow name match `nightly.yml`.
- Login WebView (`WebViewUtils.browserUserAgent`) now uses the phone's real Chrome user agent (minus `; wv`) instead
  of the fake Chrome 66 one, which Spotify/Google login pages can reject. Not verified on device. Spotify also has
  an "sp_dc Cookie (Alternative Login)" option on its login screen.
- Playback speed: `Cached.loadMedia(lenient = true)` bounds like/save/follow lookups to 2s; video background
  and subtitles bounded to 3s in `StreamableLoader`.
- Video background: player released in `PlayerFragment.onDestroyView`, cross-protocol redirects allowed.
- UI: only defaults changed (dark, AMOLED, grey accent, gradients and dynamic player off). No layout rework yet.

- Fixed: the import sheet showed only its title. The `gap()` views lost their 12dp height because `addView` was
  given WRAP_CONTENT params, so the first one filled the sheet. The sheet now also scrolls. Not verified on device.

- Import now only searches, then asks: "Create new playlist" (local Unified) or "Add to existing playlist" (local
  playlists plus the source account's editable ones; duplicates skipped). It never downloads by itself. Replaces the
  chunked saving and the sheet's download button described above. Unsaved results survive closing the sheet, not an
  app kill. Long-press menu of playlists/albums shows "Download all songs" first. Not compiled or run on a device;
  check adding many songs to a YouTube Music account playlist.

- User report: new playlist could not be found and existing ones were not listed. Now "Create" makes it on the
  source account (falls back to this phone), adds in chunks of 50, shows "Open playlist"; "Existing" merges
  listEditablePlaylists + Library feed playlists + local ones and shows the error instead of hiding it. Root cause of
  the empty account list is unconfirmed (extension is a closed apk). Not compiled or run.

- Import matching: for "Title - Artist" lines the track's artist must match, else the line is listed as not found
  (was: first search result). Not compiled or run. Open: "Merging ... Dot Downloader: /data/user/0/..." error on
  some songs, cause unknown until the full error text is seen.

- Fixed: toMergeFilesData was never cleared, so retried downloads appended to the old file list (LoadingTask).
- Merge/tag failures (EchoDown errors, root cause unconfirmed): MergingTask keeps the single downloaded file,
  TaggingTask saves it untagged. Import report lists every not-found and skipped line, with a copy button.
  Not compiled or run.

- Import entry moved: "+" button in the main header (Home, Search, Library), left of the account icon; the link in
  the Create Playlist sheet is removed. This replaces the Library > Create route described above. Not compiled or run.

- Playlist downloads are exported to Music/Dot Music/<playlist title>/ (PublicStorage subFolder). Songs downloaded
  earlier stay where they are. No multi-select exists; playlists are queued one at a time. Not compiled or run.

- Download errors "Failed to resolve streaming URLs for video ..." (YouTube Music extension, closed apk, so the
  real cause is unconfirmed; suspected YouTube refusing fast repeated lookups). Mitigation in the app:
  `Downloader.paced()` lets one stream lookup run at a time, 0.25 s apart (was 1 s, which made bulk playlists slow); `BaseTask.resolving()` wraps every lookup
  (LoadingTask loadTrack + getServer, DownloadingTask getServer) and retries temporary errors after 5/15/30/60 s;
  Loading runs one song at a time (`TaskManager.semaphores`). `TaskManager.enqueue` no longer releases the resolved
  server when the Loading step ends while the song's download steps are queued (it used to force a second lookup,
  which is where the "Downloading X: Failed to resolve" errors came from). Not compiled or run.
- Downloads screen: pause/resume per song (new button), "Pause All"/"Resume All" and "Retry Failed" buttons next to
  "Cancel All". Pause cancels the song's work and keeps its entity; `TaskManager.paused` (in memory only, so after
  an app kill paused songs start again) is skipped by `awaitCompletion`. `Downloader.restartFailed()` restarts every
  song with an error. Not compiled or run.

## CI (.github/workflows), the owner's own pattern from OnlyPlay
- `apply-patch-and-build.yml`: a `*.zip` pushed to the repo root is unzipped over the repo and removed
  (a zip with "full" in its name first deletes every project file except `.github/`), committed, then
  `./gradlew assembleNightly` runs and the APK is uploaded as artifact `dotmusic-apk`.
  The first upload of this repo must be done by hand (nothing exists yet to unzip it).
  Changing files under `.github/` through a zip can be rejected by the default token.
- `release.yml`: manual run with a tag input, builds and publishes `DotMusic-<tag>.apk` as a GitHub Release.

## Not verified / next steps
00. Check on a device: do bulk playlist downloads still hit "Failed to resolve streaming URLs" after the pacing/retry
   change? Speed: the number of files downloaded at once is EchoDown's "Concurrent Downloads" setting (Extensions >
   Dot Downloader), default 2 if unset; lower "Download Quality" there makes files smaller/faster. If errors return,
   raise `paced` back toward 1 s. If yes, the YouTube Music extension itself needs a newer release (latest bundled is `vba0fa73`).
0. Bundled extensions: confirm on a device that YouTube Music, Spotify, Lrclib and EchoDown show up (Spotify needs the user to log in) after a fresh install,
   and that EchoDown + Local Downloader don't clash.
1. Fix any compile errors from the first CI run (likely spots: `DownloadExtension.kt`, `Cached.kt`).
2. Try a real download and check the file plays from the Downloads/Library screen.
3. Check song start time and the video background on a device.
4. Optional: real minimal layouts (needs screenshots), ID3 tags, public Music folder export.
