package org.unifiedhub.truly_arcore

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.Image
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors

/**
 * One ARCore session on a GL thread of its own (2026-12-16).
 *
 * The picture: ARCore writes each camera frame into an external OES
 * texture of OUR EGL context (Session.setCameraTextureName); this thread
 * draws that texture, through ARCore's own texture coordinates for the
 * phone's natural orientation (setDisplayGeometry(ROTATION_0, ...),
 * transformCoordinates2d), as one full-window quad onto an EGL window
 * surface made on the Flutter SurfaceProducer's Surface, and swaps: the
 * Dart side shows it with a Texture widget. Session.update() is BLOCKING,
 * so the loop runs at the camera's rate.
 *
 * The pose: each frame's Camera.getDisplayOrientedPose() (axes the phone's
 * own in its natural orientation, since the display geometry is
 * ROTATION_0) in ARCore's world, sent to Dart with the tracking state and
 * both intrinsics.
 *
 * A frame (grab): the next tracked frame's CPU image (YUV_420_888, in the
 * sensor's orientation) copied as NV21, then on another thread made a JPEG
 * by YuvImage with an EXIF orientation that turns it upright for the
 * phone's natural orientation (the sensor's orientation, as a Camera2
 * photo), with that frame's pose and the CPU image's intrinsics.
 */
internal class ArCameraSession(
    private val context: Context,
    private val producer: TextureRegistry.SurfaceProducer,
    private val main: Handler,
    private val onEvent: (Map<String, Any?>) -> Unit,
) {
    private val thread = HandlerThread("truly_arcore").apply { start() }
    private val gl = Handler(thread.looper)
    private val encoder = Executors.newSingleThreadExecutor()

    private var session: Session? = null
    private var running = false
    private var closed = false

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowFor: Surface? = null

    private var program = 0
    private var positionAttr = 0
    private var uvAttr = 0
    private var samplerUniform = 0
    private var cameraTexture = 0

    /** A full-window quad (triangle strip) in GL's device coordinates. */
    private val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val quadBuffer: FloatBuffer = floatBuffer(8).apply { put(quad); position(0) }
    private val uvs = FloatArray(8)
    private val uvBuffer: FloatBuffer = floatBuffer(8)
    private var uvsReady = false

    /** The picture as shown: the phone's natural orientation. */
    private var shownWidth = 0
    private var shownHeight = 0
    private var sensorOrientation = 90

    private var pendingGrab: MethodChannel.Result? = null

    fun open(done: (Map<String, Any?>?, Pair<String, String>?) -> Unit) {
        gl.post {
            try {
                val s = Session(context)
                session = s
                val filter = CameraConfigFilter(s)
                filter.setFacingDirection(CameraConfig.FacingDirection.BACK)
                // 30 a second first (tracking needs it: the biggest CPU
                // image first left ARCore losing its place again and again,
                // "Finding its way…", 2026-12-16), then the biggest CPU
                // image (the frames stitched), then the biggest preview.
                val best = s.getSupportedCameraConfigs(filter).maxWithOrNull(
                    compareBy<CameraConfig>(
                        { if (it.fpsRange.upper >= 30) 1 else 0 },
                        { it.imageSize.width.toLong() * it.imageSize.height },
                        { it.textureSize.width.toLong() * it.textureSize.height },
                    )
                )
                if (best != null) s.setCameraConfig(best)
                val config = Config(s)
                // FIXED, ARCore's default: autofocus hunting throws its
                // tracking off (the same day).
                config.setFocusMode(Config.FocusMode.FIXED)
                config.setPlaneFindingMode(Config.PlaneFindingMode.DISABLED)
                config.setLightEstimationMode(Config.LightEstimationMode.DISABLED)
                config.setUpdateMode(Config.UpdateMode.BLOCKING)
                config.setFlashMode(Config.FlashMode.OFF)
                s.configure(config)

                val chosen = s.cameraConfig
                sensorOrientation = orientationOf(chosen.cameraId)
                val texture = chosen.textureSize
                if (sensorOrientation % 180 == 90) {
                    shownWidth = texture.height
                    shownHeight = texture.width
                } else {
                    shownWidth = texture.width
                    shownHeight = texture.height
                }
                producer.setSize(shownWidth, shownHeight)

                setUpEgl()
                s.setCameraTextureName(cameraTexture)
                s.setDisplayGeometry(Surface.ROTATION_0, shownWidth, shownHeight)
                s.resume()
                running = true
                gl.post(frameLoop)
                val image = chosen.imageSize
                val info = mapOf<String, Any?>(
                    "textureId" to producer.id(),
                    "width" to shownWidth,
                    "height" to shownHeight,
                    "imageWidth" to image.width,
                    "imageHeight" to image.height,
                    "sensorOrientation" to sensorOrientation,
                )
                main.post { done(info, null) }
            } catch (e: Throwable) {
                Log.w(TAG, "could not open ARCore", e)
                val why = when (e) {
                    is UnavailableArcoreNotInstalledException,
                    is UnavailableApkTooOldException -> "not_installed"
                    is UnavailableSdkTooOldException,
                    is UnavailableDeviceNotCompatibleException -> "unsupported"
                    is SecurityException -> "no_camera_permission"
                    is CameraNotAvailableException -> "camera_busy"
                    else -> "failed"
                }
                main.post { done(null, Pair(why, e.toString())) }
            }
        }
    }

    fun pause() {
        gl.post {
            running = false
            answerGrab(null)
            try {
                session?.pause()
            } catch (e: Throwable) {
                Log.w(TAG, "pause", e)
            }
        }
    }

    fun resume() {
        gl.post {
            val s = session ?: return@post
            if (running || closed) return@post
            try {
                s.resume()
                running = true
                gl.post(frameLoop)
            } catch (e: Throwable) {
                Log.w(TAG, "resume", e)
                sendProblem(if (e is CameraNotAvailableException) "CAMERA_UNAVAILABLE" else "BAD_STATE")
            }
        }
    }

    fun close() {
        gl.post {
            if (closed) return@post
            closed = true
            running = false
            answerGrab(null)
            try {
                session?.close()
            } catch (e: Throwable) {
                Log.w(TAG, "close", e)
            }
            session = null
            tearDownEgl()
            main.post { producer.release() }
            encoder.shutdown()
            thread.quitSafely()
        }
    }

    fun torch(on: Boolean, done: (Boolean) -> Unit) {
        gl.post {
            val s = session
            val ok = if (s == null) {
                false
            } else {
                try {
                    val config = s.config
                    config.setFlashMode(if (on) Config.FlashMode.TORCH else Config.FlashMode.OFF)
                    s.configure(config)
                    true
                } catch (e: Throwable) {
                    Log.w(TAG, "torch", e)
                    false
                }
            }
            main.post { done(ok) }
        }
    }

    fun grab(result: MethodChannel.Result) {
        gl.post {
            if (pendingGrab != null || !running) {
                main.post { result.success(null) }
            } else {
                pendingGrab = result
            }
        }
    }

    private fun answerGrab(value: Map<String, Any?>?) {
        val r = pendingGrab ?: return
        pendingGrab = null
        main.post { r.success(value) }
    }

    // ------------------------------------------------------------ the loop

    private val frameLoop = object : Runnable {
        override fun run() {
            if (!running || closed) return
            val s = session ?: return
            try {
                step(s)
            } catch (e: CameraNotAvailableException) {
                Log.w(TAG, "camera gone", e)
                running = false
                answerGrab(null)
                sendProblem("CAMERA_UNAVAILABLE")
                return
            } catch (e: Throwable) {
                Log.w(TAG, "frame", e)
            }
            if (running && !closed) gl.post(this)
        }
    }

    private fun step(s: Session) {
        val surface: Surface? = try {
            producer.surface
        } catch (e: Throwable) {
            null
        }
        val drawing = surface != null && surface.isValid && makeWindowCurrent(surface)
        if (!drawing) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)
        }
        val frame = s.update()
        if (frame.timestamp == 0L) return
        if (drawing) draw(frame)
        val camera = frame.camera
        val state = camera.trackingState
        val tracking = state == TrackingState.TRACKING
        val pose = camera.displayOrientedPose
        val event = HashMap<String, Any?>()
        event["tracking"] = tracking
        event["state"] = state.name
        val reason = camera.trackingFailureReason
        event["reason"] = if (reason == TrackingFailureReason.NONE) null else reason.name
        event["q"] = doubleArrayOf(
            pose.qx().toDouble(), pose.qy().toDouble(), pose.qz().toDouble(), pose.qw().toDouble()
        )
        event["p"] = doubleArrayOf(pose.tx().toDouble(), pose.ty().toDouble(), pose.tz().toDouble())
        event["image"] = intrinsicsOf(camera.imageIntrinsics)
        event["texture"] = intrinsicsOf(camera.textureIntrinsics)
        event["t"] = frame.timestamp
        main.post { onEvent(event) }

        if (pendingGrab != null) {
            if (!tracking) {
                answerGrab(null)
            } else {
                grabFrom(frame, event)
            }
        }
    }

    private fun intrinsicsOf(i: com.google.ar.core.CameraIntrinsics): DoubleArray {
        val f = i.focalLength
        val d = i.imageDimensions
        return doubleArrayOf(f[0].toDouble(), f[1].toDouble(), d[0].toDouble(), d[1].toDouble())
    }

    private fun grabFrom(frame: Frame, event: Map<String, Any?>) {
        val image: Image = try {
            frame.acquireCameraImage()
        } catch (e: NotYetAvailableException) {
            return // the next frame
        }
        val w = image.width
        val h = image.height
        val nv21 = try {
            toNv21(image)
        } finally {
            image.close()
        }
        val r = pendingGrab ?: return
        pendingGrab = null
        val orientation = sensorOrientation
        encoder.execute {
            val jpeg = try {
                jpegOf(nv21, w, h, orientation)
            } catch (e: Throwable) {
                Log.w(TAG, "jpeg", e)
                null
            }
            main.post {
                if (jpeg == null) {
                    r.success(null)
                } else {
                    r.success(
                        mapOf(
                            "jpeg" to jpeg,
                            "width" to w,
                            "height" to h,
                            "tracking" to true,
                            "state" to event["state"],
                            "q" to event["q"],
                            "p" to event["p"],
                            "image" to event["image"],
                            "texture" to event["texture"],
                            "t" to event["t"],
                        )
                    )
                }
            }
        }
    }

    private fun sendProblem(reason: String) {
        val event = mapOf<String, Any?>("tracking" to false, "state" to "STOPPED", "reason" to reason)
        main.post { onEvent(event) }
    }

    // ----------------------------------------------------------------- GL

    private fun setUpEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "eglChooseConfig"
        }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            display, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)) { "eglMakeCurrent" }

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        cameraTexture = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        program = linkProgram(VERTEX, FRAGMENT)
        positionAttr = GLES20.glGetAttribLocation(program, "a_Position")
        uvAttr = GLES20.glGetAttribLocation(program, "a_TexCoord")
        samplerUniform = GLES20.glGetUniformLocation(program, "s_Camera")
    }

    /** An EGL window surface on [surface] made current, made again when Flutter's surface changed. */
    private fun makeWindowCurrent(surface: Surface): Boolean {
        if (window != EGL14.EGL_NO_SURFACE && surface !== windowFor) dropWindow()
        if (window == EGL14.EGL_NO_SURFACE) {
            val made = try {
                EGL14.eglCreateWindowSurface(display, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
            } catch (e: Throwable) {
                Log.w(TAG, "window surface", e)
                null
            }
            if (made == null || made == EGL14.EGL_NO_SURFACE) return false
            window = made
            windowFor = surface
        }
        if (!EGL14.eglMakeCurrent(display, window, window, eglContext)) {
            dropWindow()
            return false
        }
        return true
    }

    private fun dropWindow() {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        window = EGL14.EGL_NO_SURFACE
        windowFor = null
    }

    private fun draw(frame: Frame) {
        if (!uvsReady || frame.hasDisplayGeometryChanged()) {
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad,
                Coordinates2d.TEXTURE_NORMALIZED, uvs,
            )
            uvBuffer.position(0)
            uvBuffer.put(uvs)
            uvBuffer.position(0)
            uvsReady = true
        }
        GLES20.glViewport(0, 0, shownWidth, shownHeight)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1i(samplerUniform, 0)
        quadBuffer.position(0)
        GLES20.glVertexAttribPointer(positionAttr, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
        GLES20.glEnableVertexAttribArray(positionAttr)
        GLES20.glVertexAttribPointer(uvAttr, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)
        GLES20.glEnableVertexAttribArray(uvAttr)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionAttr)
        GLES20.glDisableVertexAttribArray(uvAttr)
        if (!EGL14.eglSwapBuffers(display, window)) {
            // Flutter's surface went (the app hidden): made again next time.
            dropWindow()
        }
    }

    private fun tearDownEgl() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        try {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)
            if (program != 0) GLES20.glDeleteProgram(program)
            if (cameraTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(cameraTexture), 0)
        } catch (e: Throwable) {
            Log.w(TAG, "gl cleanup", e)
        }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
        EGL14.eglTerminate(display)
        window = EGL14.EGL_NO_SURFACE
        pbuffer = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }

    private fun linkProgram(vertex: String, fragment: String): Int {
        fun shader(type: Int, source: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, source)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    // ------------------------------------------------------------ helpers

    private fun orientationOf(cameraId: String): Int = try {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        manager.getCameraCharacteristics(cameraId).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    } catch (e: Throwable) {
        90
    }

    companion object {
        private const val TAG = "TrulyArCore"

        private const val VERTEX = """
            attribute vec4 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() {
                gl_Position = a_Position;
                v_TexCoord = a_TexCoord;
            }
        """

        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v_TexCoord;
            uniform samplerExternalOES s_Camera;
            void main() {
                gl_FragColor = texture2D(s_Camera, v_TexCoord);
            }
        """

        private fun floatBuffer(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        /** A YUV_420_888 image as NV21 (Y, then V U interleaved). */
        fun toNv21(image: Image): ByteArray {
            val w = image.width
            val h = image.height
            val cw = w / 2
            val ch = h / 2
            val out = ByteArray(w * h + 2 * cw * ch)
            val yPlane = image.planes[0]
            val yBuf = yPlane.buffer.duplicate()
            var pos = 0
            if (yPlane.pixelStride == 1) {
                for (row in 0 until h) {
                    yBuf.position(row * yPlane.rowStride)
                    yBuf.get(out, pos, w)
                    pos += w
                }
            } else {
                for (row in 0 until h) {
                    val base = row * yPlane.rowStride
                    for (col in 0 until w) out[pos++] = yBuf.get(base + col * yPlane.pixelStride)
                }
            }
            val u = image.planes[1]
            val v = image.planes[2]
            val uBuf = u.buffer
            val vBuf = v.buffer
            for (row in 0 until ch) {
                val ur = row * u.rowStride
                val vr = row * v.rowStride
                for (col in 0 until cw) {
                    out[pos++] = vBuf.get(vr + col * v.pixelStride)
                    out[pos++] = uBuf.get(ur + col * u.pixelStride)
                }
            }
            return out
        }

        /**
         * NV21 as a JPEG, with an EXIF orientation that turns it upright for
         * the phone's natural orientation (the back camera's sensor
         * orientation, clockwise), as a Camera2 photo carries; Flutter's
         * decoder (the stitcher's) applies it.
         */
        fun jpegOf(nv21: ByteArray, w: Int, h: Int, sensorDegrees: Int): ByteArray {
            val stream = ByteArrayOutputStream()
            YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 92, stream)
            val jpeg = stream.toByteArray()
            val orientation = when (((sensorDegrees % 360) + 360) % 360) {
                90 -> 6
                180 -> 3
                270 -> 8
                else -> 1
            }
            return if (orientation == 1) jpeg else withExifOrientation(jpeg, orientation)
        }

        /** [jpeg] with an APP1 Exif segment of one tag, Orientation, right after its SOI. */
        private fun withExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
            if (jpeg.size < 2) return jpeg
            val tiff = intArrayOf(
                0x4D, 0x4D, 0x00, 0x2A, // "MM", 42: big-endian TIFF
                0x00, 0x00, 0x00, 0x08, // the first IFD right after
                0x00, 0x01, // one entry
                0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, // Orientation, SHORT, 1
                0x00, orientation, 0x00, 0x00, // its value
                0x00, 0x00, 0x00, 0x00, // no next IFD
            )
            val exif = intArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
            val length = 2 + exif.size + tiff.size
            val segment = ByteArray(2 + length)
            segment[0] = 0xFF.toByte()
            segment[1] = 0xE1.toByte()
            segment[2] = (length shr 8).toByte()
            segment[3] = (length and 0xFF).toByte()
            var i = 4
            for (b in exif) segment[i++] = b.toByte()
            for (b in tiff) segment[i++] = b.toByte()
            val out = ByteArray(jpeg.size + segment.size)
            out[0] = jpeg[0]
            out[1] = jpeg[1]
            System.arraycopy(segment, 0, out, 2, segment.size)
            System.arraycopy(jpeg, 2, out, 2 + segment.size, jpeg.size - 2)
            return out
        }
    }
}
