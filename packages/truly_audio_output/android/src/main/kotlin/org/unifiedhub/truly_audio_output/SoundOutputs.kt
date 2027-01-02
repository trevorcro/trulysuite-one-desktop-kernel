package org.unifiedhub.truly_audio_output

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * The places music can play on this phone now (2026-12-29, for Media
 * Player's Multiple outputs): its speaker, and the Bluetooth and wired ones
 * that are connected. Never the earpiece, nor a headset's voice link. Other
 * packages' Android sides use it too (truly_music). No permission.
 */
object SoundOutputs {
    /** By [keyOf], the speaker first. */
    fun connected(context: Context): Map<String, AudioDeviceInfo> {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return emptyMap()
        val found = LinkedHashMap<String, AudioDeviceInfo>()
        for (device in audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).sortedBy {
            if (it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) 0 else 1
        }) {
            if (forMusic(device)) found.putIfAbsent(keyOf(device), device)
        }
        return found
    }

    /**
     * The same for the same headphones when they come back: Android's own
     * device numbers change each time they connect.
     */
    fun keyOf(device: AudioDeviceInfo): String {
        val kind = kindOf(device)
        return if (kind == "speaker") kind else "$kind:${device.productName}"
    }

    private fun forMusic(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET -> true
        AudioDeviceInfo.TYPE_HEARING_AID -> Build.VERSION.SDK_INT >= 28
        else -> Build.VERSION.SDK_INT >= 31 &&
            (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
    }

    /**
     * "earpiece" (as a microphone: the bottom one), "speaker" (the back
     * one), "bluetooth", "wired" or "other".
     */
    fun kindOf(device: AudioDeviceInfo): String {
        val type = device.type
        if (Build.VERSION.SDK_INT >= 31 &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) {
            return "bluetooth"
        }
        return when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID -> "bluetooth"
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> "wired"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
            AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                if (Build.VERSION.SDK_INT >= 28 && device.address == "back") "speaker" else "earpiece"
            else -> "other"
        }
    }
}
