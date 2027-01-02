package com.trulysuite.truly_find_ring

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.trulysuite.truly_ringtones.LoudRing
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Find Your Device's ring (the user asked, 2026-11-09): the phone rings at
 * full volume, on the alarm stream (silent mode does not mute it), with Do
 * Not Disturb lifted when the app may and the flashlight blinking
 * (2026-11-10), for
 * [FindRing.seconds] or until Stop is tapped on it or the owner stops it
 * from the other device. A short foreground service (Android 14+:
 * shortService) with a notification whose full-screen intent opens
 * [FindRingActivity] over the lock screen.
 *
 * How it ended is written down ([FindPrefs.ended]) and told to whoever
 * waits ([onEnded]): Dart reports it to the server.
 */
class FindRingService : Service() {
    companion object {
        private const val ACTION_RING = "com.trulysuite.truly_find_ring.RING"
        private const val ACTION_STOP = "com.trulysuite.truly_find_ring.STOP"
        const val CHANNEL = "find_device"
        const val NOTIFICATION_ID = 7601

        /** The ring now, for the activity; null when quiet. */
        @Volatile
        var current: FindRing? = null
            private set

        /** When [current] stops by itself (SystemClock.elapsedRealtime). */
        @Volatile
        var endsAt: Long = 0
            private set

        /** Told (main thread) when a ring ends: its command, and how. */
        val onEnded = CopyOnWriteArraySet<(String, String) -> Unit>()

        fun ring(context: Context, ring: FindRing) {
            val intent = ring.into(Intent(context, FindRingService::class.java).setAction(ACTION_RING))
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // Android would not start it from here: nothing rings, and
                // the owner's page says the phone did not answer.
            }
        }

        fun stop(context: Context, by: String) {
            if (current == null) return
            try {
                context.startService(
                    Intent(context, FindRingService::class.java).setAction(ACTION_STOP).putExtra("by", by),
                )
            } catch (e: Exception) {
                // Not allowed to reach the service from here: it stops by itself.
            }
        }

        /** Find Your Device's notification channel (truly_find_device's
         *  "location sent" notice uses it too). */
        fun channelId(context: Context): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager?.getNotificationChannel(CHANNEL) == null) {
                    // Silent: the service plays the sound and vibrates itself.
                    val channel = NotificationChannel(CHANNEL, "Find Your Device", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "This phone ringing because its owner is looking for it"
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        setBypassDnd(true)
                    }
                    manager?.createNotificationChannel(channel)
                }
            }
            return CHANNEL
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var loud: LoudRing? = null
    private val byTime = Runnable { end(FindRing.BY_TIME) }

    // The flashlight blinks while it rings (the user asked, 2026-11-10:
    // "flash the screen and flashlight when ringing"). Torch mode needs no
    // camera permission; a phone with no flash, or its camera in use, just
    // rings.
    private var torch: String? = null
    private var torchOn = false
    private val blink = object : Runnable {
        override fun run() {
            val id = torch ?: return
            torchOn = !torchOn
            try {
                getSystemService(android.hardware.camera2.CameraManager::class.java)?.setTorchMode(id, torchOn)
            } catch (e: Exception) {
                torch = null
                return
            }
            main.postDelayed(this, 500)
        }
    }

    private fun startBlinking() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val cameras = getSystemService(android.hardware.camera2.CameraManager::class.java) ?: return
        torch = try {
            cameras.cameraIdList.firstOrNull {
                cameras.getCameraCharacteristics(it)
                    .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (e: Exception) {
            null
        }
        main.removeCallbacks(blink)
        if (torch != null) main.post(blink)
    }

    private fun stopBlinking() {
        main.removeCallbacks(blink)
        val id = torch ?: return
        torch = null
        torchOn = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                getSystemService(android.hardware.camera2.CameraManager::class.java)?.setTorchMode(id, false)
            } catch (e: Exception) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RING -> FindRing.from(intent)?.let { begin(it) } ?: quit()
            ACTION_STOP -> end(intent.getStringExtra("by") ?: FindRing.BY_PHONE)
            else -> if (current == null) quit()
        }
        return START_NOT_STICKY
    }

    private fun notification(ring: FindRing): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, FindRingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getBroadcast(
            this,
            2,
            Intent(this, FindStopReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, channelId(this))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Finding this phone")
            .setContentText(
                if (ring.test) "Testing the ring" else "Rung by its owner from ${ring.fromWords()}",
            )
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(0, "Stop ringing", stop)
            .build()
    }

    private fun begin(ring: FindRing) {
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(ring), type)
        } catch (e: Exception) {
            quit()
            return
        }
        // A ring in place of another: the first one ended, by the new one.
        current?.let { if (it.command != ring.command) told(it.command, FindRing.BY_FINDER) }
        main.removeCallbacks(byTime)
        current = ring
        endsAt = SystemClock.elapsedRealtime() + ring.seconds * 1000L
        val player = loud ?: LoudRing(this).also { loud = it }
        player.start(maxMillis = (ring.seconds + 10) * 1000L)
        startBlinking()
        main.postDelayed(byTime, ring.seconds * 1000L)
    }

    private fun end(by: String) {
        val ring = current
        loud?.stop()
        stopBlinking()
        main.removeCallbacks(byTime)
        current = null
        quit()
        if (ring != null) told(ring.command, by)
    }

    private fun told(command: String, by: String) {
        FindPrefs.ended(this, command, by)
        onEnded.forEach { it(command, by) }
    }

    private fun quit() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {}
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    /** Android 14+: a short service past its time. The ring is over by then anyway. */
    override fun onTimeout(startId: Int) {
        end(FindRing.BY_TIME)
    }

    override fun onDestroy() {
        if (current != null) end(FindRing.BY_TIME)
        loud?.stop()
        stopBlinking()
        loud = null
        super.onDestroy()
    }
}
