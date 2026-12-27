package app.sovervox.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer

/**
 * Picks the user's connected Bluetooth headphones/car as the output for the ready chime and spoken
 * replies. Android normally follows the active media route on its own, but the assistant overlay can
 * start from an HFP voice trigger while the route is in flux; pinning the preferred device makes sure
 * audio goes to the headset instead of leaking out of the phone speaker.
 */
internal object AudioRoute {
    private val bluetoothTypesInPriorityOrder = listOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    )

    fun isBluetoothAudio(type: Int): Boolean = type in bluetoothTypesInPriorityOrder

    internal data class Candidate(val id: Int, val type: Int)

    /**
     * Pure selection policy so the car + headphones cases can be unit-tested without audio hardware.
     * If Android has a current media route (for example the user explicitly picked "This phone" in
     * the output switcher), only follow it when it is Bluetooth; when there is no active media route
     * yet, fall back to the best connected Bluetooth output.
     */
    internal fun chooseBluetoothOutput(activeMedia: List<Candidate>, outputs: List<Candidate>): Candidate? {
        if (activeMedia.isNotEmpty()) return activeMedia.firstOrNull { isBluetoothAudio(it.type) }
        for (type in bluetoothTypesInPriorityOrder) {
            outputs.firstOrNull { it.type == type }?.let { return it }
        }
        return null
    }

    fun preferredBluetoothOutput(ctx: Context): AudioDeviceInfo? {
        val am = runCatching { ctx.getSystemService(AudioManager::class.java) }.getOrNull() ?: return null
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        val activeMedia = runCatching {
            am.getAudioDevicesForAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
            ).toList()
        }.getOrDefault(emptyList())
        val chosen = chooseBluetoothOutput(
            activeMedia = activeMedia.map { Candidate(it.id, it.type) },
            outputs = outputs.map { Candidate(it.id, it.type) },
        ) ?: return null
        return outputs.firstOrNull { it.id == chosen.id }
            ?: activeMedia.firstOrNull { it.id == chosen.id }
    }

    fun hasBluetoothOutput(ctx: Context): Boolean = preferredBluetoothOutput(ctx) != null

    /** True when any Bluetooth audio input or output is connected (headset, car HFP, LE audio). */
    fun hasBluetoothAudio(ctx: Context): Boolean {
        val am = runCatching { ctx.getSystemService(AudioManager::class.java) }.getOrNull() ?: return false
        val devices = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) + am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        }.getOrDefault(emptyArray())
        return devices.any { isBluetoothAudio(it.type) }
    }

    /** Best-effort preferred-route hint; a false return just leaves Android's normal routing in place. */
    fun applyPreferredOutput(ctx: Context, track: AudioTrack): Boolean {
        val device = preferredBluetoothOutput(ctx) ?: return false
        return runCatching { track.setPreferredDevice(device) }.getOrDefault(false)
    }

    fun applyPreferredOutput(ctx: Context, player: MediaPlayer): Boolean {
        val device = preferredBluetoothOutput(ctx) ?: return false
        return runCatching { player.setPreferredDevice(device) }.getOrDefault(false)
    }
}
