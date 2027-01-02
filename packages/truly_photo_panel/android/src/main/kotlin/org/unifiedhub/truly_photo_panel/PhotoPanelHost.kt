package org.unifiedhub.truly_photo_panel

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ext.SdkExtensions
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
    /** Tells Flutter the app has the focus. */
    private val inFront: () -> Unit,
    private val tell: (String, Map<String, Any?>) -> Unit,
) : EmbeddedPhotoPickerView.EmbeddedPhotoPickerStateChangeListener {
    // The picker's view lays its child out at its own left and top, so it
    // must stand at 0,0 of something that moves.
    private val frame = Frame(activity, { scrolled() }, { keepInFront() })
    private var picker = EmbeddedPhotoPickerView(activity)
    private var session: EmbeddedPhotoPickerSession? = null
    private var visible = true
    private var closed = false

    /** Nearly full screen, as the app says. */
    private var big = false

    /** Swiped up while small, where it cannot scroll otherwise. */
    private var scrolling = false

    /** Small, it scrolls the photos alone (newer Android). */
    private var scrollsSmall = false

    /** The albums asked for, and whether the picker open now began there. */
    private var albums = false
    private var openedAtAlbums = false

    /** What the picker is made with again when it changes to the albums or
     *  back: it can only be told where to begin as it opens. */
    private var dark = false
    private var accent = 0
    private var max = 1

    /** Ticked now, in order: ticked again in the next picker. */
    private val ticked = LinkedHashSet<Uri>()

    /** A failure or an open session: only then may the view go (its opening
     *  is posted, and throws in a view taken away before it ran). */
    private var settled = false

    /** What a photo is called and weighs, read off the main thread, in order. */
    private val details: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * The picker is a window of its own to Android and takes the focus from
     * the app's, tapped or as the app comes back to the screen. Flutter then
     * calls the app inactive, never resumed, and Truly One's chat, stopped
     * with the app away, did not start again: a call rang only once the
     * photos were closed (the user, 2026-12-28). It is part of the page, so
     * the app has the focus while it stands there.
     */
    private fun keepInFront() {
        // After the activity has told Flutter its own.
        frame.post { if (!closed && visible) inFront() }
    }

    private val comesBack = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(resumed: Activity) {
            if (resumed === activity) keepInFront()
        }

        override fun onActivityCreated(created: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(started: Activity) = Unit
        override fun onActivityPaused(paused: Activity) = Unit
        override fun onActivityStopped(stopped: Activity) = Unit
        override fun onActivitySaveInstanceState(saved: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(destroyed: Activity) = Unit
    }

    fun open(x: Int, y: Int, width: Int, height: Int, dark: Boolean, accent: Int, max: Int) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        this.dark = dark
        this.accent = accent
        this.max = max
        content.addView(frame, FrameLayout.LayoutParams(width, height))
        activity.application.registerActivityLifecycleCallbacks(comesBack)
        place(x, y, width, height, true)
        show()
    }

    /** [picker] into the frame, opened at the photos or the albums. */
    private fun show() {
        openedAtAlbums = albums
        settled = false
        picker.addEmbeddedPhotoPickerStateChangeListener(this)
        frame.addView(picker, FrameLayout.LayoutParams(MATCH, MATCH))
        // After the first layout: the session is opened at the view's size.
        frame.post {
            if (closed) {
                remove()
                return@post
            }
            try {
                val builder = EmbeddedPhotoPickerFeatureInfo.Builder()
                    .setMimeTypes(listOf("image/*", "video/*"))
                    .setMaxSelectionLimit(min(max, MediaStore.getPickImagesMaxLimit()))
                    .setOrderedSelection(true)
                    .setAccentColor(Color.pack(accent))
                    .setThemeNightMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                if (ticked.isNotEmpty()) builder.setPreSelectedUris(ticked.toList())
                scrollsSmall = builder.ask(23, "setCollapsedModeScrollingEnabled", true)
                if (openedAtAlbums) {
                    builder.ask(23, "setLaunchTab", TAB_ALBUMS)
                    builder.ask(21, "setPickerLaunchedInExpandedState", true)
                }
                picker.setProvider(EmbeddedPhotoPickerProviderFactory.create(activity))
                picker.setEmbeddedPhotoPickerFeatureInfo(builder.build())
            } catch (e: Exception) {
                onSessionError(e)
            }
        }
    }

    /**
     * A setting newer than the SDK this is compiled with (37.0 has none of
     * them), by its name; false where the phone's own picker is older than
     * [extension] or refuses it: the picker then opens without it.
     */
    private fun EmbeddedPhotoPickerFeatureInfo.Builder.ask(extension: Int, name: String, value: Any): Boolean {
        if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) < extension) return false
        return try {
            val type = if (value is Boolean) Boolean::class.javaPrimitiveType else Int::class.javaPrimitiveType
            javaClass.getMethod(name, type).invoke(this, value)
            true
        } catch (e: Exception) {
            Log.w(TAG, "no $name here", e)
            false
        }
    }

    /** The albums (Google Photos' Collections) where the panel stands, or
     *  the photos again; what is ticked stays ticked. */
    fun setAlbums(value: Boolean) {
        if (closed || albums == value) return
        albums = value
        scrolling = false
        if (settled) change()
        // Else once it has opened.
    }

    /** The other picker in this one's place, if it began elsewhere. */
    private fun change() {
        if (closed || albums == openedAtAlbums) return
        val old = picker
        old.removeEmbeddedPhotoPickerStateChangeListener(this)
        session = null
        // Out of the window: its session ends.
        frame.removeView(old)
        picker = EmbeddedPhotoPickerView(activity)
        show()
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
     * this one") and scrolls them there (SDK extension 23, the user, the same
     * day: "make the 2 rows of thumbnails scrollable without expanding to
     * search photos and collections screen"). An older one does not scroll
     * so: it hands swipes back to the app, and the first one up tells it that
     * it is big, its place unchanged. It must never go full screen by itself
     * (the user). The albums show only in a picker told it is big.
     */
    private fun tellPicker() {
        session?.notifyPhotoPickerExpanded(big || scrolling || albums)
    }

    private fun scrolled() {
        if (big || scrolling || scrollsSmall || albums || closed) return
        scrolling = true
        tellPicker()
    }

    fun deselect(uri: String) {
        val gone = Uri.parse(uri)
        ticked.remove(gone)
        session?.requestRevokeUriPermission(listOf(gone))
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
        activity.application.unregisterActivityLifecycleCallbacks(comesBack)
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
        // Asked for while this one was opening. Not from inside its own call.
        if (albums != openedAtAlbums) frame.post { if (settled) change() }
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
        // One ticked before the picker changed may be told again.
        for (uri in uris.filter { ticked.add(it) }) details.execute {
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
        ticked.removeAll(uris.toSet())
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
    private class Frame(
        context: Context,
        private val onSwipedUp: () -> Unit,
        private val onFocusLost: () -> Unit,
    ) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var from = Float.NaN

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) onFocusLost()
        }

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

        /** EmbeddedPhotoPickerFeatureInfo.TAB_ALBUMS. */
        const val TAB_ALBUMS = 0
    }
}
