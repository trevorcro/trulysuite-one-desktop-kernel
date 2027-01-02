package org.unifiedhub.truly_share_copy

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File

/**
 * Our own FileProvider, a subclass so the merged manifest never mixes it
 * up with an app's own FileProvider entry. Authority
 * "<applicationId>.trulysharecopy", the folder in
 * res/xml/truly_share_copy_paths.xml.
 */
class TrulyShareCopyProvider : FileProvider()

/**
 * "Copy · Truly" in Android's Share menu (the user asked, 2026-11-02:
 * Samsung's Share menu has no way to copy a screenshot). A picture shared
 * to it is kept in our cache and put on the clipboard as a content:// link
 * from [TrulyShareCopyProvider] (the app it is pasted into is granted
 * read access by the clipboard); words go on as words. Several pictures:
 * the first. Then a small "Copied by Truly" card shows for a moment over
 * whatever was on screen, and it is gone. No permission.
 */
class CopyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val said = try {
            copy(intent)
        } catch (e: Exception) {
            "Could not copy that"
        }
        // Shared through the app's Copy shortcut (the share sheet's top row,
        // 2026-11-03): Android ranks it higher the more it is used.
        intent?.getStringExtra(androidx.core.content.pm.ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
            ?.let {
                try {
                    androidx.core.content.pm.ShortcutManagerCompat.reportShortcutUsed(this, it)
                } catch (e: Exception) {
                    // Only ranking: the copy goes on regardless.
                }
            }
        setContentView(R.layout.truly_share_copy_done)
        findViewById<TextView>(R.id.truly_share_copy_text).text = said
        // A tap anywhere closes it at once.
        findViewById<android.view.View>(R.id.truly_share_copy_root)
            .setOnClickListener { finish() }
        // Android 13 and later say "Copied" themselves too: ours is short.
        val showFor = if (Build.VERSION.SDK_INT >= 33) 900L else 1500L
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, showFor)
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    /** Puts what [intent] shares on the clipboard; answers what to say. */
    private fun copy(intent: Intent?): String {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val pictures = sharedUris(intent)
        if (pictures.isNotEmpty()) {
            val uri = keep(pictures.first(), intent?.type)
            clipboard.setPrimaryClip(ClipData.newUri(contentResolver, "Image", uri))
            return if (pictures.size > 1) {
                "Copied the first of ${pictures.size} by Truly"
            } else {
                "Copied by Truly"
            }
        }
        val words = intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)
        if (!words.isNullOrEmpty()) {
            clipboard.setPrimaryClip(ClipData.newPlainText("Text", words))
            return "Copied by Truly"
        }
        return "Nothing to copy"
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val one = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(one)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val many = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                many?.toList() ?: emptyList()
            }
            else -> emptyList()
        }
    }

    /**
     * [shared] copied into our cache's truly_share_copy folder (the last
     * few kept, older ones dropped) and answered as our own content link:
     * the sharing app's link may stop working once its share is over.
     */
    private fun keep(shared: Uri, sharedType: String?): Uri {
        val dir = File(cacheDir, "truly_share_copy").apply { mkdirs() }
        dir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(4)
            ?.forEach { it.delete() }
        val mime = contentResolver.getType(shared)
            ?: sharedType?.takeIf { !it.endsWith("/*") }
            ?: "image/png"
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"
        val file = File(dir, "copied-${System.currentTimeMillis()}.$ext")
        contentResolver.openInputStream(shared).use { input ->
            requireNotNull(input) { "unreadable" }
            file.outputStream().use { input.copyTo(it) }
        }
        return FileProvider.getUriForFile(this, "$packageName.trulysharecopy", file)
    }
}
