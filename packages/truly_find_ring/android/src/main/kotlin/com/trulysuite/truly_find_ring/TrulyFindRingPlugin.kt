package com.trulysuite.truly_find_ring

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodChannel

/**
 * The ring's Dart side (TrulyFindRing) talks to it here:
 *
 *   trulysuite/find_ring
 *     testRing()                  -> rings this phone as a find would
 *                                    ("Test the ring" on the card)
 *     ring({command})             -> rings for a command no push brought
 *     loudPing({volume})          -> one dong (Loud Ping) for a command no
 *                                    push brought; false when not played
 *     stopRing()                  -> stops it, as Stop on the phone does
 *     ringing({command})          -> whether that command's ring rings now
 *     waitEnd({command, millis})  -> how it ended (phone, finder, time),
 *                                    once it has; null if not by then
 *     fullScreenAllowed()         -> whether the page can come over the
 *                                    lock screen (Android 14+ asks)
 *     about()                     -> {osVersion, make, model}
 *     dndAccess() / openDndAccess()  Do Not Disturb access, and its page
 */
class TrulyFindRingPlugin : FlutterPlugin {
    companion object {
        const val CHANNEL = "trulysuite/find_ring"
    }

    private var channel: MethodChannel? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        val context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, CHANNEL).apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "testRing" -> {
                        FindRingService.ring(context, FindRing("test", "", "", FindRing.SECONDS, test = true))
                        result.success(true)
                    }
                    // A ring no push brought (found waiting at a start).
                    "ring" -> {
                        val command = call.argument<String>("command") ?: ""
                        val allowed = FindPrefs.ringOn(context)
                        if (allowed && command.isNotEmpty() && FindRingService.current?.command != command) {
                            // Who asked, when Dart has it (another app on the
                            // phone ringing in the asked one's place).
                            FindRingService.ring(
                                context,
                                FindRing(
                                    command,
                                    call.argument<String>("fromPlatform") ?: "",
                                    call.argument<String>("fromName") ?: "",
                                    call.argument<String>("seconds")?.toIntOrNull() ?: FindRing.SECONDS,
                                    test = false,
                                ),
                            )
                        }
                        result.success(allowed)
                    }
                    // A Loud Ping no push brought: one dong, "Let it ring" allowing.
                    "loudPing" -> {
                        val volume = (call.argument<Number>("volume") ?: 1.0).toFloat()
                        result.success(FindPrefs.ringOn(context) && LoudPing.play(context, volume))
                    }
                    "stopRing" -> {
                        FindRingService.stop(context, FindRing.BY_PHONE)
                        result.success(null)
                    }
                    "ringing" -> result.success(FindRingService.current?.command == call.argument<String>("command"))
                    "waitEnd" -> waitEnd(
                        context,
                        call.argument<String>("command") ?: "",
                        (call.argument<Number>("millis") ?: 0).toLong(),
                        result,
                    )
                    "fullScreenAllowed" -> result.success(fullScreenAllowed(context))
                    // The ring lifts Do Not Disturb only with Android's
                    // "Do Not Disturb access" (the Lost Device card, 2026-11-10).
                    "dndAccess" -> result.success(com.trulysuite.truly_ringtones.DndLift.allowed(context))
                    "openDndAccess" -> result.success(com.trulysuite.truly_ringtones.DndLift.openSettings(context))
                    // What the phone is, for the owner's device list.
                    "about" -> result.success(
                        mapOf(
                            "osVersion" to "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                            "make" to Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
                            "model" to Build.MODEL,
                        ),
                    )
                    else -> result.notImplemented()
                }
            }
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
    }

    private fun waitEnd(context: Context, command: String, millis: Long, result: MethodChannel.Result) {
        FindPrefs.endedHow(context, command)?.let {
            result.success(it)
            return
        }
        if (FindRingService.current?.command != command) {
            // Never rang here (the card's settings said no, or Android
            // would not start it): nothing will end.
            result.success(null)
            return
        }
        var answered = false
        lateinit var listener: (String, String) -> Unit
        val timeout = Runnable {
            if (answered) return@Runnable
            answered = true
            FindRingService.onEnded.remove(listener)
            result.success(null)
        }
        listener = { ended, how ->
            if (ended == command) {
                main.post {
                    if (!answered) {
                        answered = true
                        main.removeCallbacks(timeout)
                        FindRingService.onEnded.remove(listener)
                        result.success(how)
                    }
                }
            }
        }
        FindRingService.onEnded.add(listener)
        main.postDelayed(timeout, millis)
    }

    private fun fullScreenAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() ?: false
    }
}
