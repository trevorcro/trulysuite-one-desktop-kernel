package org.unifiedhub.truly_camera

import android.app.Activity
import android.app.NotificationManager
import android.media.AudioManager
import android.content.Intent
import android.provider.Settings
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel

/**
 * The phone's own Do Not Disturb, on the `trustedmutuals/dnd` channel
 * (services/phone_dnd.dart), for the camera's "Do Not Disturb while
 * recording?" (the user asked, 2026-10-05):
 *
 *   hasAccess()        -> whether the user has let the app change it
 *   openAccess()       opens the system screen that grants that
 *   filter()           -> the interruption filter now (1 all, 2 priority,
 *                         3 none, 4 alarms; 0 unknown)
 *   setFilter(filter)  -> true when set (false without access)
 *   ringerMode()       -> the ringer now (0 silent, 1 vibrate, 2 normal):
 *                         Photo Burst speaks its countdown only at 2 (the
 *                         user asked, 2026-10-22). Needs no permission.
 *
 * Changing Do Not Disturb needs "Do Not Disturb access", which only the
 * user can give, in Settings; ACCESS_NOTIFICATION_POLICY in the manifest is
 * what lists the app there.
 */
class DndChannel(private val activity: Activity) {
    companion object {
        const val CHANNEL = "trustedmutuals/dnd"
    }

    private val manager: NotificationManager?
        get() = activity.getSystemService(NotificationManager::class.java)

    fun register(messenger: BinaryMessenger) {
        MethodChannel(messenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "hasAccess" -> result.success(manager?.isNotificationPolicyAccessGranted == true)
                "openAccess" -> {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        result.success(true)
                    } catch (e: Exception) {
                        result.success(false)
                    }
                }
                "filter" -> result.success(manager?.currentInterruptionFilter ?: 0)
                "ringerMode" -> result.success(
                    activity.getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL,
                )
                "setFilter" -> {
                    val filter = call.argument<Int>("filter") ?: 0
                    val m = manager
                    if (m == null || !m.isNotificationPolicyAccessGranted || filter !in 1..4) {
                        result.success(false)
                    } else {
                        try {
                            m.setInterruptionFilter(filter)
                            result.success(true)
                        } catch (e: SecurityException) {
                            result.success(false)
                        }
                    }
                }
                else -> result.notImplemented()
            }
        }
    }
}
