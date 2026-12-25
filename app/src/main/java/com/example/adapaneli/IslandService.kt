package com.example.adapaneli

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ekranın üstündeki adayı yönetir: pencere, geçiş animasyonu, fener,
 * zamanlayıcı, şarj olayı ve saat. Çizim IslandView'da.
 */
class IslandService : Service(), IslandView.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private var showing = false
    private var lowRam = false

    private lateinit var wm: WindowManager
    private lateinit var view: IslandView
    private lateinit var lp: WindowManager.LayoutParams

    private var transition: ValueAnimator? = null
    private var ocean: ValueAnimator? = null
    private var ripple: ValueAnimator? = null

    private var cameraManager: CameraManager? = null
    private var torchId: String? = null
    private var torchOn = false

    // Zamanlayıcı: bitiş zamanı elapsedRealtime cinsinden, 0 ise çalışmıyor
    private var timerEndAt = 0L

    private val clockTick = object : Runnable {
        override fun run() {
            refreshClock()
            handler.postDelayed(this, CLOCK_MS)
        }
    }

    private val timerTick = Runnable { onTimerTick() }

    private val autoCollapse = Runnable {
        if (!timerRunning()) transitionTo(IslandView.MODE_COLLAPSED)
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_POWER_CONNECTED) {
                readBattery()
                showEvent(getString(R.string.event_charging), "%${view.batteryPercent}")
            }
        }
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) {
                torchOn = enabled
                view.torchOn = enabled
                view.invalidate()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // İzin sonradan kaldırılmış olabilir; addView o durumda çöker.
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!showing) showIsland()
        return START_STICKY
    }

    private fun showIsland() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        lowRam = (getSystemService(ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice

        val screenW = resources.displayMetrics.widthPixels.toFloat()
        view = IslandView(this)
        view.listener = this
        view.lowRam = lowRam
        view.expandedW = min(dp(360f), screenW - dp(24f))

        lp = WindowManager.LayoutParams(
            view.widthFor(IslandView.MODE_COLLAPSED).roundToInt(),
            view.heightFor(IslandView.MODE_COLLAPSED).roundToInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = topOffset()

        try {
            wm.addView(view, lp)
        } catch (e: RuntimeException) {
            stopSelf()
            return
        }
        showing = true

        readBattery()
        refreshClock()
        handler.postDelayed(clockTick, CLOCK_MS)
        registerReceiver(powerReceiver, IntentFilter(Intent.ACTION_POWER_CONNECTED))
        setupTorch()
    }

    // --- Geçiş ---

    private fun transitionTo(target: Int) {
        if (!showing) return
        transition?.cancel()

        val fromW = lp.width.toFloat()
        val fromH = lp.height.toFloat()
        val toW = view.widthFor(target)
        val toH = view.heightFor(target)

        // Ekranda o an görünen içerik hangisiyse onu "eski" say.
        if (view.progress >= 0.5f) view.fromMode = view.toMode
        view.toMode = target
        view.progress = 0f

        playRipple()
        startOcean()

        val expand = target == IslandView.MODE_EXPANDED
        transition = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expand) 640L else 420L
            interpolator = if (expand) OvershootInterpolator(0.9f) else DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                view.progress = t.coerceIn(0f, 1f)
                lp.width = (fromW + (toW - fromW) * t).roundToInt()
                lp.height = (fromH + (toH - fromH) * t).roundToInt()
                wm.updateViewLayout(view, lp)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    view.fromMode = view.toMode
                    view.progress = 1f
                    if (view.toMode == IslandView.MODE_COLLAPSED) stopOcean()
                    view.invalidate()
                }
            })
            start()
        }
        scheduleAutoCollapse()
    }

    private fun playRipple() {
        ripple?.cancel()
        ripple = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = RIPPLE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                view.rippleStrength = a.animatedValue as Float
                view.invalidate()
            }
            start()
        }
    }

    private fun startOcean() {
        if (lowRam || ocean != null) return
        ocean = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = OCEAN_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                view.phase = a.animatedValue as Float
                view.invalidate()
            }
            start()
        }
    }

    private fun stopOcean() {
        ocean?.cancel()
        ocean = null
    }

    private fun scheduleAutoCollapse() {
        handler.removeCallbacks(autoCollapse)
        val mode = view.toMode
        if (mode == IslandView.MODE_COLLAPSED) return
        handler.postDelayed(
            autoCollapse,
            if (mode == IslandView.MODE_EVENT) EVENT_MS else AUTO_COLLAPSE_MS
        )
    }

    // --- Olaylar ---

    private fun showEvent(title: String, value: String) {
        if (!showing) return
        view.eventTitle = title
        view.eventValue = value
        if (view.toMode != IslandView.MODE_EVENT) {
            transitionTo(IslandView.MODE_EVENT)
        } else {
            view.invalidate()
            scheduleAutoCollapse()
        }
    }

    // --- Dokunmalar (IslandView.Listener) ---

    override fun onPillTap() {
        if (view.toMode == IslandView.MODE_EXPANDED) {
            transitionTo(IslandView.MODE_COLLAPSED)
        } else {
            transitionTo(IslandView.MODE_EXPANDED)
        }
    }

    override fun onTorchTap() {
        toggleTorch()
        scheduleAutoCollapse()
    }

    override fun onTimerTap() {
        if (timerRunning()) stopTimer() else startTimer()
        scheduleAutoCollapse()
    }

    // --- Zamanlayıcı ---

    private fun timerRunning(): Boolean = timerEndAt > 0L

    private fun startTimer() {
        timerEndAt = SystemClock.elapsedRealtime() + TIMER_MS
        view.timerActive = true
        view.timerFraction = 0f
        view.timerLabel = formatLeft(TIMER_MS)
        handler.removeCallbacks(timerTick)
        handler.post(timerTick)
        view.invalidate()
    }

    private fun stopTimer() {
        timerEndAt = 0L
        view.timerActive = false
        handler.removeCallbacks(timerTick)
        view.invalidate()
    }

    private fun onTimerTick() {
        if (!timerRunning()) return
        val left = timerEndAt - SystemClock.elapsedRealtime()
        if (left <= 0L) {
            stopTimer()
            buzz()
            showEvent(getString(R.string.event_done), formatLeft(TIMER_MS))
            return
        }
        view.timerFraction = (1f - left.toFloat() / TIMER_MS).coerceIn(0f, 1f)
        view.timerLabel = formatLeft(left)
        view.invalidate()
        handler.postDelayed(timerTick, TIMER_TICK_MS)
    }

    private fun formatLeft(ms: Long): String {
        val s = (ms + 999L) / 1000L
        return "%d:%02d".format(s / 60L, s % 60L)
    }

    private fun buzz() {
        runCatching {
            getSystemService(Vibrator::class.java)?.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0L, 180L, 120L, 180L), -1)
            )
        }
    }

    // --- Fener ---

    private fun setupTorch() {
        runCatching {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            cameraManager = cm
            torchId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            cm.registerTorchCallback(torchCallback, handler)
        }
    }

    private fun toggleTorch() {
        val cm = cameraManager ?: return
        val id = torchId ?: return
        // Kamera başka bir uygulamada kullanılıyorsa hata verir; sessizce geçiyoruz.
        runCatching { cm.setTorchMode(id, !torchOn) }
    }

    // --- Saat, pil, şarj ---

    private fun refreshClock() {
        if (!showing) return
        val now = Date()
        view.timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        view.dateText = SimpleDateFormat("d MMMM EEEE", TR_LOCALE).format(now)
        readBattery()
        view.invalidate()
    }

    private fun readBattery() {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val state = status.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (level >= 0 && scale > 0) view.batteryPercent = level * 100 / scale
        view.charging = state == BatteryManager.BATTERY_STATUS_CHARGING ||
            state == BatteryManager.BATTERY_STATUS_FULL
    }

    // --- Yardımcılar ---

    /** Durum çubuğunun ortasına denk gelecek şekilde üst boşluk. */
    private fun topOffset(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (id > 0) resources.getDimensionPixelSize(id) else dp(24f).roundToInt()
        val collapsed = view.heightFor(IslandView.MODE_COLLAPSED)
        return maxOf(dp(2f), (bar - collapsed) / 2f).roundToInt()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        transition?.cancel()
        ocean?.cancel()
        ripple?.cancel()
        transition = null
        ocean = null
        ripple = null

        runCatching { unregisterReceiver(powerReceiver) }

        val cm = cameraManager
        val id = torchId
        if (cm != null) {
            if (torchOn && id != null) runCatching { cm.setTorchMode(id, false) }
            runCatching { cm.unregisterTorchCallback(torchCallback) }
        }

        if (showing) {
            runCatching { wm.removeView(view) }
            showing = false
        }
        super.onDestroy()
    }

    companion object {
        private const val CLOCK_MS = 15_000L
        private const val TIMER_MS = 5L * 60L * 1000L
        private const val TIMER_TICK_MS = 250L
        private const val AUTO_COLLAPSE_MS = 8_000L
        private const val EVENT_MS = 3_500L
        private const val OCEAN_MS = 2_400L
        private const val RIPPLE_MS = 1_100L
        private val TR_LOCALE: Locale = Locale.forLanguageTag("tr-TR")
    }
}
