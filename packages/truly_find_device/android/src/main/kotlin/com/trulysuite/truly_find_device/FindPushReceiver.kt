package com.trulysuite.truly_find_device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * A find push (serverws FcmPush.Find: {"type": "find", "find": ring|stop|
 * loud_ping|locate, "command", "fromPlatform", "fromName", "seconds",
 * "volume", "at", "lead"})
 * acted on
 * the moment it comes, with no Dart, with the app open or closed: a ring
 * starts ringing at once, a stop stops it. Android hands Firebase's push
 * broadcast to every receiver of it in the app, so firebase_messaging's
 * own still runs the Dart handler, which claims the command and says how
 * it went (TrulyFindDevice.answerFromPush).
 *
 * Only when this device's "Calls from yourself" (the Lost Device card,
 * kept in shared_preferences) lets it ring.
 */
class FindPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            val extras = intent.extras ?: return
            if (extras.getString("type") != "find") return
            val command = extras.getString("command") ?: return
            when (extras.getString("find")) {
                "ring" -> {
                    // "Calls from yourself" (this device's): a ring needs
                    // only it; "Find my devices" is for locating.
                    if (!FindPrefs.ringOn(context)) return
                    // Another Truly app on this phone was asked ("lead":
                    // "false", the user asked 2026-11-11): it rings, not
                    // this one. Dart waits a few seconds and rings here
                    // only if that one never took the ring up (the phone
                    // never rings twice).
                    if (extras.getString("lead") == "false") return
                    FindRingService.ring(
                        context,
                        FindRing(
                            command = command,
                            fromPlatform = extras.getString("fromPlatform") ?: "",
                            fromName = extras.getString("fromName") ?: "",
                            seconds = extras.getString("seconds")?.toIntOrNull() ?: FindRing.SECONDS,
                            test = false,
                        ),
                    )
                }
                "stop" -> FindRingService.stop(context, FindRing.BY_FINDER)
                // Loud Ping (the user asked, 2026-11-16): one dong, at the
                // sender's volume, gated by "Let it ring" as a ring is. The
                // receiver is kept alive (goAsync) the 3 s it sounds.
                "loud_ping" -> {
                    if (!FindPrefs.ringOn(context)) return
                    val volume = extras.getString("volume")?.toFloatOrNull() ?: 1f
                    val pending = goAsync()
                    if (!LoudPing.play(context, volume) { pending.finish() }) pending.finish()
                }
                // "photo" / "listen" wake the app from
                // truly_locate_remote_record's own receiver (2026-11-16), in
                // an app that has it. "stop_listen" must never reach the
                // ring's "stop".
            }
        } catch (e: Exception) {
            // Never in the way of firebase_messaging's own receiver.
            Log.w("TrulyFind", "find push: $e")
        }
    }
}

/**
 * Find Your Device's Loud Ping: one dong (truly_ringtones' LoudRing.dong),
 * from the push or from Dart. Not while a ring rings (it is louder already),
 * and one dong at a time.
 */
object LoudPing {
    @Volatile
    private var playing: com.trulysuite.truly_ringtones.LoudRing? = null

    /** Plays it; false when it was not started (onDone is then not told). */
    fun play(context: Context, volume: Float, onDone: () -> Unit = {}): Boolean {
        if (FindRingService.current != null || playing != null) return false
        val dong = com.trulysuite.truly_ringtones.LoudRing(context)
        playing = dong
        dong.dong(volume) {
            playing = null
            onDone()
        }
        return true
    }
}

/** The Stop button on the ringing notification. */
class FindStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        FindRingService.stop(context, FindRing.BY_PHONE)
    }
}

/** One ring: which command asked for it, from what, for how long. */
data class FindRing(
    val command: String,
    val fromPlatform: String,
    val fromName: String,
    val seconds: Int,
    /** "Test the ring" on the phone itself: no command, nobody to tell. */
    val test: Boolean,
) {
    companion object {
        const val SECONDS = 120
        const val BY_PHONE = "phone"
        const val BY_FINDER = "finder"
        const val BY_TIME = "time"

        fun from(intent: Intent?): FindRing? {
            val command = intent?.getStringExtra("command") ?: return null
            return FindRing(
                command,
                intent.getStringExtra("fromPlatform") ?: "",
                intent.getStringExtra("fromName") ?: "",
                intent.getIntExtra("seconds", SECONDS),
                intent.getBooleanExtra("test", false),
            )
        }
    }

    fun into(intent: Intent): Intent = intent
        .putExtra("command", command)
        .putExtra("fromPlatform", fromPlatform)
        .putExtra("fromName", fromName)
        .putExtra("seconds", seconds)
        .putExtra("test", test)

    /** "a Windows PC": what rang it, as the lock-screen page says. */
    fun fromWords(): String = when (fromPlatform) {
        "windows" -> "a Windows PC"
        "macos" -> "a Mac"
        "linux" -> "a Linux computer"
        "web" -> "a browser"
        "ios" -> "an iPhone"
        "android" -> "another Android device"
        else -> "another of its devices"
    }
}

/**
 * The card's settings, as Dart's shared_preferences keeps them
 * (FlutterSharedPreferences, keys "flutter.<key>"), and how each ring
 * ended, for Dart to read back.
 */
object FindPrefs {
    private const val PREFS = "FlutterSharedPreferences"
    private const val FIND = "flutter.truly_find_device.find"
    private const val RING = "flutter.truly_find_device.ring"
    private const val ENDED = "flutter.truly_find_device.ended."

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Off until turned on, after the disclosure of what is sent (the user
     * asked, 2026-11-25, for Google Play's User Data policy; on unless
     * turned off before). The same default as Dart's TrulyFindDevice.
     */
    fun findOn(context: Context): Boolean = prefs(context).getBoolean(FIND, false)

    fun ringOn(context: Context): Boolean = prefs(context).getBoolean(RING, true)

    /** How command's ring ended: phone, finder or time. */
    fun ended(context: Context, command: String, how: String) {
        prefs(context).edit().putString(ENDED + command, how).apply()
    }

    fun endedHow(context: Context, command: String): String? = prefs(context).getString(ENDED + command, null)
}
