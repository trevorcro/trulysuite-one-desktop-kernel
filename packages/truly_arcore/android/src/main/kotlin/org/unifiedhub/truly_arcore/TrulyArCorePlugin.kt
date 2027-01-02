package org.unifiedhub.truly_arcore

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.ar.core.ArCoreApk
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry

/**
 * Google Play Services for AR (ARCore) for the Camera's AR sphere
 * (2026-12-16, the user: "SOME WAY FOR THE USER TO BE ABLE TO TELL IF THEY
 * ARE MOVING THE CAMERA AS OPPOSED TO SPINNING IT"). One session at a time
 * ([ArCameraSession]): the back camera's picture drawn into a Flutter
 * texture, the camera's pose each frame, a frame as a JPEG on request.
 * No cloud feature, no permission of its own.
 *
 * trulysuite/arcore (method):
 *   availability           "installed", "installable" (supported, ARCore
 *                          missing or too old), "checking" (ask again),
 *                          "unsupported", "unknown"
 *   install {asked}        ArCoreApk.requestInstall: "installed",
 *                          "requested" (Play's install opened: ask again
 *                          with asked=false when the app is back),
 *                          "declined", "unsupported"
 *   open                   {textureId, width, height (the picture as shown,
 *                          the phone's natural way up), imageWidth,
 *                          imageHeight, sensorOrientation}; errors
 *                          "not_installed", "no_camera_permission",
 *                          "camera_busy", "unsupported"
 *   pause / resume / close
 *   torch {on}             the back camera's torch (Config.FlashMode)
 *   grab                   the next tracked frame: {jpeg (upright by its
 *                          EXIF orientation), width, height (as stored),
 *                          q, p, image}, or null
 * trulysuite/arcore/events (event): each camera frame, {tracking, state,
 *   reason, q: [x, y, z, w], p: [x, y, z], image: [fx, fy, w, h],
 *   texture: [fx, fy, w, h], t}. q and p are the camera's display-oriented
 *   pose (the phone's natural orientation: x right along the screen, y up
 *   along it, z out of it) in ARCore's world (y up, gravity aligned, x and
 *   z level, its heading arbitrary); the Dart side turns them into the
 *   panorama's world.
 */
class TrulyArCorePlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler,
    EventChannel.StreamHandler {
    private var context: Context? = null
    private var textures: TextureRegistry? = null
    private var activity: Activity? = null
    private var methods: MethodChannel? = null
    private var events: EventChannel? = null
    private var sink: EventChannel.EventSink? = null
    private var camera: ArCameraSession? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        textures = binding.textureRegistry
        methods = MethodChannel(binding.binaryMessenger, "trulysuite/arcore").also {
            it.setMethodCallHandler(this)
        }
        events = EventChannel(binding.binaryMessenger, "trulysuite/arcore/events").also {
            it.setStreamHandler(this)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        closeCamera()
        methods?.setMethodCallHandler(null)
        events?.setStreamHandler(null)
        methods = null
        events = null
        context = null
        textures = null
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
        closeCamera()
    }

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        sink = events
    }

    override fun onCancel(arguments: Any?) {
        sink = null
    }

    private fun closeCamera() {
        camera?.close()
        camera = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "availability" -> result.success(availability())
            "install" -> install(call.argument<Boolean>("asked") ?: true, result)
            "open" -> open(result)
            "pause" -> {
                camera?.pause()
                result.success(null)
            }
            "resume" -> {
                camera?.resume()
                result.success(null)
            }
            "close" -> {
                closeCamera()
                result.success(null)
            }
            "torch" -> {
                val cam = camera
                if (cam == null) {
                    result.success(false)
                } else {
                    cam.torch(call.argument<Boolean>("on") ?: false) { ok -> result.success(ok) }
                }
            }
            "grab" -> {
                val cam = camera
                if (cam == null) result.success(null) else cam.grab(result)
            }
            else -> result.notImplemented()
        }
    }

    private fun availability(): String {
        val ctx = context ?: return "unsupported"
        val a = try {
            ArCoreApk.getInstance().checkAvailability(ctx)
        } catch (e: Throwable) {
            return "unknown"
        }
        return when {
            a == ArCoreApk.Availability.SUPPORTED_INSTALLED -> "installed"
            a == ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED ||
                a == ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> "installable"
            a == ArCoreApk.Availability.UNKNOWN_CHECKING -> "checking"
            a.isUnsupported -> "unsupported"
            else -> "unknown"
        }
    }

    private fun install(asked: Boolean, result: MethodChannel.Result) {
        val act = activity
        if (act == null) {
            result.error("no_activity", "No screen to ask from", null)
            return
        }
        try {
            when (ArCoreApk.getInstance().requestInstall(act, asked)) {
                ArCoreApk.InstallStatus.INSTALLED -> result.success("installed")
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> result.success("requested")
                else -> result.success("unknown")
            }
        } catch (e: UnavailableUserDeclinedInstallationException) {
            result.success("declined")
        } catch (e: UnavailableDeviceNotCompatibleException) {
            result.success("unsupported")
        } catch (e: Exception) {
            result.error("install", e.toString(), null)
        }
    }

    private fun open(result: MethodChannel.Result) {
        val ctx: Context? = activity ?: context
        val registry = textures
        if (ctx == null || registry == null) {
            result.error("unsupported", "Not attached", null)
            return
        }
        closeCamera()
        val cam = ArCameraSession(ctx, registry.createSurfaceProducer(), main) { event ->
            sink?.success(event)
        }
        camera = cam
        cam.open { info, error ->
            if (error != null) {
                if (camera === cam) camera = null
                cam.close()
                result.error(error.first, error.second, null)
            } else {
                result.success(info)
            }
        }
    }
}
