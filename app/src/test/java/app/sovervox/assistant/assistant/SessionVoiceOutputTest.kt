package app.sovervox.assistant.assistant

import android.app.KeyguardManager
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.config.SovervoxConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class SessionVoiceOutputTest {
    private fun controller(app: android.app.Application) = AssistantController(app) { null }

    @Test fun headsetTriggeredSessionSpeaksWhileLockedThenRestoresQuietDefault() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(true)
        ConfigStore.save(app, SovervoxConfig(speakReplies = false, speakWhenLocked = false))
        val controller = controller(app)
        try {
            controller.refreshVoiceOutputState()
            assertFalse("locked default stays muted", controller.state.value.voiceOutputEnabled)

            controller.beginVoiceSession(forceVoiceOutput = true)
            assertTrue("headset/car trigger must not be silenced on the lock screen", controller.state.value.voiceOutputEnabled)

            controller.endVoiceSession()
            assertFalse("closing the popup restores the lock-screen default", controller.state.value.voiceOutputEnabled)
        } finally {
            controller.stopCurrent()
        }
    }

    @Test fun manualMuteTapOverridesHeadsetTriggerForTheRestOfTheSession() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(true)
        ConfigStore.save(app, SovervoxConfig(speakReplies = true, speakWhenLocked = false))
        val controller = controller(app)
        try {
            controller.beginVoiceSession(forceVoiceOutput = true)
            assertTrue(controller.state.value.voiceOutputEnabled)

            controller.toggleVoiceOutput()
            assertFalse(controller.state.value.voiceOutputEnabled)
            controller.refreshVoiceOutputState()
            assertFalse("refresh must not re-enable speech after an explicit mute", controller.state.value.voiceOutputEnabled)
        } finally {
            controller.stopCurrent()
        }
    }

    @Test fun headsetOverrideDoesNotOverrideSpeakRepliesWhenUnlocked() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(false)
        ConfigStore.save(app, SovervoxConfig(speakReplies = false, speakWhenLocked = false))
        val controller = controller(app)
        try {
            controller.beginVoiceSession(forceVoiceOutput = true)
            assertFalse(
                "the headset override only overrides the lock-screen mute default",
                controller.state.value.voiceOutputEnabled,
            )
        } finally {
            controller.stopCurrent()
        }
    }
}
