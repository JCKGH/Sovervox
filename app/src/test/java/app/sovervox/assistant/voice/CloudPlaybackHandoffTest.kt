package app.sovervox.assistant.voice

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CloudPlaybackHandoffTest {
    @Test fun delayedPreparedPlayerCannotOrphanItsPlayingReplacement() {
        val ctx = RuntimeEnvironment.getApplication()
        val backend = CloudTtsPlayback(ctx, OkHttpClient())
        fun source(name: String) = File(ctx.cacheDir, name).apply {
            writeBytes(byteArrayOf(0))
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(absolutePath), ShadowMediaPlayer.MediaInfo(30000, 0))
        }
        val first = source("first.mp3")
        val second = source("second.mp3")
        val checked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val valid = AtomicBoolean(true)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val old = worker.submit<Boolean> { backend.play(first, {
                val observed = valid.get()
                checked.countDown()
                check(resume.await(2, TimeUnit.SECONDS))
                observed
            }) {} }
            assertTrue(checked.await(2, TimeUnit.SECONDS))
            valid.set(false)
            backend.stop()
            assertTrue(backend.play(second, { true }) {})
            resume.countDown()
            assertFalse(old.get(2, TimeUnit.SECONDS))
            assertTrue("Stale worker deleted the replacement recording", second.exists())
            backend.stop()
            assertFalse("The active player was no longer reachable to stop", second.exists())
        } finally {
            resume.countDown()
            backend.stop()
            worker.shutdownNow()
            first.delete()
            second.delete()
        }
    }
}
