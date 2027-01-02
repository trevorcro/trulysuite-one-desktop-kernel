package com.trulysuite.truly_phone_calendar

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The phone's own calendar, read only (the user asked, 2026-12-25). Nothing
 * read here leaves the phone.
 *
 * trulysuite/phone_calendar:
 *   access             -> "granted" or "denied" (truly_permissions asks)
 *   ask                -> whether it is granted now
 *   read {from, to}    -> [{id, title, start, end, allDay, utcDays, place,
 *                         calendar}], each showing of a repeat apart; none
 *                         while not allowed
 *   open {id, start, end} -> the event opened in the calendar app
 */
class TrulyPhoneCalendarPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private var context: Context? = null
    private var channel: MethodChannel? = null
    private var reader: ExecutorService? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onAttachedToEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        context = engine.applicationContext
        reader = Executors.newSingleThreadExecutor()
        channel = MethodChannel(engine.binaryMessenger, "trulysuite/phone_calendar").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onDetachedFromEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        reader?.shutdown()
        reader = null
        context = null
    }

    private fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val context = context ?: return result.success(null)
        when (call.method) {
            "access" -> result.success(if (allowed(context)) "granted" else "denied")
            "ask" -> result.success(allowed(context))
            "read" -> {
                val from = call.argument<Number>("from")?.toLong() ?: 0L
                val to = call.argument<Number>("to")?.toLong() ?: 0L
                val reader = reader
                if (!allowed(context) || to <= from || reader == null) {
                    return result.success(emptyList<Any>())
                }
                // A year of events is too much for the main thread.
                reader.execute {
                    try {
                        val list = read(context, from, to)
                        main.post { result.success(list) }
                    } catch (e: Exception) {
                        main.post { result.error("read", e.message, null) }
                    }
                }
            }
            "open" -> result.success(
                open(
                    context,
                    call.argument<String>("id")?.toLongOrNull(),
                    call.argument<Number>("start")?.toLong() ?: 0L,
                    call.argument<Number>("end")?.toLong() ?: 0L,
                ),
            )
            else -> result.notImplemented()
        }
    }

    private fun read(context: Context, from: Long, to: Long): List<Map<String, Any?>> {
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val columns = arrayOf(
            Instances.EVENT_ID,
            Instances.TITLE,
            Instances.BEGIN,
            Instances.END,
            Instances.ALL_DAY,
            Instances.EVENT_LOCATION,
            Instances.CALENDAR_DISPLAY_NAME,
            Instances.STATUS,
            Instances.SELF_ATTENDEE_STATUS,
        )
        val out = ArrayList<Map<String, Any?>>()
        context.contentResolver.query(
            uri, columns, "${Instances.VISIBLE} = 1", null, "${Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext() && out.size < MOST) {
                if (!c.isNull(7) && c.getInt(7) == Instances.STATUS_CANCELED) continue
                if (c.getInt(8) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                out.add(
                    mapOf(
                        "id" to c.getLong(0).toString(),
                        "title" to c.getString(1),
                        "start" to c.getLong(2),
                        "end" to c.getLong(3),
                        "allDay" to (c.getInt(4) == 1),
                        "utcDays" to true,
                        "place" to c.getString(5),
                        "calendar" to c.getString(6),
                    ),
                )
            }
        }
        return out
    }

    private fun open(context: Context, id: Long?, start: Long, end: Long): Boolean {
        if (id == null) return false
        val intent = Intent(Intent.ACTION_VIEW)
            .setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    companion object {
        /** The most showings read at once. */
        private const val MOST = 5000
    }
}
