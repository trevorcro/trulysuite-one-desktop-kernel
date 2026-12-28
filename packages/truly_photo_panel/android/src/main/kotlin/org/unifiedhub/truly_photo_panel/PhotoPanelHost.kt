package org.unifiedhub.truly_photo_panel

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.photopicker.EmbeddedPhotoPickerFeatureInfo
import android.widget.photopicker.EmbeddedPhotoPickerProviderFactory
import android.widget.photopicker.EmbeddedPhotoPickerSession
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import androidx.photopicker.embedded.EmbeddedPhotoPickerView
import androidx.photopicker.embedded.ExperimentalPhotoPickerApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/** One picker: its view over the page, and its session. Main thread only. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@RequiresExtension(extension = Build.VERSION_CODES.UPSIDE_DOWN_CAKE, version = 15)
@OptIn(ExperimentalPhotoPickerApi::class)
internal class PhotoPanelHost(
    private val activity: Activity,
    val id: Int,
    private val tell: (String, Map<String, Any?>) -> Unit,
) : EmbeddedPhotoPickerView.EmbeddedPhotoPickerStateChangeListener {
    // The picker's view lays its child out at its own left and top, so it
    // must stand at 0,0 of something that moves.
    private val frame = Frame(activity) { scrolled() }
    private val picker = EmbeddedPhotoPickerView(activity)
    private var session: EmbeddedPhotoPickerSession? = null
    private var visible = true
    private var closed = false

    /** Nearly full screen, as the app says. */
    private var big = false

    /** Swiped up while small: scrolls where it is from then on. */
    private var scrolling = false

    /** A failure or an open session: only then may the view go (its opening
     *  is posted, and throws in a view taken away before it ran). */
    private var settled = false

    /** What a photo is called and weighs, read off the main thread, in order. */
    private val details: ExecutorService = Executors.newSingleThreadExecutor()

    fun open(x: Int, y: Int, width: Int, height: Int, dark: Boolean, accent: Int, max: Int) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        picker.addEmbeddedPhotoPickerStateChangeListener(this)
        frame.addView(picker, FrameLayout.LayoutParams(MATCH, MATCH))
        content.addView(frame, FrameLayout.LayoutParams(width, height))
        place(x, y, width, height, true)
        // After the first layout: the session is opened at the view's size.
        frame.post {
            if (closed) {
                remove()
                return@post
            }
            try {
                val info = EmbeddedPhotoPickerFeatureInfo.Builder()
                    .setMimeTypes(listOf("image/*", "video/*"))
                    .setMaxSelectionLimit(min(max, MediaStore.getPickImagesMaxLimit()))
                    .setOrderedSelection(true)
                    .setAccentColor(Color.pack(accent))
                    .setThemeNightMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    .build()
                picker.setProvider(EmbeddedPhotoPickerProviderFactory.create(activity))
                picker.setEmbeddedPhotoPickerFeatureInfo(info)
            } catch (e: Exception) {
                onSessionError(e)
            }
        }
    }

    fun place(x: Int, y: Int, width: Int, height: Int, show: Boolean) {
        if (closed) return
        val params = frame.layoutParams
        if (width > 0 && height > 0 && (params.width != width || params.height != height)) {
            params.width = width
            params.height = height
            frame.layoutParams = params
        }
        // Hidden is off the screen: the picker's surface is above the window
        // and does not follow its parent's visibility.
        frame.translationX = if (show) x.toFloat() else AWAY
        frame.translationY = y.toFloat()
        if (show != visible) {
            visible = show
            if (show) settle()
            session?.notifyVisibilityChanged(show)
        }
    }

    fun setExpanded(value: Boolean) {
        big = value
        settle()
    }

    /** Small again: the photos alone, from the newest. */
    private fun settle() {
        scrolling = false
        tellPicker()
    }

    /**
     * Told it is small, the picker shows the photos alone, no search or
     * tabs (the user, 2026-12-28: "Make the small photo picker look like
     * this one"), but does not scroll: it hands swipes back to the app. The
     * first one up tells it that it is big, its place unchanged, so it
     * scrolls; it must never go full screen by itself (the user, the same
     * day).
     */
    private fun tellPicker() {
        session?.notifyPhotoPickerExpanded(big || scrolling)
    }

    private fun scrolled() {
        if (big || scrolling || closed) return
        scrolling = true
        tellPicker()
    }

    fun deselect(uri: String) {
        session?.requestRevokeUriPermission(listOf(Uri.parse(uri)))
    }

    fun close() {
        if (closed) return
        frame.translationX = AWAY
        closed = true
        details.shutdown()
        if (settled) remove()
        // Else once it has opened or failed.
    }

    /** Taking the view out of the window closes its session. */
    private fun remove() {
        (frame.parent as? ViewGroup)?.removeView(frame)
    }

    override fun onSessionOpened(newSession: EmbeddedPhotoPickerSession) {
        settled = true
        session = newSession
        if (closed) {
            remove()
            return
        }
        if (!visible) newSession.notifyVisibilityChanged(false)
        tellPicker()
        tell("opened", emptyMap())
    }

    override fun onSessionError(throwable: Throwable) {
        Log.w(TAG, "the photo picker failed", throwable)
        settled = true
        session = null
        val wasClosed = closed
        closed = true
        details.shutdown()
        remove()
        if (!wasClosed) tell("failed", mapOf("why" to throwable.toString()))
    }

    override fun onUriPermissionGranted(uris: List<Uri>) {
        if (closed) return
        val resolver = activity.applicationContext.contentResolver
        for (uri in uris) details.execute {
            var name = ""
            var size = 0L
            var mime: String? = null
            try {
                mime = resolver.getType(uri)
                val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                resolver.query(uri, columns, null, null, null)?.use {
                    if (it.moveToFirst()) {
                        name = it.getString(0) ?: ""
                        size = it.getLong(1)
                    }
                }
            } catch (e: Exception) {
                // Let go again meanwhile, or no columns: Dart reads the file.
                Log.w(TAG, "no details of a photo", e)
            }
            tellOnMain("granted", mapOf("uri" to uri.toString(), "name" to name, "mime" to mime, "size" to size))
        }
    }

    override fun onUriPermissionRevoked(uris: List<Uri>) {
        if (closed) return
        // Through the same queue, so never before its own "granted".
        for (uri in uris) details.execute { tellOnMain("revoked", mapOf("uri" to uri.toString())) }
    }

    private fun tellOnMain(method: String, arguments: Map<String, Any?>) {
        activity.runOnUiThread { if (!closed) tell(method, arguments) }
    }

    override fun onSelectionComplete() {
        if (!closed) tell("done", emptyMap())
    }

    /** Gets the swipes the small picker hands back, and keeps every touch
     *  from the page under it. */
    private class Frame(context: Context, private val onSwipedUp: () -> Unit) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var from = Float.NaN

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> from = event.rawY
                // Handed over part way, a swipe may come without its start.
                MotionEvent.ACTION_MOVE ->
                    if (from.isNaN()) {
                        from = event.rawY
                    } else if (from - event.rawY > slop) {
                        onSwipedUp()
                    }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> from = Float.NaN
            }
            return true
        }
    }

    private companion object {
        const val TAG = "TrulyPhotoPanel"
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val AWAY = 20000f
    }
}
