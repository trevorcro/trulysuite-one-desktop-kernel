package com.trulysuite.truly_find_device

import android.app.NotificationManager
import android.content.Context
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import com.trulysuite.truly_find_ring.FindRingService
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodChannel
import java.util.Date

/**
 * Find Your Device's own native part, now that the ring is truly_find_ring's
 * (2026-12-21):
 *
 *   trulysuite/find_device
 *     located()                   -> "This phone's location was sent to its
 *                                    owner, 9:52 PM" (the user asked,
 *                                    2026-11-09: a phone is never located
 *                                    without a word on it)
 */
class TrulyFindDevicePlugin : FlutterPlugin {
    companion object {
        const val CHANNEL = "trulysuite/find_device"
        private const val LOCATED_ID = 7602
    }

    private var channel: MethodChannel? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        val context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, CHANNEL).apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "located" -> {
                        located(context)
                        result.success(null)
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

    private fun located(context: Context) {
        try {
            val time = DateFormat.getTimeFormat(context).format(Date())
            // The ring's channel, "Find Your Device" (truly_find_ring).
            val notification = NotificationCompat.Builder(context, FindRingService.channelId(context))
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Find Your Device")
                .setContentText("This phone's location was sent to its owner, $time")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(LOCATED_ID, notification)
        } catch (e: Exception) {
            // Notifications are off: the location was sent all the same.
        }
    }
}
