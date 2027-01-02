package com.apparence.camerawesome.cameraX

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.apparence.camerawesome.CamerawesomePlugin
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * TRULY PATCH (2026-12-31, PATCHED.md): the live picture, as Flutter drew it,
 * written as a JPEG (`CameraScreenshot`).
 */
object PreviewScreenshot {
    /**
     * [rgba]: [width] x [height], upright on a phone held upright. Cut to
     * [ratio] (long side to short), turned [turn] degrees clockwise, then
     * mirrored with [flip]. False when it is no picture.
     */
    fun save(
        rgba: ByteArray, width: Int, height: Int, ratio: Double, turn: Int, flip: Boolean, file: File
    ): Boolean {
        if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return false
        return try {
            val whole = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            whole.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
            // Nothing drawn there: the camera had no picture yet.
            if (Color.alpha(whole.getPixel(width / 2, height / 2)) == 0) return false
            val w = min(width, (height / ratio).roundToInt())
            val h = min(height, (width * ratio).roundToInt())
            val matrix = Matrix().apply {
                postRotate(turn.toFloat())
                if (flip) postScale(-1f, 1f)
            }
            val picture = Bitmap.createBitmap(
                whole, (width - w) / 2, (height - h) / 2, w, h, matrix, true
            )
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { out ->
                if (!picture.compress(Bitmap.CompressFormat.JPEG, 92, out)) return false
            }
            val taken = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_DATETIME, taken)
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, taken)
                setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, taken)
                saveAttributes()
            }
            true
        } catch (e: Throwable) {
            Log.e(CamerawesomePlugin.TAG, "camera screenshot", e)
            false
        }
    }
}
