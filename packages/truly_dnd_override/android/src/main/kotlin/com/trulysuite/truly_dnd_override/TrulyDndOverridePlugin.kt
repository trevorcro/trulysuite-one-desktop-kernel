package com.trulysuite.truly_dnd_override

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.trulysuite.truly_ringtones.DndLift
import com.trulysuite.truly_ringtones.LoudRing
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray

/**
 * Ring through Do Not Disturb (the user asked, 2026-11-12: "make a person's
 * phone call or message ring even if we are do not disturb mode, also make
 * it vibrate if possible"). The people are a shared_preferences string list
 * the Dart side keeps (DndOverride.key), read here so an app's own push
 * code can ring with no Dart running (Truly One's TrulyNativeNotifications).
 *
 * Only while Do Not Disturb is on: otherwise the call or message rings as
 * it always does and nothing is added. The ring is truly_ringtones'
 * LoudRing (the alarm stream, vibrating, Do Not Disturb lifted when the app
 * has access), in a short foreground service ([DndRingService]) so a closed
 * app's process is not frozen mid-ring.
 */
object DndOverride {
    // shared_preferences' file and its string list prefix (JSON_LIST_PREFIX).
    private const val PREFS = "FlutterSharedPreferences"
    private const val LIST_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIGxpc3Qu!"
    private const val KEY = "flutter.truly_dnd_override.people"

    /** A call rings at most this long (a call's own ring stops after a minute). */
    const val CALL_MS = 60_000L

    /** A message rings this long. */
    const val CHIME_MS = 4_000L

    /** Whether [userId]'s calls and messages ring through. */
    fun wants(context: Context, userId: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return try {
            val raw = prefs.getString(KEY, null) ?: return false
            if (!raw.startsWith(LIST_PREFIX)) return false
            val list = JSONArray(raw.substring(LIST_PREFIX.length))
            (0 until list.length()).any { list.optString(it) == userId.toString() }
        } catch (e: Exception) {
            false
        }
    }

    /** Whether Do Not Disturb is on now (or lifted by a ring of ours still going). */
    fun dndOn(context: Context): Boolean {
        if (DndRingService.ringing) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            ?: return false
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    /**
     * Before the call's or message's own notification goes up: with Do Not
     * Disturb access, Do Not Disturb is lifted now (put back after [millis]
     * or [stop]), so that notification shows and rings as it always does,
     * the caller's name and the full call screen included (the user saw a
     * loud ring but not who was calling, 2026-11-12: Do Not Disturb had
     * hidden the call's notification). True when lifted: nothing more is
     * needed; false (no access, or not wanted): [ringCall] / [chime] after.
     */
    fun liftFor(context: Context, userId: Long, millis: Long): Boolean {
        if (!wants(context, userId) || !dndOn(context) || !DndLift.allowed(context)) return false
        DndLift.lift(context)
        DndRingService.hold(context, millis)
        return true
    }

    /**
     * A call from [userId], Do Not Disturb not lifted (no access): rings
     * through on the alarm stream until [stop] or a minute, with its own
     * notification saying who ([title], [text]) and opening the call when
     * tapped ([tap]).
     */
    fun ringCall(context: Context, userId: Long, title: String = "", text: String = "", tap: android.app.PendingIntent? = null) {
        if (wants(context, userId) && dndOn(context)) {
            DndRingService.start(context, RingtoneManager.TYPE_RINGTONE, CALL_MS, title, text, tap, call = true)
        }
    }

    /** A message from [userId]: rings through a few seconds while Do Not Disturb is on. */
    fun chime(context: Context, userId: Long, title: String = "", text: String = "", tap: android.app.PendingIntent? = null) {
        if (wants(context, userId) && dndOn(context)) {
            DndRingService.start(context, RingtoneManager.TYPE_NOTIFICATION, CHIME_MS, title, text, tap, call = false)
        }
    }

    /** Stops a ring (the call answered, turned down or ended). */
    fun stop(context: Context) = DndRingService.stop(context)
}

/**
 * The ring through Do Not Disturb, as a short foreground service (Android
 * 14+: shortService, no extra permission), started from a push.
 */
class DndRingService : Service() {
    companion object {
        private const val ACTION_RING = "com.trulysuite.truly_dnd_override.RING"
        private const val ACTION_HOLD = "com.trulysuite.truly_dnd_override.HOLD"
        private const val ACTION_STOP = "com.trulysuite.truly_dnd_override.STOP"
        private const val CHANNEL = "dnd_override"
        // Seen while it rings: who is calling, over Do Not Disturb.
        private const val CHANNEL_RING = "dnd_override_ring"
        private const val NOTIFICATION_ID = 7611

        @Volatile
        var ringing = false
            private set

        /** Do Not Disturb already lifted ([DndLift.lift]): kept so for [millis], then put back. */
        fun hold(context: Context, millis: Long) = launch(
            context,
            Intent(context, DndRingService::class.java).setAction(ACTION_HOLD).putExtra("millis", millis),
        )

        fun start(
            context: Context,
            type: Int,
            millis: Long,
            title: String = "",
            text: String = "",
            tap: android.app.PendingIntent? = null,
            call: Boolean = false,
        ) = launch(
            context,
            Intent(context, DndRingService::class.java)
                .setAction(ACTION_RING)
                .putExtra("type", type)
                .putExtra("millis", millis)
                .putExtra("title", title)
                .putExtra("text", text)
                .putExtra("tap", tap)
                .putExtra("call", call),
        )

        private fun launch(context: Context, intent: Intent) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // Android would not start it from here: the call or message
                // is still shown, as Do Not Disturb allows.
            }
        }

        fun stop(context: Context) {
            if (!ringing) return
            try {
                context.startService(Intent(context, DndRingService::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                // Not reachable from here: it stops by itself.
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var loud: LoudRing? = null
    private val byTime = Runnable { end() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            end()
            return START_NOT_STICKY
        }
        val millis = intent?.getLongExtra("millis", DndOverride.CHIME_MS) ?: DndOverride.CHIME_MS
        if (intent?.action == ACTION_HOLD) {
            // Do Not Disturb lifted already: the call's own notification
            // rings and shows; this only puts it back after.
            showSelf("Do Not Disturb paused", "Back on when this call or message is over", null, call = false, quiet = true)
            ringing = true
            main.removeCallbacks(byTime)
            main.postDelayed(byTime, millis)
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val tap = intent?.getParcelableExtra<android.app.PendingIntent>("tap")
        showSelf(
            intent?.getStringExtra("title").orEmpty(),
            intent?.getStringExtra("text").orEmpty(),
            tap,
            call = intent?.getBooleanExtra("call", false) ?: false,
            quiet = false,
        )
        val type = intent?.getIntExtra("type", RingtoneManager.TYPE_RINGTONE) ?: RingtoneManager.TYPE_RINGTONE
        val sound: Uri? = RingtoneManager.getActualDefaultRingtoneUri(this, type)
            ?: RingtoneManager.getDefaultUri(type)
        ringing = true
        (loud ?: LoudRing(this).also { loud = it }).start(sound, millis + 5_000L)
        main.removeCallbacks(byTime)
        main.postDelayed(byTime, millis)
        return START_NOT_STICKY
    }

    private fun end() {
        main.removeCallbacks(byTime)
        loud?.stop()
        loud = null
        ringing = false
        // A crash mid-ring left it lifted: put back now.
        DndLift.restore(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = end()

    override fun onDestroy() {
        main.removeCallbacks(byTime)
        loud?.stop()
        loud = null
        ringing = false
        super.onDestroy()
    }

    /**
     * The foreground service's notification. Ringing: who is calling or
     * writing and in which app ([title], [text]: "Jen J Love", "Truly voice
     * call"), as high as Android allows, opening the call or chat ([tap]),
     * a call's over the lock screen too (the user could not see who was
     * calling, 2026-11-12). [quiet]: only holding Do Not Disturb lifted.
     */
    private fun showSelf(title: String, text: String, tap: android.app.PendingIntent?, call: Boolean, quiet: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = if (quiet) CHANNEL else CHANNEL_RING
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager?.getNotificationChannel(channel) == null) {
            manager?.createNotificationChannel(
                if (quiet) {
                    NotificationChannel(CHANNEL, "Do Not Disturb paused", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Do Not Disturb paused for someone you chose"
                        setSound(null, null)
                        enableVibration(false)
                    }
                } else {
                    // Silent: the service rings and vibrates itself.
                    NotificationChannel(CHANNEL_RING, "Ringing through Do Not Disturb", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Who is calling or messaging while Do Not Disturb is on"
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        setBypassDnd(true)
                    }
                },
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val icon = applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_lock_silent_mode_off
        val app = applicationInfo.loadLabel(packageManager).toString()
        builder
            .setSmallIcon(icon)
            .setContentTitle(title.ifEmpty { "Ringing through Do Not Disturb" })
            .setContentText(if (quiet) text else listOf(text, app).filter { it.isNotEmpty() }.joinToString(" · "))
            .setSubText(if (quiet) null else "Ringing through Do Not Disturb")
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (!quiet) {
            builder.setCategory(if (call) Notification.CATEGORY_CALL else Notification.CATEGORY_MESSAGE)
            @Suppress("DEPRECATION")
            builder.setPriority(Notification.PRIORITY_MAX)
        }
        if (tap != null) {
            builder.setContentIntent(tap)
            // A call opens over the lock screen, as its own notification does.
            if (call) builder.setFullScreenIntent(tap, true)
        }
        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}

/** The Dart side's channel, "trulysuite/dnd_override". */
class TrulyDndOverridePlugin : FlutterPlugin {
    private var channel: MethodChannel? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        val context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "trulysuite/dnd_override").also {
            it.setMethodCallHandler { call, result ->
                when (call.method) {
                    "allowed" -> result.success(DndLift.allowed(context))
                    "openSettings" -> result.success(DndLift.openSettings(context))
                    "dndOn" -> result.success(DndOverride.dndOn(context))
                    // The person was checked on the Dart side.
                    "ring" -> {
                        if (DndOverride.dndOn(context)) {
                            // With access, lifted: the app's own ringtone is
                            // heard; else the loud ring.
                            if (DndLift.allowed(context)) {
                                DndLift.lift(context)
                                DndRingService.hold(context, DndOverride.CALL_MS)
                            } else {
                                DndRingService.start(context, RingtoneManager.TYPE_RINGTONE, DndOverride.CALL_MS)
                            }
                        }
                        result.success(true)
                    }
                    "chime" -> {
                        if (DndOverride.dndOn(context)) {
                            DndRingService.start(context, RingtoneManager.TYPE_NOTIFICATION, DndOverride.CHIME_MS)
                        }
                        result.success(true)
                    }
                    "stop" -> {
                        DndRingService.stop(context)
                        result.success(true)
                    }
                    else -> result.notImplemented()
                }
            }
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
    }
}
