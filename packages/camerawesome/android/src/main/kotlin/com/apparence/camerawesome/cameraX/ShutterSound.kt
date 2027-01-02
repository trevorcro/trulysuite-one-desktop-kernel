package com.apparence.camerawesome.cameraX

import android.media.AudioAttributes
import android.media.SoundPool
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * TRULY PATCH (2026-12-31, PATCHED.md): a photo's own short sound
 * (`CameraShutterSound`). A SoundPool takes no audio focus, so music goes
 * on, and as a sonification it is silent on a phone set to silent.
 */
class ShutterSound : MethodChannel.MethodCallHandler {
    private var pool: SoundPool? = null
    private var sound = 0

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            // CameraX itself makes no sound.
            "forced" -> result.success(false)
            "load" -> load(call.argument<String>("path"), result)
            "play" -> {
                val stream = if (sound == 0) 0 else pool?.play(sound, 1f, 1f, 1, 0, 1f) ?: 0
                result.success(stream != 0)
            }
            else -> result.notImplemented()
        }
    }

    private fun load(path: String?, result: MethodChannel.Result) {
        release()
        if (path == null) {
            result.success(false)
            return
        }
        val fresh = SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        pool = fresh
        var answered = false
        fresh.setOnLoadCompleteListener { _, id, status ->
            val ready = status == 0 && pool === fresh
            if (ready) sound = id
            if (!answered) {
                answered = true
                result.success(ready)
            }
        }
        if (fresh.load(path, 1) == 0 && !answered) {
            answered = true
            result.success(false)
        }
    }

    fun release() {
        sound = 0
        pool?.release()
        pool = null
    }
}
