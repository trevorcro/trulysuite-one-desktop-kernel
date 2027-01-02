package org.unifiedhub.truly_share_copy

import android.content.ClipboardManager
import android.content.Context
import android.webkit.MimeTypeMap
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream

/**
 * The clipboard's picture read back for pasting into a chat (the user
 * asked, 2026-11-02): Flutter's own Clipboard reads words only.
 *
 * Channel "truly_share_copy", method "clipboardImage" answers
 * {bytes, mime, name} for a picture on the clipboard (any app's, Copy ·
 * Truly's included), or null when there is none (words, nothing, or one
 * over 50 MB).
 */
class TrulyShareCopyPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private var channel: MethodChannel? = null
    private var context: Context? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "truly_share_copy").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        context = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "clipboardImage" -> {
                val ctx = context ?: return result.success(null)
                // Read off the main thread: a picture can be large.
                Thread {
                    val picture = try {
                        clipboardImage(ctx)
                    } catch (e: Exception) {
                        null
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        result.success(picture)
                    }
                }.start()
            }
            else -> result.notImplemented()
        }
    }

    private fun clipboardImage(ctx: Context): Map<String, Any>? {
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return null
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i).uri ?: continue
            val mime = ctx.contentResolver.getType(uri) ?: continue
            if (!mime.startsWith("image/")) continue
            val out = ByteArrayOutputStream()
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_BYTES) return null
                }
            } ?: continue
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"
            return mapOf(
                "bytes" to out.toByteArray(),
                "mime" to mime,
                "name" to "pasted-${System.currentTimeMillis()}.$ext",
            )
        }
        return null
    }

    private companion object {
        const val MAX_BYTES = 50 * 1024 * 1024
    }
}
