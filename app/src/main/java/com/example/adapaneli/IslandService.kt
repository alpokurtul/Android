package com.example.adapaneli

import android.animation.ValueAnimator
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ekranın üstünde, durum çubuğunun ortasında duran "ada".
 * Dokununca genişleyip saat, tarih ve pil bilgisini gösterir.
 */
class IslandService : Service() {

    private var showing = false
    private var expanded = false

    private lateinit var windowManager: WindowManager
    private lateinit var island: LinearLayout
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var pillBackground: GradientDrawable
    private lateinit var timeText: TextView
    private lateinit var detailText: TextView

    private var animator: ValueAnimator? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateTexts()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // İzin sonradan kaldırılmış olabilir; o durumda addView çökertir.
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!showing) showIsland()
        // Sistem servisi öldürürse yeniden başlatsın.
        return START_STICKY
    }

    private fun showIsland() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        pillBackground = GradientDrawable().apply {
            setColor(Color.BLACK)
            cornerRadius = dp(COLLAPSED_H) / 2f
        }

        timeText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTypeface(Typeface.DEFAULT_BOLD)
            textSize = 15f
            gravity = Gravity.CENTER
        }

        detailText = TextView(this).apply {
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        island = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = pillBackground
            addView(timeText)
            addView(detailText)
            setOnClickListener { toggle() }
        }

        params = WindowManager.LayoutParams(
            dp(COLLAPSED_W),
            dp(COLLAPSED_H),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topOffset()
        }

        try {
            windowManager.addView(island, params)
            showing = true
        } catch (e: RuntimeException) {
            stopSelf()
            return
        }

        updateTexts()
        handler.post(ticker)
    }

    private fun toggle() {
        expanded = !expanded
        animator?.cancel()

        val fromW = params.width
        val fromH = params.height
        val toW = dp(if (expanded) EXPANDED_W else COLLAPSED_W)
        val toH = dp(if (expanded) EXPANDED_H else COLLAPSED_H)

        if (expanded) updateTexts()
        detailText.visibility = if (expanded) View.VISIBLE else View.GONE

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                params.width = fromW + ((toW - fromW) * f).toInt()
                params.height = fromH + ((toH - fromH) * f).toInt()
                pillBackground.cornerRadius = params.height / 2f
                windowManager.updateViewLayout(island, params)
            }
            start()
        }
    }

    private fun updateTexts() {
        if (!showing) return
        val now = Date()
        timeText.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val date = SimpleDateFormat("d MMMM EEEE", TR_LOCALE).format(now)
        detailText.text = "$date · Pil ${batteryText()}"
    }

    private fun batteryText(): String {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return "--"
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return "--"

        val state = status.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = state == BatteryManager.BATTERY_STATUS_CHARGING ||
            state == BatteryManager.BATTERY_STATUS_FULL
        val suffix = if (charging) " şarjda" else ""
        return "${level * 100 / scale}%$suffix"
    }

    /** Durum çubuğu yüksekliğine göre paneli ortalar. */
    private fun topOffset(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
        return maxOf(dp(2), (bar - dp(COLLAPSED_H)) / 2)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        animator?.cancel()
        if (showing) {
            runCatching { windowManager.removeView(island) }
            showing = false
        }
        super.onDestroy()
    }

    companion object {
        private const val COLLAPSED_W = 120
        private const val COLLAPSED_H = 36
        private const val EXPANDED_W = 300
        private const val EXPANDED_H = 84
        private const val ANIM_MS = 260L
        private const val TICK_MS = 30_000L
        private val TR_LOCALE: Locale = Locale.forLanguageTag("tr-TR")
    }
}
