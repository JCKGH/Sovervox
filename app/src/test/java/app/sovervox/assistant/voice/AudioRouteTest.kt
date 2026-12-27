package app.sovervox.assistant.voice

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AudioRouteTest {
    private fun c(id: Int, type: Int) = AudioRoute.Candidate(id, type)

    @Test fun activeMediaBluetoothOutputWinsOverOtherConnectedDevices() {
        val chosen = AudioRoute.chooseBluetoothOutput(
            activeMedia = listOf(c(7, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)),
            outputs = listOf(
                c(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                c(2, AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                c(7, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
        assertEquals(7, chosen?.id)
    }

    @Test fun respectsExplicitSpeakerSelectionInsteadOfForcingBluetooth() {
        assertNull(
            AudioRoute.chooseBluetoothOutput(
                activeMedia = listOf(c(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)),
                outputs = listOf(
                    c(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                    c(9, AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                    c(8, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                ),
            ),
        )
    }

    @Test fun withoutAnActiveMediaRoutePrefersConnectedBluetoothA2dp() {
        val chosen = AudioRoute.chooseBluetoothOutput(
            activeMedia = emptyList(),
            outputs = listOf(
                c(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                c(9, AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                c(8, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
        assertEquals(8, chosen?.id)
    }

    @Test fun prefersLeAudioHeadsetsOverClassicSco() {
        val chosen = AudioRoute.chooseBluetoothOutput(
            activeMedia = emptyList(),
            outputs = listOf(
                c(5, AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
                c(6, AudioDeviceInfo.TYPE_BLE_HEADSET),
            ),
        )
        assertEquals(6, chosen?.id)
    }

    @Test fun noBluetoothDevicesMeansNoPreferredRoute() {
        assertNull(
            AudioRoute.chooseBluetoothOutput(
                activeMedia = listOf(c(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)),
                outputs = listOf(c(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)),
            ),
        )
        assertFalse(AudioRoute.isBluetoothAudio(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(AudioRoute.isBluetoothAudio(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
    }
}
