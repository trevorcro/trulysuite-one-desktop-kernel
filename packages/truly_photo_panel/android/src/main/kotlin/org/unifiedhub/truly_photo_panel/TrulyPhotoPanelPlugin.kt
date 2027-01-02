package org.unifiedhub.truly_photo_panel

import android.app.Activity
import android.os.Build
import android.os.ext.SdkExtensions
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.embedding.engine.systemchannels.LifecycleChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Android's embedded photo picker over a Flutter page (trulysuite/photo_panel,
 * 2026-12-27). Dart draws the panel and says where the picker goes; the
 * picker's own view stands there over the FlutterView (it always draws above
 * its window, so a Flutter platform view would gain nothing).
 *
 *   available                                 can this phone show it
 *   hasAlbums                                 and open it at the albums
 *   open {id, x, y, width, height, dark, accent, max}
 *   place {id, x, y, width, height, visible}  physical pixels
 *   expanded {id, value}                      nearly full screen, or small
 *   albums {id, value}                        the albums, or the photos
 *   deselect {id, uri}                        a photo let go by the app
 *   close {id}
 *
 * To Dart: opened, failed, granted {uri, name, mime, size}, revoked {uri},
 * done; each with its id.
 */
class TrulyPhotoPanelPlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler {
    private lateinit var channel: MethodChannel
    private var activity: Activity? = null
    private var lifecycle: LifecycleChannel? = null

    /** The one picker open; Any so that older phones never load its class. */
    private var host: Any? = null

    @Suppress("DEPRECATION")
    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        lifecycle = binding.flutterEngine.lifecycleChannel
        channel = MethodChannel(binding.binaryMessenger, "trulysuite/photo_panel")
        channel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
        lifecycle = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) = onAttachedToActivity(binding)

    override fun onDetachedFromActivityForConfigChanges() = onDetachedFromActivity()

    override fun onDetachedFromActivity() {
        if (available) (host as? PhotoPanelHost)?.close()
        host = null
        activity = null
    }

    /** Whether the picker can be opened at its albums (setLaunchTab). */
    private val hasAlbums: Boolean by lazy {
        available && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 23
    }

    private val available: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 15
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        if (call.method == "available") {
            result.success(available)
            return
        }
        if (call.method == "hasAlbums") {
            result.success(hasAlbums)
            return
        }
        val activity = activity
        if (!available || activity == null) {
            result.error("unavailable", "no photo picker here", null)
            return
        }
        try {
            val id = call.argument<Int>("id") ?: throw IllegalArgumentException("no id")
            if (call.method == "open") {
                (host as? PhotoPanelHost)?.close()
                val made = PhotoPanelHost(activity, id, { lifecycle?.aWindowIsFocused() }) { method, arguments ->
                    channel.invokeMethod(method, arguments + ("id" to id))
                }
                host = made
                made.open(
                    call.pixels("x"), call.pixels("y"), call.pixels("width"), call.pixels("height"),
                    call.argument<Boolean>("dark") ?: false,
                    call.argument<Number>("accent")?.toInt() ?: 0,
                    call.argument<Int>("max") ?: 1,
                )
                result.success(null)
                return
            }
            // A call for one closed already is let go.
            val open = (host as? PhotoPanelHost)?.takeIf { it.id == id }
            when (call.method) {
                "place" -> open?.place(
                    call.pixels("x"), call.pixels("y"), call.pixels("width"), call.pixels("height"),
                    call.argument<Boolean>("visible") ?: true,
                )
                "expanded" -> open?.setExpanded(call.argument<Boolean>("value") ?: false)
                "albums" -> open?.setAlbums(call.argument<Boolean>("value") ?: false)
                "deselect" -> open?.deselect(call.argument<String>("uri") ?: throw IllegalArgumentException("no uri"))
                "close" -> if (open != null) {
                    open.close()
                    host = null
                }
                else -> {
                    result.notImplemented()
                    return
                }
            }
            result.success(null)
        } catch (e: Exception) {
            result.error("photo_panel", e.toString(), null)
        }
    }

    private fun MethodCall.pixels(name: String): Int = argument<Number>(name)?.toInt() ?: 0
}
