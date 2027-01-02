package com.trulysuite.truly_find_ring

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date

/**
 * The lost phone's page over the lock screen while it rings (mockup D,
 * approved 2026-11-09): the app's name, "Finding this phone", what rang it
 * and when, the time left, a big Stop ringing, and a word for whoever
 * found it. Laid out in code, after truly_alarms' AlarmActivity; it closes
 * itself when the ring ends however it ends.
 */
class FindRingActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var left: TextView
    private val ended: (String, String) -> Unit = { _, _ -> main.post { finish() } }

    // The whole screen flashes white and navy while it rings, at full
    // brightness (the user asked, 2026-11-10: "flash the screen ... when
    // ringing"), so a phone face up in a dark room is seen too.
    private val navy = Color.rgb(13, 27, 42)
    private lateinit var page: LinearLayout
    private lateinit var stopButton: Button
    private val words = mutableListOf<TextView>()
    private var lit = false
    private val flash = object : Runnable {
        override fun run() {
            lit = !lit
            page.setBackgroundColor(if (lit) Color.WHITE else navy)
            for (w in words) w.setTextColor(if (lit) navy else Color.WHITE)
            stopButton.setTextColor(if (lit) Color.WHITE else navy)
            (stopButton.background as? GradientDrawable)?.setColor(if (lit) navy else Color.WHITE)
            main.postDelayed(this, 500)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val remaining = ((FindRingService.endsAt - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
            left.text = "Stops by itself in %d:%02d".format(remaining / 60, remaining % 60)
            main.postDelayed(this, 500)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun text(value: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        words += this
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1f }

        val ring = FindRingService.current
        if (ring == null) {
            finish()
            return
        }
        val startedAt = System.currentTimeMillis() -
            (SystemClock.elapsedRealtime() - (FindRingService.endsAt - ring.seconds * 1000L))
        val white = Color.WHITE
        val soft = Color.argb(200, 255, 255, 255)
        val app = applicationInfo.loadLabel(packageManager).toString().uppercase()

        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(navy)
            setPadding(dp(28), dp(48), dp(28), dp(36))
        }
        page.addView(text(app, 13f, soft, bold = true).apply { letterSpacing = 0.15f })
        page.addView(text("Finding this phone", 30f, white, bold = true).apply { setPadding(0, dp(18), 0, dp(10)) })
        val when_ = DateFormat.getTimeFormat(this).format(Date(startedAt))
        page.addView(
            text(
                if (ring.test) "Testing the ring, $when_" else "Rung by its owner from ${ring.fromWords()}, $when_",
                16f,
                soft,
            ),
        )
        left = text("", 15f, soft).apply { setPadding(0, dp(6), 0, dp(40)) }
        page.addView(left)
        val stop = Button(this).also { stopButton = it }.apply {
            text = "Stop ringing"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.rgb(13, 27, 42))
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = dp(32).toFloat()
                setColor(white)
            }
            setOnClickListener { FindRingService.stop(this@FindRingActivity, FindRing.BY_PHONE) }
        }
        page.addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)))
        if (!ring.test) {
            page.addView(
                text("Not your phone? Its owner is looking for it and can see where it is.", 14f, soft)
                    .apply { setPadding(0, dp(28), 0, 0) },
            )
        }
        setContentView(page)
        FindRingService.onEnded.add(ended)
        main.post(tick)
        main.post(flash)
    }

    override fun onResume() {
        super.onResume()
        if (FindRingService.current == null) finish()
    }

    override fun onDestroy() {
        FindRingService.onEnded.remove(ended)
        main.removeCallbacks(tick)
        main.removeCallbacks(flash)
        super.onDestroy()
    }
}
