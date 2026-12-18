package org.unifiedhub.truly_camera

import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BinaryMessenger

/**
 * The Camera's Android side as a plugin of its own (the user asked,
 * 2026-10-21: the Camera as a library, packages/truly_camera, used by Truly
 * Suite Camera and, later, All In One). What All In One's MainActivity does
 * for these channels is done here: each is made with the activity once one
 * is attached.
 *
 *   trustedmutuals/dnd                    DndChannel.kt
 *
 * The Camera settings shared with our other apps
 * (`trustedmutuals/shared_camera_settings`) are truly_camera_roll's since
 * 2026-11-01, with what the Camera and Truly Suite Photos share.
 *
 * The same channel names and calls as All In One's, so the Dart code is
 * unchanged. An app must not register both this plugin and its own copies.
 * Saving to the phone (`trustedmutuals/media_save`) is truly_media's;
 * reading its own photos, videos and audio (`trustedmutuals/media_library`)
 * is truly_media_library's since 2026-10-26, in Truly Suite Camera only.
 * Screen Capture (`trustedmutuals/screen_record`, its
 * foreground service and the face bubble over other apps) is
 * truly_screen_record's since 2026-10-26 (the user asked: each
 * Play-restricted permission in one package an app opts into), and only
 * Truly Suite Screen Capture's since 2026-11-14: no app with the camera
 * has it.
 */
class TrulyCameraPlugin : FlutterPlugin, ActivityAware {

    private var messenger: BinaryMessenger? = null

    override fun onAttachedToEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        messenger = engine.binaryMessenger
    }

    override fun onDetachedFromEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        messenger = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) = attach(binding)

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) = attach(binding)

    override fun onDetachedFromActivityForConfigChanges() {}

    override fun onDetachedFromActivity() {}

    private fun attach(binding: ActivityPluginBinding) {
        val messenger = messenger ?: return
        // The phone's Do Not Disturb while the camera records (a video here,
        // or the screen through truly_screen_record), and its ringer mode.
        DndChannel(binding.activity).register(messenger)
    }
}
