package org.unifiedhub.truly_call_outputs

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.cloudwebrtc.webrtc.FlutterWebRTCPlugin
import com.cloudwebrtc.webrtc.audio.AudioProcessingAdapter
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.webrtc.AudioTrackSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/**
 * A call heard on several outputs at once (2026-12-28, the user: "multiple
 * outputs which let them select more than one output"). The call's own output
 * is flutter_webrtc's; here each other person's sound is taken from their
 * WebRTC track as it is played (AudioTrackSink, 10 ms at a time) and played
 * again on every further output, held there by setPreferredDevice.
 *
 * Channel "trulysuite/call_outputs":
 *  - "play" {tracks, outputs, guard}: what should be playing now, asked again every
 *    second; answers each output's state: "playing", "quiet" (playing, the
 *    media volume at zero), "waiting" (no sound came yet), "refused" (Android
 *    sends it elsewhere; it is then silent) or "gone" (no such output);
 *    with guard the microphone is turned down while they talk (EchoGuard);
 *  - "stop".
 * No permission.
 */
class TrulyCallOutputsPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private var channel: MethodChannel? = null
    private var binding: FlutterPlugin.FlutterPluginBinding? = null
    private var maker: HandlerThread? = null

    /** By the track's id. Changed on the main thread only. */
    private val taps = HashMap<String, Tap>()

    /** On the microphone while their echo is to be kept out, else null. */
    private var guard: MicrophoneGuard? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        this.binding = binding
        channel = MethodChannel(binding.binaryMessenger, "trulysuite/call_outputs").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        stop()
        channel?.setMethodCallHandler(null)
        channel = null
        this.binding = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "play" -> result.success(
                play(
                    call.argument<List<String>>("tracks") ?: emptyList(),
                    call.argument<List<String>>("outputs") ?: emptyList(),
                    call.argument<Boolean>("guard") ?: false,
                )
            )
            "stop" -> {
                stop()
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    private fun play(
        tracks: List<String>,
        outputs: List<String>,
        guarded: Boolean,
    ): Map<String, String> {
        val audio = binding?.applicationContext
            ?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return emptyMap()
        val devices = outputs.associateWith { deviceFor(audio, it) }

        for (gone in taps.keys - tracks.toSet()) taps.remove(gone)?.end()
        val calls = binding?.getPlugin(FlutterWebRTCPlugin::class.java) as? FlutterWebRTCPlugin
        guardMicrophone(guarded, calls)
        for (id in tracks) {
            val track = try {
                calls?.getRemoteTrack(id) as? org.webrtc.AudioTrack
            } catch (_: Throwable) {
                null
            }
            val had = taps[id]
            if (had != null && had.track === track) continue
            had?.end()
            taps.remove(id)
            if (track == null) continue
            val tap = Tap(track, Handler(makerThread().looper))
            tap.guard = guard?.echo
            try {
                track.addSink(tap)
                taps[id] = tap
            } catch (_: Throwable) {
                // The track went meanwhile.
            }
        }

        val quiet = audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        val answer = HashMap<String, String>()
        for (tap in taps.values) tap.keepOnly(outputs)
        for ((output, device) in devices) {
            if (device == null) {
                for (tap in taps.values) tap.drop(output)
                answer[output] = "gone"
                continue
            }
            val states = taps.values.map { it.playOn(output, device) }
            answer[output] = when {
                states.any { it == State.PLAYING } -> if (quiet) "quiet" else "playing"
                states.any { it == State.REFUSED } -> "refused"
                else -> "waiting"
            }
        }
        return answer
    }

    /**
     * The microphone turned down while they are heard, or left alone. In
     * flutter_webrtc's own place for it: after the call's noise and level
     * work, just before the sound is sent.
     */
    private fun guardMicrophone(on: Boolean, calls: FlutterWebRTCPlugin?) {
        val had = guard
        if (on == (had != null)) return
        had?.end()
        guard = null
        if (on) {
            guard = try {
                calls?.audioProcessingController?.capturePostProcessing
                    ?.let { MicrophoneGuard(it) }
            } catch (_: Throwable) {
                null
            }
        }
        for (tap in taps.values) tap.guard = guard?.echo
    }

    private fun stop() {
        guardMicrophone(false, null)
        for (tap in taps.values) tap.end()
        taps.clear()
        maker?.quitSafely()
        maker = null
    }

    private fun makerThread(): HandlerThread =
        maker ?: HandlerThread("truly-call-outputs").also {
            it.start()
            maker = it
        }

    /** The output [name] stands for (flutter_webrtc's names), or null. */
    private fun deviceFor(audio: AudioManager, name: String): AudioDeviceInfo? {
        val all = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val types = when (name) {
            "speaker" -> listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            "earpiece" -> listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            "wired-headset" -> listOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
            )
            "bluetooth" -> {
                val media = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                val le = if (Build.VERSION.SDK_INT >= 31) {
                    listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)
                } else {
                    emptyList()
                }
                media + le + AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            else -> emptyList()
        }
        for (type in types) all.firstOrNull { it.type == type }?.let { return it }
        return null
    }

    private enum class State { WAITING, PLAYING, REFUSED }

    /** [echo]'s loudness put on the microphone's sound, 10 ms at a time. */
    private class MicrophoneGuard(private val place: AudioProcessingAdapter) :
        AudioProcessingAdapter.ExternalAudioFrameProcessing {
        val echo = EchoGuard()
        private var last = 1f

        init {
            place.addProcessor(this)
        }

        override fun initialize(sampleRateHz: Int, numChannels: Int) {}

        override fun reset(newRate: Int) {}

        /** On WebRTC's microphone thread: 32-bit floats, 16-bit loud. */
        override fun process(numBands: Int, numFrames: Int, buffer: ByteBuffer) {
            val sound = buffer.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
            val n = sound.remaining()
            if (n == 0) return
            var sum = 0.0
            for (i in 0 until n) {
                val one = sound.get(i).toDouble()
                sum += one * one
            }
            val to = echo.gainFor(sqrt(sum / n).toFloat(), System.nanoTime() / 1_000_000)
            val from = last
            last = to
            if (from == 1f && to == 1f) return
            for (i in 0 until n) {
                sound.put(i, sound.get(i) * (from + (to - from) * (i + 1) / n))
            }
        }

        fun end() = place.removeProcessor(this)
    }

    /** One person's sound, handed to each further output. */
    private class Tap(val track: org.webrtc.AudioTrack, private val maker: Handler) :
        AudioTrackSink {
        private val outs = ConcurrentHashMap<String, Out>()

        @Volatile
        var guard: EchoGuard? = null

        /** On WebRTC's sound thread: must never wait. */
        override fun onData(
            sound: ByteBuffer,
            bitsPerSample: Int,
            sampleRate: Int,
            channels: Int,
            frames: Int,
            capturedMs: Long,
        ) {
            if (bitsPerSample != 16) return
            guard?.heard(loudness(sound), System.nanoTime() / 1_000_000)
            for (out in outs.values) out.write(sound.duplicate(), sampleRate, channels, frames)
        }

        private fun loudness(sound: ByteBuffer): Float {
            val samples = sound.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
            val n = samples.remaining()
            if (n == 0) return 0f
            var sum = 0.0
            for (i in 0 until n) {
                val one = samples.get(i).toDouble()
                sum += one * one
            }
            return sqrt(sum / n).toFloat()
        }

        fun playOn(output: String, device: AudioDeviceInfo): State {
            val had = outs[output]
            if (had != null && had.device.id == device.id) return had.state()
            had?.end()
            outs[output] = Out(device, maker)
            return State.WAITING
        }

        fun drop(output: String) {
            outs.remove(output)?.end()
        }

        fun keepOnly(outputs: List<String>) {
            for (output in outs.keys.toList()) if (output !in outputs) drop(output)
        }

        fun end() {
            try {
                track.removeSink(this)
            } catch (_: Throwable) {
                // Closed with its call already.
            }
            for (output in outs.keys.toList()) drop(output)
        }
    }

    /** One person's sound on one output. */
    private class Out(val device: AudioDeviceInfo, private val maker: Handler) {
        private val lock = Any()
        private var player: AudioTrack? = null
        private var rate = 0
        private var channels = 0
        private var making = false
        private var refused = false
        private var ended = false

        fun write(sound: ByteBuffer, sampleRate: Int, channelCount: Int, frames: Int) {
            synchronized(lock) {
                if (ended || refused) return
                val now = player
                if (now != null && rate == sampleRate && channels == channelCount) {
                    // What does not fit is dropped, so it never falls behind.
                    val size = minOf(sound.remaining(), frames * channelCount * 2)
                    try {
                        now.write(sound, size, AudioTrack.WRITE_NON_BLOCKING)
                    } catch (_: Throwable) {
                    }
                    return
                }
                if (making) return
                making = true
                // Made on a thread of its own: this one plays the call.
                maker.post { make(sampleRate, channelCount) }
            }
        }

        private fun make(sampleRate: Int, channelCount: Int) {
            val made = try {
                val mask = if (channelCount == 1) {
                    AudioFormat.CHANNEL_OUT_MONO
                } else {
                    AudioFormat.CHANNEL_OUT_STEREO
                }
                val least = AudioTrack.getMinBufferSize(
                    sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
                val built = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            // As media: a second "call" sound would follow
                            // the call to its own output.
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(mask)
                            .build()
                    )
                    // 80 ms at most behind the call.
                    .setBufferSizeInBytes(maxOf(least, sampleRate / 1000 * 80 * channelCount * 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                // Silent until Android is seen to send it where it belongs.
                built.setVolume(0f)
                if (built.setPreferredDevice(device)) {
                    built.play()
                    built
                } else {
                    built.release()
                    null
                }
            } catch (_: Throwable) {
                null
            }
            synchronized(lock) {
                making = false
                if (ended) {
                    release(made)
                    return
                }
                release(player)
                player = made
                refused = made == null
                rate = sampleRate
                channels = channelCount
            }
        }

        fun state(): State {
            synchronized(lock) {
                if (refused) return State.REFUSED
                val now = player ?: return State.WAITING
                val where = try {
                    now.routedDevice
                } catch (_: Throwable) {
                    null
                }
                if (where == null) return State.WAITING
                val right = where.id == device.id
                now.setVolume(if (right) 1f else 0f)
                return if (right) State.PLAYING else State.REFUSED
            }
        }

        fun end() {
            synchronized(lock) {
                ended = true
                release(player)
                player = null
            }
        }

        private fun release(track: AudioTrack?) {
            try {
                track?.pause()
                track?.flush()
                track?.release()
            } catch (_: Throwable) {
            }
        }
    }
}
