package app.sovervox.assistant.system

import android.app.SearchManager
import android.content.Intent
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/**
 * Verifies the `MEDIA_PLAY_FROM_SEARCH` intent contract Apple Music and AntennaPod's search activities expect.
 * Robolectric supplies a real Intent implementation, so extras are asserted the way a player would read them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MediaLauncherTest {
    private val musicPkg = "com.apple.android.music"
    private val podcastPkg = "de.danoeh.antennapod"

    @Test
    fun songSearchCarriesQueryFocusPackageAndTitle() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(
            packageName = musicPkg,
            query = "Bohemian Rhapsody",
            artist = "Queen",
            album = "A Night at the Opera",
            title = "Bohemian Rhapsody",
            focusType = "song",
        )

        assertEquals(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, intent.action)
        assertEquals(musicPkg, intent.`package`)
        assertEquals("Bohemian Rhapsody", intent.getStringExtra(SearchManager.QUERY))
        assertEquals("vnd.android.cursor.item/audio", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
        assertEquals("Queen", intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST))
        assertEquals("A Night at the Opera", intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM))
        assertEquals("Bohemian Rhapsody", intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE))
    }

    @Test
    fun artistFocusUsesArtistMimeType() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(musicPkg, "Queen", focusType = "artist")

        assertEquals("vnd.android.cursor.item/artist", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
        assertEquals("Queen", intent.getStringExtra(SearchManager.QUERY))
        assertNull(intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST))
    }

    @Test
    fun albumFocusUsesAlbumMimeType() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(musicPkg, "Abbey Road", focusType = "album")

        assertEquals("vnd.android.cursor.item/album", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
        assertEquals("Abbey Road", intent.getStringExtra(SearchManager.QUERY))
    }

    @Test
    fun playlistFocusUsesPlaylistMimeType() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(musicPkg, "Focus Flow", focusType = "playlist")

        assertEquals("vnd.android.cursor.item/playlist", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
        assertEquals("Focus Flow", intent.getStringExtra(SearchManager.QUERY))
    }

    @Test
    fun podcastSearchTargetsPodcastAppWithPodcastFocus() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(
            packageName = podcastPkg,
            query = "Hard Fork",
            focusType = "podcast",
        )

        assertEquals(podcastPkg, intent.`package`)
        assertEquals("vnd.android.cursor.item/podcast", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
        assertEquals("Hard Fork", intent.getStringExtra(SearchManager.QUERY))
    }

    @Test
    fun emptyQueryStillSendsEmptyStringAndAnyFocus() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(musicPkg, null, focusType = "any")

        assertEquals("", intent.getStringExtra(SearchManager.QUERY))
        assertEquals("vnd.android.cursor.item/*", intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS))
    }

    @Test
    fun blankOptionalExtrasAreOmitted() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(musicPkg, "Hey Jude", artist = "  ", album = "", title = "Hey Jude")

        assertNull(intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST))
        assertNull(intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM))
        assertEquals("Hey Jude", intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE))
        assertEquals("Hey Jude", intent.getStringExtra(SearchManager.QUERY))
    }

    @Test
    fun blankPackageLeavesIntentUnscoped() {
        val intent = MediaLauncher.buildPlayFromSearchIntent("  ", "Hey Jude", focusType = "song")

        assertNull(intent.`package`)
    }

    @Test
    fun intentIsNewTask() {
        val intent = MediaLauncher.buildPlayFromSearchIntent(musicPkg, "Hey Jude", focusType = "song")

        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun focusMimeTypeMapsKnownAndFallbackTypes() {
        assertEquals("vnd.android.cursor.item/audio", MediaLauncher.focusMimeType("song"))
        assertEquals("vnd.android.cursor.item/artist", MediaLauncher.focusMimeType("artist"))
        assertEquals("vnd.android.cursor.item/album", MediaLauncher.focusMimeType("album"))
        assertEquals("vnd.android.cursor.item/playlist", MediaLauncher.focusMimeType("playlist"))
        assertEquals("vnd.android.cursor.item/genre", MediaLauncher.focusMimeType("genre"))
        assertEquals("vnd.android.cursor.item/podcast", MediaLauncher.focusMimeType("podcast"))
        assertEquals("vnd.android.cursor.item/*", MediaLauncher.focusMimeType("anything-else"))
        assertEquals("vnd.android.cursor.item/*", MediaLauncher.focusMimeType(null))
    }

    @Test
    fun podcastQueryMatcherFindsSubscribedShowThroughFillerWords() {
        val tokens = MediaLauncher.tokenizePodcastQuery("the Joe Rogan Podcast")
        assertEquals(listOf("joe", "rogan"), tokens)
        assertTrue(MediaLauncher.scorePodcastTitle(tokens, "The Joe Rogan Experience") >= 90)
        assertEquals(0, MediaLauncher.scorePodcastTitle(tokens, "Hardcore History"))
    }

    @Test
    fun playbackGateKeepsWaitingThroughBufferingUntilActuallyPlaying() {
        val gate = MediaLauncher.PlaybackStartGate()
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_BUFFERING, playWhenReady = true))
        assertTrue("buffering still counts as started after the wait window", gate.result())
        assertTrue(gate.poll(isPlaying = true, playbackState = androidx.media3.common.Player.STATE_READY, playWhenReady = true))
    }

    @Test
    fun playbackGateTreatsReadyWithPlayWhenReadyAsStartingButKeepsWaiting() {
        val gate = MediaLauncher.PlaybackStartGate()
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_READY, playWhenReady = true))
        assertTrue(gate.result())
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_READY, playWhenReady = false))
        assertTrue("paused after READY must not count as started", !gate.result())
    }

    @Test
    fun playbackGateClearsAnEarlyStartWhenTheRequestFails() {
        val gate = MediaLauncher.PlaybackStartGate()
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_BUFFERING, playWhenReady = true))
        assertTrue(gate.result())
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_IDLE, playWhenReady = false))
        assertTrue("buffering then IDLE must not count as started", !gate.result())
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_BUFFERING, playWhenReady = true))
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_ENDED, playWhenReady = false))
        assertTrue("buffering then ENDED must not count as started", !gate.result())
    }

    @Test
    fun playbackGateStillAcceptsASlowStreamThatIsBufferingAtTheDeadline() {
        val gate = MediaLauncher.PlaybackStartGate()
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_IDLE, playWhenReady = true))
        assertTrue(!gate.result())
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_BUFFERING, playWhenReady = true))
        assertTrue(gate.result())
    }

    @Test
    fun playbackGateReportsNotStartedForIdleOrFailedRequests() {
        val gate = MediaLauncher.PlaybackStartGate()
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_IDLE, playWhenReady = true))
        assertTrue(!gate.poll(isPlaying = false, playbackState = androidx.media3.common.Player.STATE_ENDED, playWhenReady = false))
        assertTrue(!gate.result())
    }

    @Test
    fun legacyAudioServicePlayersPreferPlayFromSearchIntent() {
        // Finamp (com.unicornsonlsd.finamp / com.jtech.finamp) exposes only the legacy browser
        // service + a MEDIA_PLAY_FROM_SEARCH activity, so search must take that path.
        assertTrue(
            MediaLauncher.prefersPlayFromSearchForSearch(
                serviceAction = "android.media.browse.MediaBrowserService",
                canPlayFromSearch = true,
            ),
        )
        assertTrue(!MediaLauncher.prefersPlayFromSearchForSearch("android.media.browse.MediaBrowserService", false))
        assertTrue(!MediaLauncher.prefersPlayFromSearchForSearch("androidx.media3.session.MediaLibraryService", true))
        assertTrue(!MediaLauncher.prefersPlayFromSearchForSearch("androidx.media3.session.MediaSessionService", true))
        assertTrue(!MediaLauncher.prefersPlayFromSearchForSearch(null, true))
    }

    @Test
    fun fallbackQueryBuildsSearchTextFromParts() {
        assertEquals(
            "Popular Monster Falling in Reverse",
            MediaLauncher.fallbackQuery(title = "Popular Monster", artist = "Falling in Reverse", album = null),
        )
        assertEquals("Popular Monster", MediaLauncher.fallbackQuery(title = "Popular Monster", artist = null, album = null))
        assertEquals("Nevermind Nirvana", MediaLauncher.fallbackQuery(title = null, artist = "Nirvana", album = "Nevermind"))
        assertEquals("Queen", MediaLauncher.fallbackQuery(title = null, artist = "Queen", album = null))
        assertEquals("", MediaLauncher.fallbackQuery(null, null, null))
    }
}
