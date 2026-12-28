package app.sovervox.assistant.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Music & podcast playback.
 *
 * Two independent paths, best-effort in this order:
 * 1. Media3 `MediaController` against the target package's `MediaLibraryService` / `MediaSessionService` /
 *    `MediaBrowserService`. This is the only path that can search inside an app without bringing it to the
 *    foreground: a `MediaItem.RequestMetadata.searchQuery` is delivered to `MediaLibrarySessionCallback.onSetMediaItems`,
 *    which AntennaPod uses to search shows/episodes and play the best match immediately. An empty search query
 *    resumes whatever the app had queued (AntennaPod's `playbackResumption`).
 * 2. `MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH` targeted at the configured package, with the standard
 *    `SearchManager.QUERY` + `MediaStore.EXTRA_MEDIA_*` extras (what Apple Music handles).
 * 3. Launch the app's launcher intent and dispatch `KEYCODE_MEDIA_PLAY` (last resort, mainly for "just play something").
 *
 * Every path is wrapped, so a missing app or an unresponsive service degrades to the next step instead of failing.
 * No host names, device names, or secrets live here — only generic package defaults.
 */
object MediaLauncher {
    const val DEFAULT_MUSIC_PACKAGE = "com.apple.android.music"
    const val DEFAULT_PODCAST_PACKAGE = "de.danoeh.antennapod"

    private const val ACTION_PLAY_FROM_SEARCH = MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH

    private const val FOCUS_ANY = "vnd.android.cursor.item/*"
    private const val FOCUS_AUDIO = "vnd.android.cursor.item/audio"
    private const val FOCUS_ARTIST = "vnd.android.cursor.item/artist"
    private const val FOCUS_ALBUM = "vnd.android.cursor.item/album"
    private const val FOCUS_PLAYLIST = "vnd.android.cursor.item/playlist"
    private const val FOCUS_GENRE = "vnd.android.cursor.item/genre"
    private const val FOCUS_PODCAST = "vnd.android.cursor.item/podcast"

    /** Media3 / MediaBrowser service actions, in the order we prefer to bind them. */
    private const val LEGACY_BROWSER_SERVICE_ACTION = "android.media.browse.MediaBrowserService"
    private val MEDIA_SERVICE_ACTIONS = listOf(
        "androidx.media3.session.MediaLibraryService",
        "androidx.media3.session.MediaSessionService",
        LEGACY_BROWSER_SERVICE_ACTION,
    )

    private const val CONTROLLER_TIMEOUT_MS = 3_000L

    /** Metadata of an installed app that can play music or podcasts (used to populate Settings). */
    data class MediaApp(val packageName: String, val label: String)

    /**
     * Maps the tool's `type` argument to an `EXTRA_MEDIA_FOCUS` mime type.
     * Unknown/blank types fall back to "any audio item", which every player understands.
     */
    internal fun focusMimeType(type: String?): String = when (type?.trim()?.lowercase()) {
        "song", "track", "audio" -> FOCUS_AUDIO
        "artist" -> FOCUS_ARTIST
        "album" -> FOCUS_ALBUM
        "playlist", "station" -> FOCUS_PLAYLIST
        "genre" -> FOCUS_GENRE
        "podcast", "episode", "show" -> FOCUS_PODCAST
        else -> FOCUS_ANY
    }

    /**
     * Builds the `MEDIA_PLAY_FROM_SEARCH` intent. Kept free of side effects so it is trivially unit-testable.
     * Blank extras are omitted rather than sent empty, which some players treat as "match an empty string".
     */
    internal fun buildPlayFromSearchIntent(
        packageName: String?,
        query: String?,
        artist: String? = null,
        album: String? = null,
        title: String? = null,
        focusType: String? = null,
    ): Intent = Intent(ACTION_PLAY_FROM_SEARCH).apply {
        putExtra(android.app.SearchManager.QUERY, query.orEmpty().trim())
        putExtra(MediaStore.EXTRA_MEDIA_FOCUS, focusMimeType(focusType))
        artist?.trim()?.takeIf { it.isNotEmpty() }?.let { putExtra(MediaStore.EXTRA_MEDIA_ARTIST, it) }
        album?.trim()?.takeIf { it.isNotEmpty() }?.let { putExtra(MediaStore.EXTRA_MEDIA_ALBUM, it) }
        title?.trim()?.takeIf { it.isNotEmpty() }?.let { putExtra(MediaStore.EXTRA_MEDIA_TITLE, it) }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        packageName?.trim()?.takeIf { it.isNotEmpty() }?.let { setPackage(it) }
    }

    /**
     * Plays music in the configured music app (Apple Music by default).
     * A query is preferred; an empty query means "just play something", which resumes the app instead of searching.
     */
    suspend fun playMusic(
        ctx: Context,
        query: String?,
        artist: String?,
        album: String?,
        title: String?,
        focusType: String?,
        musicPackage: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val pkg = musicPackage.trim().ifEmpty { DEFAULT_MUSIC_PACKAGE }
        val label = appLabel(ctx, pkg)
        require(isInstalled(ctx, pkg)) { "$label is not installed." }
        val cleanQuery = query?.trim().orEmpty().ifEmpty { fallbackQuery(title, artist, album) }
        val target = describeTarget(cleanQuery, artist, album, title)

        // Try Media3 / MediaBrowser search first when the player exposes a MediaSessionService
        // (Apple Music exposes MediaPlaybackService which supports RequestMetadata searchQuery
        // cleanly without the UI Search-tab spinner bug). Legacy audio_service apps such as Finamp
        // implement search+play through MEDIA_PLAY_FROM_SEARCH instead; a legacy MediaController
        // cannot carry a MediaItem searchQuery (and would either keep the old track or time out).
        if (cleanQuery.isNotEmpty()) {
            val preferSearchIntent = prefersPlayFromSearch(ctx, pkg)
            if (!preferSearchIntent && playViaController(ctx, pkg, cleanQuery, artist, album, title, focusType)) {
                return@runCatching "Playing $target on $label."
            }
            if (launchPlayFromSearch(ctx, pkg, cleanQuery, artist, album, title, focusType, launch)) {
                return@runCatching "Opened $label to play $target."
            }
            if (preferSearchIntent && playViaController(ctx, pkg, cleanQuery, artist, album, title, focusType)) {
                return@runCatching "Playing $target on $label."
            }
        } else {
            // "Play music": resume inside the app first so we don't yank it to the foreground.
            if (resumeViaController(ctx, pkg)) return@runCatching "Resuming $label."
            if (launchPlayFromSearch(ctx, pkg, "", null, null, null, focusType, launch)) {
                return@runCatching "Opened $label and started playback."
            }
        }
        launchAndPressPlay(ctx, pkg, launch) ?: error("Could not start playback in $label.")
        "Opened $label and started playback."
    }

    /**
     * Plays a podcast episode (or resumes the queue when [query] is blank) in the configured podcast app.
     *
     * For a named podcast show or episode (e.g. "Joe Rogan Podcast"), AntennaPod's `onSetMediaItems`
     * search only checks episode titles (`DBReader.searchFeedItems`), NOT show/subscription names!
     * So we browse the app's MediaLibraryService `subscriptions` tree first via `MediaBrowser` to match
     * subscribed show names (e.g. "The Joe Rogan Experience" matches "Joe Rogan Podcast"), pick its
     * latest playable episode, and start playback — falling back to episode search & resume cleanly.
     */
    suspend fun playPodcast(
        ctx: Context,
        query: String?,
        podcastPackage: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val pkg = podcastPackage.trim().ifEmpty { DEFAULT_PODCAST_PACKAGE }
        val label = appLabel(ctx, pkg)
        require(isInstalled(ctx, pkg)) { "$label is not installed." }
        val cleanQuery = query?.trim().orEmpty()

        // 1. If a specific podcast show/episode was requested, browse MediaLibraryService first
        //    so show names ("Joe Rogan Podcast" -> "The Joe Rogan Experience") work reliably!
        if (cleanQuery.isNotEmpty()) {
            val matched = playPodcastViaLibraryBrowse(ctx, pkg, cleanQuery)
            if (matched != null) {
                return@runCatching "Playing $matched on $label."
            }
        }

        // 2. Direct Media3 controller search/resume (works for exact episode titles or empty-query resume)
        if (playViaController(ctx, pkg, cleanQuery)) {
            return@runCatching if (cleanQuery.isEmpty()) {
                "Resuming $label."
            } else {
                "Playing \"$cleanQuery\" on $label."
            }
        }

        // 3. If a named podcast was requested and wasn't found in AntennaPod's library/search,
        //    tell the user clearly instead of falsely claiming it started playing.
        if (cleanQuery.isNotEmpty()) {
            val opened = launchPlayFromSearch(ctx, pkg, cleanQuery, null, null, null, "podcast", launch)
            return@runCatching if (opened) {
                "Couldn't find an episode matching \"$cleanQuery\" in your $label subscriptions — opened $label so you can pick it."
            } else {
                "Couldn't find \"$cleanQuery\" in your $label library or subscriptions."
            }
        }

        launchAndPressPlay(ctx, pkg, launch) ?: error("Could not start playback in $label.")
        "Opened $label and started playback."
    }

    /**
     * Installed apps that are genuine music / podcast / audio players.
     *
     * Android apps of all kinds (browsers, messengers, shopping, news, AI chats) now register
     * Media3 `MediaSessionService` for inline audio/video playback, which floods a naive query.
     * Instead, we include apps that:
     *  - explicitly declare `android.media.action.MEDIA_PLAY_FROM_SEARCH` (real voice-searchable players), OR
     *  - have `ApplicationInfo.category == CATEGORY_AUDIO` AND a media browsing/session service, OR
     *  - are in our curated list of well-known open-source/privacy-friendly & mainstream music/podcast apps.
     */
    fun installedMediaApps(ctx: Context): List<MediaApp> {
        val pm = ctx.packageManager
        val searchCandidates = linkedSetOf<String>()
        runCatching { pm.queryIntentActivities(Intent(ACTION_PLAY_FROM_SEARCH), PackageManager.MATCH_ALL) }
            .getOrDefault(emptyList())
            .forEach { searchCandidates += it.activityInfo.packageName }

        val serviceCandidates = linkedSetOf<String>()
        for (action in MEDIA_SERVICE_ACTIONS) {
            runCatching { pm.queryIntentServices(Intent(action), PackageManager.MATCH_ALL) }
                .getOrDefault(emptyList())
                .forEach { serviceCandidates += it.serviceInfo.packageName }
        }

        val allCandidates = searchCandidates + serviceCandidates + KNOWN_MEDIA_PACKAGES
        val filtered = linkedSetOf<String>()
        for (pkg in allCandidates) {
            if (pkg == ctx.packageName) continue
            if (pkg in NON_MEDIA_DENYLIST) continue
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            val isKnown = pkg in KNOWN_MEDIA_PACKAGES
            val isAudioCategory = info.category == android.content.pm.ApplicationInfo.CATEGORY_AUDIO
            val supportsPlayFromSearch = pkg in searchCandidates && info.category != android.content.pm.ApplicationInfo.CATEGORY_NEWS &&
                info.category != android.content.pm.ApplicationInfo.CATEGORY_SOCIAL
            if (isKnown || (isAudioCategory && pkg in serviceCandidates) || supportsPlayFromSearch) {
                filtered += pkg
            }
        }
        return filtered
            .map { MediaApp(it, appLabel(ctx, it)) }
            .sortedBy { it.label.lowercase() }
    }

    private val KNOWN_MEDIA_PACKAGES = setOf(
        DEFAULT_MUSIC_PACKAGE,
        DEFAULT_PODCAST_PACKAGE,
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.aspiro.tidal",
        "com.qobuz.music",
        "com.amazon.mp3",
        "deezer.android.app",
        "com.soundcloud.android",
        "com.bandcamp.android",
        "com.pandora.android",
        "org.jellyfin.mobile",
        "com.jtech.finamp",
        "com.unicornsonlsd.finamp",
        "app.symfonik.music.player",
        "org.videolan.vlc",
        "com.maxmpz.audioplayer",
        "in.krosbits.musicolet",
        "org.akanework.gramophone",
        "com.retro.musicplayer",
        "code.name.monkey.retromusic",
        "com.foobar2000.foobar2000",
        "au.com.shiftyjelly.pocketcasts",
        "com.bambuna.podcastaddict",
        "com.podbean.app.podcast",
        "com.google.android.apps.podcasts",
        "com.overdrive.mobile.android.libby",
        "com.audible.application",
        "com.plexapp.android",
        "tv.plex.labs.plexamp",
        "com.outertune.app",
        "com.zionhuang.music",
        "app.kreate.android",
    )

    private val NON_MEDIA_DENYLIST = setOf(
        "com.android.bluetooth",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "com.android.chrome",
        "app.vanadium.browser",
        "com.brave.browser",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.whatsapp",
        "com.Slack",
        "com.discord",
        "com.twitter.android",
        "com.nytimes.android",
        "com.washingtonpost.android",
        "com.substack.app",
        "com.linkedin.android.learning",
        "com.amazon.mShop.android.shopping",
        "net.cozic.joplin",
        "com.nextcloud.client",
        "com.nextcloud.talk2",
        "io.homeassistant.companion.android",
        "io.homeassistant.companion.android.minimal",
        "com.anthropic.claude",
        "ai.x.grok",
        "com.openai.chatgpt",
        "com.shazam.android",
        "com.nintendo.znba",
    )

    // ---------------------------------------------------------------- internals

    /**
     * The search text to use when the model supplied parts (title/artist/album) but left `query` empty.
     * "play Popular Monster by Falling in Reverse" can arrive with only `title` and `artist` filled;
     * treating that as an empty query takes the "resume" branch and plays the app's saved queue.
     */
    internal fun fallbackQuery(title: String?, artist: String?, album: String?): String {
        fun clean(v: String?) = v?.trim().orEmpty()
        val t = clean(title)
        val ar = clean(artist)
        val al = clean(album)
        return when {
            t.isNotEmpty() && ar.isNotEmpty() -> "$t $ar"
            t.isNotEmpty() -> t
            al.isNotEmpty() && ar.isNotEmpty() -> "$al $ar"
            al.isNotEmpty() -> al
            else -> ar
        }
    }

    private fun describeTarget(query: String, artist: String?, album: String?, title: String?): String {
        val best = query.ifEmpty { title?.trim().orEmpty() }.ifEmpty { artist?.trim().orEmpty() }.ifEmpty { album?.trim().orEmpty() }
        val name = best.ifEmpty { "music" }
        val byArtist = artist?.trim()?.takeIf { it.isNotEmpty() && !name.contains(it, ignoreCase = true) }
        return when {
            byArtist != null && title.isNullOrBlank() -> "$name by $byArtist"
            album?.isNotBlank() == true && album.trim() != name -> "$name from ${album.trim()}"
            else -> "\"$name\""
        }
    }

    /** Sends the search intent only when the target package actually resolves it. */
    private fun launchPlayFromSearch(
        ctx: Context,
        pkg: String,
        query: String,
        artist: String?,
        album: String?,
        title: String?,
        focusType: String?,
        launch: (Intent) -> Unit,
    ): Boolean {
        val intent = buildPlayFromSearchIntent(pkg, query, artist, album, title, focusType)
        val resolvable = runCatching { intent.resolveActivity(ctx.packageManager) != null }.getOrDefault(false)
        if (!resolvable) return false
        return runCatching {
            launch(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Polls remote playback state. [poll] returns true only once the player is genuinely playing.
     * [result] preserves the old success semantics for slow streams that are still buffering or
     * ready-and-queued when the wait window closes, but does NOT latch: a search that reports an
     * early BUFFERING/READY probe and then fails to IDLE, ENDED or paused must report failure so
     * the caller can fall back instead of claiming playback started.
     */
    internal class PlaybackStartGate {
        private var wasStarting = false

        fun poll(isPlaying: Boolean, playbackState: Int, playWhenReady: Boolean): Boolean {
            if (isPlaying) return true
            wasStarting = playbackState == androidx.media3.common.Player.STATE_BUFFERING ||
                (playbackState == androidx.media3.common.Player.STATE_READY && playWhenReady)
            return false
        }

        fun result(): Boolean = wasStarting
    }

    /**
     * Binds a `MediaController` and asks it to play [query] (or to resume when blank).
     * Returns false when the app exposes no Media3/MediaBrowser service, times out, or rejects the request.
     */
    private suspend fun playViaController(
        ctx: Context,
        pkg: String,
        query: String,
        artist: String? = null,
        album: String? = null,
        title: String? = null,
        focusType: String? = null,
    ): Boolean {
        val service = findMediaService(ctx, pkg) ?: return false
        val controller = connectController(ctx, service) ?: return false
        return try {
            withContext(Dispatchers.Main.immediate) {
                if (query.isEmpty()) {
                    controller.prepare()
                    controller.play()
                } else {
                    val extras = android.os.Bundle().apply {
                        putString(android.app.SearchManager.QUERY, query)
                        putString(MediaStore.EXTRA_MEDIA_FOCUS, focusMimeType(focusType))
                        artist?.trim()?.takeIf { it.isNotEmpty() }?.let { putString(MediaStore.EXTRA_MEDIA_ARTIST, it) }
                        album?.trim()?.takeIf { it.isNotEmpty() }?.let { putString(MediaStore.EXTRA_MEDIA_ALBUM, it) }
                        title?.trim()?.takeIf { it.isNotEmpty() }?.let { putString(MediaStore.EXTRA_MEDIA_TITLE, it) }
                    }
                    val item = MediaItem.Builder()
                        .setRequestMetadata(
                            MediaItem.RequestMetadata.Builder()
                                .setSearchQuery(query)
                                .setExtras(extras)
                                .build(),
                        )
                        .build()
                    controller.setMediaItem(item)
                    controller.prepare()
                    controller.play()
                }
            }
            // Wait up to ~5s for the remote player to actually start playing, keeping this
            // controller bound the whole time. Releasing on the first STATE_BUFFERING poll is too
            // early for a service that resolves the request asynchronously: a Media3 service with
            // no controller left and nothing playing yet is torn down by the system, taking the
            // play that was about to start with it (Nori reads the library for the search query,
            // about 1-2s on a cold start, and ended its PlaybackService right as playback began).
            // Note: checking `currentMediaItem != null` alone caused false positives on stale items
            // when a search returned 0 results (e.g. AntennaPod kept its old item and stayed STATE_IDLE).
            var started = false
            val gate = PlaybackStartGate()
            for (i in 0 until 20) {
                kotlinx.coroutines.delay(250)
                val playing = withContext(Dispatchers.Main.immediate) {
                    gate.poll(
                        isPlaying = controller.isPlaying,
                        playbackState = controller.playbackState,
                        playWhenReady = controller.playWhenReady,
                    )
                }
                if (playing) {
                    started = true
                    break
                }
            }
            // A slow stream still buffering when the window closes counts as started, as before.
            started || gate.result()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        } finally {
            // Release even when the caller cancelled the turn (e.g. user tapped Stop): a plain
            // withContext here would be skipped by cancellation and leak the controller binding.
            withContext(Dispatchers.Main.immediate + NonCancellable) {
                runCatching { controller.release() }
            }
        }
    }

    /**
     * Connects to a Media3 `MediaLibraryService` (like AntennaPod's `Media3PlaybackService`) via `MediaBrowser`,
     * browses subscribed shows (`subscriptions`) and recent episodes (`episodes` / `queue`), fuzzy-matches
     * the requested show/episode name (stripping filler words like "the" and "podcast"), and starts playback
     * of the matching episode directly. Returns the matched title if playback actually began, or null.
     */
    private suspend fun playPodcastViaLibraryBrowse(ctx: Context, pkg: String, query: String): String? {
        val service = findMediaService(ctx, pkg) ?: return null
        val browser = connectBrowser(ctx, service) ?: return null
        return try {
            val queryTokens = tokenizePodcastQuery(query)
            if (queryTokens.isEmpty()) return null

            // 1. Check subscribed shows ("subscriptions" in AntennaPod)
            val subs = getBrowserChildren(ctx, browser, "subscriptions")
            val bestFeed = subs
                .map { item -> item to scorePodcastTitle(queryTokens, item.mediaMetadata.title?.toString().orEmpty()) }
                .filter { it.second > 0 }
                .maxByOrNull { it.second }
                ?.first

            var targetEpisode: MediaItem? = null
            var targetLabel: String? = null

            if (bestFeed != null) {
                val feedEpisodes = getBrowserChildren(ctx, browser, bestFeed.mediaId)
                targetEpisode = feedEpisodes.firstOrNull { it.mediaMetadata.isPlayable != false }
                val feedName = bestFeed.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: query
                val epName = targetEpisode?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }
                targetLabel = if (epName != null) "\"$epName\" ($feedName)" else "\"$feedName\""
            }

            // 2. If no feed matched, check queue, continue_listening, downloads, and recent episodes
            if (targetEpisode == null) {
                val buckets = listOf("continue_listening", "queue", "downloads", "episodes")
                var bestScore = 0
                for (bucket in buckets) {
                    val items = getBrowserChildren(ctx, browser, bucket)
                    for (item in items) {
                        val title = item.mediaMetadata.title?.toString().orEmpty()
                        val artist = item.mediaMetadata.artist?.toString().orEmpty()
                        val album = item.mediaMetadata.albumTitle?.toString().orEmpty()
                        val sc = scorePodcastTitle(queryTokens, "$title $artist $album")
                        if (sc > bestScore) {
                            bestScore = sc
                            targetEpisode = item
                            targetLabel = title.ifBlank { query }
                        }
                    }
                    if (bestScore >= 80) break
                }
            }

            val chosen = targetEpisode ?: return null
            withContext(Dispatchers.Main.immediate) {
                browser.setMediaItem(chosen)
                browser.prepare()
                browser.play()
            }
            // Wait up to ~5s for playback to actually start, keeping the browser bound meanwhile
            // (same Media3 service-teardown race as playViaController).
            val gate = PlaybackStartGate()
            var started = false
            for (i in 0 until 20) {
                kotlinx.coroutines.delay(250)
                val playing = withContext(Dispatchers.Main.immediate) {
                    gate.poll(
                        isPlaying = browser.isPlaying,
                        playbackState = browser.playbackState,
                        playWhenReady = browser.playWhenReady,
                    )
                }
                if (playing) {
                    started = true
                    break
                }
            }
            if (started || gate.result()) targetLabel ?: query else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        } finally {
            withContext(Dispatchers.Main.immediate + NonCancellable) {
                runCatching { browser.release() }
            }
        }
    }

    internal fun tokenizePodcastQuery(raw: String): List<String> {
        val stopWords = setOf("the", "a", "an", "podcast", "podcasts", "episode", "show", "latest", "newest", "new", "play", "of", "on", "antennapod")
        val cleaned = raw.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() && it !in stopWords }
        return cleaned.ifEmpty {
            raw.lowercase().replace(Regex("[^a-z0-9\\s]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        }
    }

    internal fun scorePodcastTitle(queryTokens: List<String>, candidateTitle: String): Int {
        if (queryTokens.isEmpty() || candidateTitle.isBlank()) return 0
        val candNorm = candidateTitle.lowercase().replace(Regex("[^a-z0-9\\s]"), " ")
        val candTokens = candNorm.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (candTokens.isEmpty()) return 0
        val joinedQuery = queryTokens.joinToString(" ")
        if (candNorm.contains(joinedQuery)) return 100
        var matched = 0
        for (qt in queryTokens) {
            if (candTokens.any { it == qt || it.startsWith(qt) || (qt.length >= 4 && it.contains(qt)) }) {
                matched++
            }
        }
        if (matched == 0) return 0
        return if (matched == queryTokens.size) 90 else (matched * 70) / queryTokens.size
    }

    private suspend fun connectBrowser(ctx: Context, service: ComponentName): MediaBrowser? {
        val token = SessionToken(ctx, service)
        val future: ListenableFuture<MediaBrowser> = withContext(Dispatchers.Main.immediate) {
            MediaBrowser.Builder(ctx, token).buildAsync()
        }
        return awaitBuilt(ctx, future) { runCatching { it.release() } }
    }

    /**
     * Awaits a Media3 builder future without leaking the late result. A timeout/cancellation cancels
     * the future; if the browser/controller still completes afterwards its listener releases it.
     */
    private suspend fun <T> awaitBuilt(
        ctx: Context,
        future: ListenableFuture<T>,
        release: (T) -> Unit,
    ): T? {
        return try {
            withTimeoutOrNull(CONTROLLER_TIMEOUT_MS) {
                suspendCancellableCoroutine<T?> { cont ->
                    future.addListener(
                        {
                            val instance = runCatching { future.get() }.getOrNull()
                            if (instance == null) {
                                if (cont.isActive) cont.resume(null)
                            } else if (cont.isActive) {
                                cont.resume(instance) { _, _, _ -> runCatching { release(instance) } }
                            } else {
                                runCatching { release(instance) }
                            }
                        },
                        ContextCompat.getMainExecutor(ctx),
                    )
                    cont.invokeOnCancellation { runCatching { future.cancel(true) } }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun getBrowserChildren(ctx: Context, browser: MediaBrowser, parentId: String): List<MediaItem> {
        val future = withContext(Dispatchers.Main.immediate) {
            browser.getChildren(parentId, 0, 100, null)
        }
        return try {
            withTimeoutOrNull(2_500L) {
                suspendCancellableCoroutine { cont ->
                    future.addListener(
                        {
                            val items = runCatching { future.get()?.value?.toList() }.getOrNull().orEmpty()
                            if (cont.isActive) cont.resume(items)
                        },
                        ContextCompat.getMainExecutor(ctx),
                    )
                }
            }.orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Controller-only resume used by the music path when no query was given. */
    private suspend fun resumeViaController(ctx: Context, pkg: String): Boolean = playViaController(ctx, pkg, "")

    private suspend fun connectController(ctx: Context, service: ComponentName): MediaController? {
        val token = SessionToken(ctx, service)
        val future: ListenableFuture<MediaController> = withContext(Dispatchers.Main.immediate) {
            MediaController.Builder(ctx, token).buildAsync()
        }
        return awaitBuilt(ctx, future) { runCatching { it.release() } }
    }

    /**
     * Legacy `audio_service` apps (Finamp) expose only `android.media.browse.MediaBrowserService`
     * plus a `MEDIA_PLAY_FROM_SEARCH` activity. For those, the activity intent is the supported
     * search-and-play contract; a Media3 controller cannot pass RequestMetadata.searchQuery over
     * the legacy bridge.
     */
    internal fun prefersPlayFromSearchForSearch(serviceAction: String?, canPlayFromSearch: Boolean): Boolean =
        serviceAction == LEGACY_BROWSER_SERVICE_ACTION && canPlayFromSearch

    private fun prefersPlayFromSearch(ctx: Context, pkg: String): Boolean {
        val action = findMediaServiceAction(ctx, pkg) ?: return false
        val canPlayFromSearch = runCatching {
            Intent(ACTION_PLAY_FROM_SEARCH).setPackage(pkg).resolveActivity(ctx.packageManager) != null
        }.getOrDefault(false)
        return prefersPlayFromSearchForSearch(action, canPlayFromSearch)
    }

    private fun findMediaService(ctx: Context, pkg: String): ComponentName? = findMediaServiceEntry(ctx, pkg)?.second

    private fun findMediaServiceAction(ctx: Context, pkg: String): String? = findMediaServiceEntry(ctx, pkg)?.first

    private fun findMediaServiceEntry(ctx: Context, pkg: String): Pair<String, ComponentName>? {
        val pm = ctx.packageManager
        for (action in MEDIA_SERVICE_ACTIONS) {
            val resolved = runCatching {
                pm.queryIntentServices(Intent(action).setPackage(pkg), PackageManager.MATCH_ALL)
            }.getOrDefault(emptyList()).firstOrNull() ?: continue
            val info = resolved.serviceInfo
            if (!info.exported) continue
            return action to ComponentName(info.packageName, info.name)
        }
        return null
    }

    /** Launches the app and sends a play media key; returns null when there is nothing to launch. */
    private fun launchAndPressPlay(ctx: Context, pkg: String, launch: (Intent) -> Unit): Unit? {
        val launchIntent = runCatching { ctx.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull() ?: return null
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { launch(launchIntent) }.getOrNull() ?: return null
        runCatching {
            val am = ctx.getSystemService(AudioManager::class.java) ?: return@runCatching
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
        return Unit
    }

    private fun appLabel(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun isInstalled(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getApplicationInfo(pkg, 0)
        true
    }.getOrDefault(false)
}
