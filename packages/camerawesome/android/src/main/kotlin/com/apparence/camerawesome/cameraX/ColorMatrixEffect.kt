package com.apparence.camerawesome.cameraX

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * Truly Suite patch (2026-10-17): the Camera's Colors baked into the video as
 * it records. camerawesome only tinted the preview in Flutter, and CameraX
 * writes the camera's own frames to the file, so a video came out with no
 * colours. This is a CameraEffect on VIDEO_CAPTURE alone: each frame is drawn
 * through [matrix] on the GPU before the encoder gets it. The preview keeps
 * its Flutter tint (an effect on it too would colour it twice).
 *
 * [matrix] is Flutter's ColorFilter.matrix (4 x 5, row-major, offsets 0..255),
 * the one [CameraAwesomeX.setFilter] receives; null or identity draws the
 * frame as it is. It is read every frame, so a change shows at once.
 */
class ColorMatrixEffect private constructor(
    executor: Executor,
    processor: Processor,
) : CameraEffect(VIDEO_CAPTURE, executor, processor, { e ->
    Log.e(TAG, "colour effect: $e")
}) {
    companion object {
        private const val TAG = "ColorMatrixEffect"

        /** The colours every frame gets; set by setFilter. */
        @Volatile
        var matrix: List<Double>? = null

        private var shared: ColorMatrixEffect? = null

        /** One effect for the plugin's life: CameraX keeps its outputs across a rebind. */
        fun get(): ColorMatrixEffect {
            shared?.let { return it }
            val thread = HandlerThread("TrulyColorEffect").apply { start() }
            val handler = Handler(thread.looper)
            val executor = Executor { handler.post(it) }
            return ColorMatrixEffect(executor, Processor(handler)).also { shared = it }
        }
    }

    /** Draws the camera's frames through the matrix onto each output (the encoder's surface). */
    private class Processor(private val handler: Handler) : SurfaceProcessor {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var config: EGLConfig? = null
        private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var texture = 0
        private var input: SurfaceTexture? = null
        private val outputs = mutableMapOf<SurfaceOutput, EGLSurface>()
        private val texMatrix = FloatArray(16)
        private val outMatrix = FloatArray(16)

        private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        private fun setUp() {
            if (display != EGL14.EGL_NO_DISPLAY) return
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                // The encoder's surface needs a recordable config.
                EGLExt.EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)
            config = configs[0]
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            pbuffer = EGL14.eglCreatePbufferSurface(
                display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            program = link(VERTEX, FRAGMENT)
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texture = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        override fun onInputSurface(request: SurfaceRequest) {
            setUp()
            input?.release()
            val st = SurfaceTexture(texture)
            st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val surface = Surface(st)
            input = st
            st.setOnFrameAvailableListener({ draw(it) }, handler)
            request.provideSurface(surface, { handler.post(it) }) {
                surface.release()
                st.release()
                if (input === st) input = null
            }
        }

        override fun onOutputSurface(output: SurfaceOutput) {
            setUp()
            val surface = output.getSurface({ handler.post(it) }) {
                outputs.remove(output)?.let { EGL14.eglDestroySurface(display, it) }
                output.close()
            }
            outputs[output] = EGL14.eglCreateWindowSurface(
                display, config, surface, intArrayOf(EGL14.EGL_NONE), 0,
            )
        }

        private fun draw(st: SurfaceTexture) {
            if (st !== input) return
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val m = matrix
            for ((output, egl) in outputs) {
                EGL14.eglMakeCurrent(display, egl, egl, context)
                output.updateTransformMatrix(outMatrix, texMatrix)
                val size = output.size
                GLES20.glViewport(0, 0, size.width, size.height)
                GLES20.glUseProgram(program)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "tex"), 0)
                GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "texMatrix"), 1, false, outMatrix, 0)
                GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(program, "colour"), 1, false, colour(m), 0)
                GLES20.glUniform3fv(GLES20.glGetUniformLocation(program, "offset"), 1, offset(m), 0)
                val pos = GLES20.glGetAttribLocation(program, "position")
                GLES20.glEnableVertexAttribArray(pos)
                GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                EGLExt.eglPresentationTimeANDROID(display, egl, st.timestamp)
                EGL14.eglSwapBuffers(display, egl)
            }
        }

        /** The 3 x 3 part, column-major for GL. */
        private fun colour(m: List<Double>?): FloatArray {
            if (m == null || m.size < 20) return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
            return floatArrayOf(
                m[0].toFloat(), m[5].toFloat(), m[10].toFloat(),
                m[1].toFloat(), m[6].toFloat(), m[11].toFloat(),
                m[2].toFloat(), m[7].toFloat(), m[12].toFloat(),
            )
        }

        /** The offsets, from 0..255 to 0..1. */
        private fun offset(m: List<Double>?): FloatArray {
            if (m == null || m.size < 20) return floatArrayOf(0f, 0f, 0f)
            return floatArrayOf((m[4] / 255).toFloat(), (m[9] / 255).toFloat(), (m[14] / 255).toFloat())
        }

        private fun link(vertex: String, fragment: String): Int {
            fun shader(type: Int, code: String): Int = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, code)
                GLES20.glCompileShader(it)
            }
            return GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, vertex))
                GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
                GLES20.glLinkProgram(it)
            }
        }

        companion object {
            const val VERTEX = """
                attribute vec2 position;
                uniform mat4 texMatrix;
                varying vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    uv = (texMatrix * vec4(position * 0.5 + 0.5, 0.0, 1.0)).xy;
                }
            """
            const val FRAGMENT = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES tex;
                uniform mat3 colour;
                uniform vec3 offset;
                varying vec2 uv;
                void main() {
                    vec3 c = texture2D(tex, uv).rgb;
                    gl_FragColor = vec4(clamp(colour * c + offset, 0.0, 1.0), 1.0);
                }
            """
        }
    }
}
