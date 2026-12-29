package org.unifiedhub.truly_audio_output

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Where the sound plays (2026-12-22, the user: "Let user select where to
 * route to, do this on all platforms."): Android's own output switcher, the
 * one the media controls open, listing the phone's speaker, wired and
 * Bluetooth headphones, a car and cast devices, for THIS app's sound.
 *
 * Channel "trulysuite/audio_output", method "pick" answers what opened:
 *  - "switcher": Android 14+ MediaRouter2.showSystemOutputSwitcher(), or on
 *    Android 11 to 13 the System UI's output dialog (its broadcast, or on
 *    11 the Settings panel), both for this app's package;
 *  - "bluetooth": the phone's Bluetooth settings, where nothing else opens;
 *  - "none": nothing could be opened.
 *
 * Method "route" (2026-12-28) answers what a call really uses now, as a map:
 * "input" and "output", each "earpiece" (as a microphone: the bottom one),
 * "speaker" (the back one), "bluetooth", "wired", "other" or missing when
 * not known, "inputName", a headset's own name, and "headsetLink", "open"
 * or "closed": a Bluetooth headset's voice link.
 * No permission.
 */
class TrulyAudioOutputPlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler {
    private var channel: MethodChannel? = null
    private var context: Context? = null
    private var activity: Activity? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "trulysuite/audio_output").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        context = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "pick" -> result.success(pick())
            "route" -> result.success(route())
            else -> result.notImplemented()
        }
    }

    private fun route(): Map<String, String?>? {
        val audio = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val answer = HashMap<String, String?>()
        try {
            // The microphone Android gave the recording that is running: the
            // call's own (voice communication) before any other app's.
            val recording = audio.activeRecordingConfigurations
            val ours = recording.firstOrNull {
                it.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
            } ?: recording.firstOrNull()
            val microphone = ours?.audioDevice
            if (microphone != null) {
                val kind = kindOf(microphone)
                answer["input"] = kind
                if (kind != "earpiece" && kind != "speaker") {
                    answer["inputName"] = microphone.productName?.toString()
                }
            }
        } catch (_: Throwable) {
        }
        try {
            answer["output"] = if (Build.VERSION.SDK_INT >= 31) {
                audio.communicationDevice?.let { kindOf(it) }
            } else {
                @Suppress("DEPRECATION")
                when {
                    audio.isBluetoothScoOn -> "bluetooth"
                    audio.isSpeakerphoneOn -> "speaker"
                    audio.isWiredHeadsetOn -> "wired"
                    else -> "earpiece"
                }
            }
        } catch (_: Throwable) {
        }
        headsetLink(audio)?.let { answer["headsetLink"] = it }
        return answer
    }

    /**
     * "open" while a Bluetooth headset's voice link is up, else "closed".
     * Only then does its microphone hear anything; Android names the headset
     * as the output a second before that. From the system's own sticky
     * announcement, so nothing is listened to.
     */
    private fun headsetLink(audio: AudioManager): String? = try {
        val said = context?.registerReceiver(
            null, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        @Suppress("DEPRECATION")
        val open = when (said?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)) {
            AudioManager.SCO_AUDIO_STATE_CONNECTED -> true
            AudioManager.SCO_AUDIO_STATE_DISCONNECTED,
            AudioManager.SCO_AUDIO_STATE_CONNECTING -> false
            else -> audio.isBluetoothScoOn
        }
        if (open) "open" else "closed"
    } catch (_: Throwable) {
        null
    }

    private fun kindOf(device: AudioDeviceInfo): String {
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

    private fun pick(): String {
        val app = context ?: return "none"
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                if (MediaRouter2.getInstance(app).showSystemOutputSwitcher()) return "switcher"
            } catch (_: Throwable) {
                // A phone maker's build without it: the older ways below.
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                val intent = Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                    .setPackage("com.android.systemui")
                    .putExtra("package_name", app.packageName)
                app.sendBroadcast(intent)
                return "switcher"
            } catch (_: Throwable) {
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val panel = Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", app.packageName)
            if (start(app, panel)) return "switcher"
        }
        return if (start(app, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) "bluetooth" else "none"
    }

    private fun start(app: Context, intent: Intent): Boolean {
        val from = activity
        return try {
            if (from != null) {
                from.startActivity(intent)
            } else {
                app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
