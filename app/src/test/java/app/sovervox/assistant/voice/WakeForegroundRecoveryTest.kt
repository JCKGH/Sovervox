package app.sovervox.assistant.voice

import android.Manifest
import android.app.Application
import android.content.Intent
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.config.SovervoxConfig
import app.sovervox.assistant.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class WakeForegroundRecoveryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun requestedOnResume(optedIn: Boolean, permitted: Boolean): List<Intent> {
        ConfigStore.save(app, SovervoxConfig(wakeWordEnabled = optedIn))
        val sys = shadowOf(app)
        if (permitted) sys.grantPermissions(Manifest.permission.RECORD_AUDIO)
        else sys.denyPermissions(Manifest.permission.RECORD_AUDIO)
        fun takeWakeRequests() = generateSequence { sys.nextStartedService }
            .filter { it.component?.className == WakeWordService::class.java.name }.toList()
        // The assistant role can remain selected after a process stop without an onReady callback.
        assertNull(SovervoxVoiceInteractionService.instance)
        assertFalse(WakeWordService.running.value)
        takeWakeRequests()
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        return try { takeWakeRequests() } finally { activity.pause().stop().destroy() }
    }

    @Test fun openingTheAppRestoresTheEnabledListenerWithoutAnAssistantRebind() {
        assertEquals("Opening the foreground app must recover a missing, opted-in listener", 1,
            requestedOnResume(optedIn = true, permitted = true).size)
    }

    private fun packageUpdate(optedIn: Boolean, selected: Boolean): List<Intent> {
        ConfigStore.save(app, SovervoxConfig(wakeWordEnabled = optedIn))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val component = android.content.ComponentName(app, SovervoxVoiceInteractionService::class.java)
        android.provider.Settings.Secure.putString(app.contentResolver, "voice_interaction_service",
            if (selected) component.flattenToShortString() else "other.app/.Voice")
        val update = Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName)
        val manifestReceivers = app.packageManager.queryBroadcastReceivers(update, 0)
        for (entry in manifestReceivers) {
            if (entry.activityInfo.name == WakeWordBootReceiver::class.java.name) WakeWordBootReceiver().onReceive(app, update)
        }
        return generateSequence { shadowOf(app).nextStartedService }
            .filter { it.component?.className == WakeWordService::class.java.name }.toList()
    }

    @Test fun aRealPackageReplacementRestoresTheOptedInDefaultAssistantWithoutLaunchingUI() {
        assertEquals("The installed manifest and receiver must recover listening on an app update", 1,
            packageUpdate(optedIn = true, selected = true).size)
    }

    @Test fun anUpdateDoesNotStartTheMicrophoneForAnUnselectedAssistant() {
        assertTrue(packageUpdate(optedIn = true, selected = false).isEmpty())
    }

    @Test fun anUpdateRespectsASavedOptOut() {
        assertTrue(packageUpdate(optedIn = false, selected = true).isEmpty())
    }

    @Test fun queuedRecoveryRechecksAnOptOutBeforeStartingTheWorker() {
        val queued = requestedOnResume(optedIn = true, permitted = true).single()
        ConfigStore.save(app, SovervoxConfig(wakeWordEnabled = false))
        val service = Robolectric.buildService(WakeWordService::class.java).create()
        try {
            assertEquals(android.app.Service.START_NOT_STICKY, service.get().onStartCommand(queued, 0, 1))
            assertFalse(WakeWordService.running.value)
        } finally { service.destroy() }
    }

    @Test fun overlappingRecoveryCallbacksDoNotInterruptAHealthyWakeWorker() {
        val queued = requestedOnResume(optedIn = true, permitted = true).single()
        val service = Robolectric.buildService(WakeWordService::class.java).create()
        val done = java.util.concurrent.CountDownLatch(1)
        val live = Thread { try { done.await() } catch (_: InterruptedException) {} }
        // Model an existing blocking audio thread without loading native microphone/ONNX code on the host.
        val slot = WakeWordService::class.java.getDeclaredField("worker").apply { isAccessible = true }
        live.start()
        slot.set(service.get(), live)
        try {
            repeat(2) { assertEquals(android.app.Service.START_STICKY, service.get().onStartCommand(queued, 0, it + 1)) }
            assertSame("Opening or rebinding the app must not replace the live worker", live, slot.get(service.get()))
            assertTrue(live.isAlive)
        } finally { done.countDown(); live.join(2_000); service.destroy() }
    }

    @Test fun openingTheAppNeverEnablesAnOptedOutListener() {
        assertTrue(requestedOnResume(optedIn = false, permitted = true).isEmpty())
    }

    @Test fun openingTheAppCannotStartAMicrophoneWithoutPermission() {
        assertTrue(requestedOnResume(optedIn = true, permitted = false).isEmpty())
    }
}
