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
import android.view.animation.AccelerateInterpolator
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
 * Ekranın üstündeki adayı yönetir: pencere, geçiş animasyonu, fener, zamanlayıcı,
 * şarj olayı, müzik kontrolü ve sürükleyerek kapatma. Çizim IslandView'da.
 *
 * Kapatılan ada pencereden çıkarılır ama servis çalışmaya devam eder. Müzik değişince,
 * şarj takılınca, zamanlayıcı bitince ya da göz temasında ada yeniden gelir.
 */
class IslandService : Service(), IslandView.Listener {

    private val handler = Handler(Looper.getMainLooper())

    private var attached = false   // pencere ekranda mı
    private var lowRam = false
    private var restY = 0          // dinlenme konumu (üst boşluk)

    private lateinit var wm: WindowManager
    private lateinit var view: IslandView
    private lateinit var lp: WindowManager.LayoutParams

    private var transition: ValueAnimator? = null
    private var ocean: ValueAnimator? = null
    private var ripple: ValueAnimator? = null
    private var snap: ValueAnimator? = null
    private var dismissAnim: ValueAnimator? = null
    private var widthAnim: ValueAnimator? = null

    private var cameraManager: CameraManager? = null
    private var torchId: String? = null
    private var torchOn = false

    // Zamanlayıcı: bitiş zamanı elapsedRealtime cinsinden, 0 ise çalışmıyor
    private var timerEndAt = 0L

    // Son gösterilen parça; değişince "Şimdi çalıyor" olayı çıkar
    private var lastTrackKey: String? = null

    private val clockTick = object : Runnable {
        override fun run() {
            refreshClock()
            handler.postDelayed(this, CLOCK_MS)
        }
    }

    private val timerTick = Runnable { onTimerTick() }

    private val autoCollapse = Runnable {
        // Zamanlayıcı çalışırken genişletilmiş ada açık kalır.
        val keepOpen = view.toMode == IslandView.MODE_EXPANDED && timerRunning()
        if (!keepOpen) transitionTo(IslandView.MODE_COLLAPSED)
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_POWER_CONNECTED) {
                val pct = readBattery()
                val value = if (pct >= 0) "%$pct" else ""
                showEvent(getString(R.string.event_charging), value, pct.coerceAtLeast(0) / 100f)
            }
        }
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) {
                torchOn = enabled
                if (::view.isInitialized) {
                    view.torchOn = enabled
                    view.invalidate()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registerReceiver(powerReceiver, IntentFilter(Intent.ACTION_POWER_CONNECTED))
        setupTorch()
        MusicHub.onChange = { onMusicChanged() }
        lastTrackKey = MusicHub.snapshot?.let { trackKey(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // İzin sonradan kaldırılmış olabilir; addView o durumda çöker.
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        attachView()
        if (intent?.action == ACTION_GAZE_SHOW) showExpanded()
        return START_STICKY
    }

    // --- Pencere ---

    /** View'ı bir kez kurar. Pencere sonradan kaldırılıp yeniden eklenebilir. */
    private fun ensureView() {
        if (::view.isInitialized) return
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        lowRam = (getSystemService(ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice

        val screenW = resources.displayMetrics.widthPixels.toFloat()
        view = IslandView(this)
        view.listener = this
        view.lowRam = lowRam
        view.expandedW = min(dp(360f), screenW - dp(24f))

        restY = topOffset()
        lp = WindowManager.LayoutParams(
            view.widthFor(IslandView.MODE_COLLAPSED).roundToInt(),
            view.heightFor(IslandView.MODE_COLLAPSED).roundToInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = restY
    }

    /** Adayı ekrana koyar. Zaten ekrandaysa, kapanma animasyonunu iptal edip hemen geri alır. */
    private fun attachView() {
        ensureView()
        if (attached) {
            if (dismissAnim?.isRunning == true) {
                dismissAnim?.cancel()
                dismissAnim = null
                lp.y = restY
                applyLayout()
            }
            return
        }

        view.fromMode = IslandView.MODE_COLLAPSED
        view.toMode = IslandView.MODE_COLLAPSED
        view.progress = 1f
        view.rippleStrength = 0f
        lp.width = view.widthFor(IslandView.MODE_COLLAPSED).roundToInt()
        lp.height = view.heightFor(IslandView.MODE_COLLAPSED).roundToInt()
        lp.y = restY

        try {
            wm.addView(view, lp)
        } catch (e: RuntimeException) {
            stopSelf()
            return
        }
        attached = true

        readBattery()
        refreshClock()
        handler.removeCallbacks(clockTick)
        handler.postDelayed(clockTick, CLOCK_MS)
        view.music = MusicHub.snapshot
        refreshPhase()
        view.invalidate()
    }

    /** Adayı pencereden çıkarır. Zamanlayıcı ve müzik takibi sürer. */
    private fun detachView() {
        if (!attached) return
        attached = false
        dismissAnim = null
        transition?.cancel()
        transition = null
        widthAnim?.cancel()
        widthAnim = null
        snap?.cancel()
        snap = null
        ripple?.cancel()
        ripple = null
        stopOcean()
        handler.removeCallbacks(autoCollapse)
        handler.removeCallbacks(clockTick)
        runCatching { wm.removeView(view) }
    }

    private fun applyLayout() {
        if (!attached) return
        runCatching { wm.updateViewLayout(view, lp) }
    }

    /**
     * Kapalı adanın genişliğini zamanlayıcı açılınca ya da kapanınca yumuşakça değiştirir.
     * Bir geçiş sürüyorsa dokunmaz: geçiş bitince genişlik zaten doğru değere eşitlenir.
     */
    private fun syncCollapsedWidth() {
        if (!attached || view.toMode != IslandView.MODE_COLLAPSED || view.progress < 1f) return
        val from = lp.width
        val to = view.widthFor(IslandView.MODE_COLLAPSED).roundToInt()
        if (from == to) return
        widthAnim?.cancel()
        widthAnim = ValueAnimator.ofInt(from, to).apply {
            duration = WIDTH_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                lp.width = a.animatedValue as Int
                applyLayout()
            }
            start()
        }
    }

    // --- Sürükleyerek kapatma ---

    override fun onDragMove(offset: Float) {
        if (!attached) return
        snap?.cancel()
        lp.y = restY + offset.roundToInt()
        applyLayout()
    }

    override fun onDragEnd(offset: Float, velocityY: Float) {
        if (!attached) return
        // Yukarı yeterince çekildiyse ya da hızlı yukarı savrulduysa kapat.
        if (offset < -dp(40f) || velocityY < -dp(700f)) {
            dismissIsland()
        } else {
            snapBack(offset)
        }
    }

    private fun dismissIsland() {
        if (!attached) return
        transition?.cancel()
        snap?.cancel()
        handler.removeCallbacks(autoCollapse)
        val endY = -(lp.height + dp(32f).roundToInt())
        dismissAnim?.cancel()
        dismissAnim = ValueAnimator.ofInt(lp.y, endY).apply {
            duration = DISMISS_MS
            interpolator = AccelerateInterpolator()
            addUpdateListener { a ->
                lp.y = a.animatedValue as Int
                applyLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    detachView()
                }
            })
            start()
        }
    }

    private fun snapBack(from: Float) {
        snap?.cancel()
        snap = ValueAnimator.ofFloat(from, 0f).apply {
            duration = SNAP_MS
            interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { a ->
                lp.y = restY + (a.animatedValue as Float).roundToInt()
                applyLayout()
            }
            start()
        }
    }

    // --- Geçiş ---

    private fun transitionTo(target: Int) {
        if (!attached) return
        transition?.cancel()
        widthAnim?.cancel()
        widthAnim = null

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
                applyLayout()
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
                    // Geçiş sırasında zamanlayıcı açılıp kapandıysa boyut burada düzelir.
                    lp.width = view.widthFor(view.toMode).roundToInt()
                    lp.height = view.heightFor(view.toMode).roundToInt()
                    applyLayout()
                    refreshPhase()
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

    /** Dalga fazını sürdürür. Genişletilmiş adada ya da müzik çalarken açık kalır. */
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

    private fun refreshPhase() {
        val needed = attached &&
            (view.toMode == IslandView.MODE_EXPANDED || MusicHub.snapshot?.playing == true)
        if (needed) startOcean() else stopOcean()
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

    /**
     * Adayı açar (gerekirse ekrana koyar) ve kısa bir olay gösterir.
     * level: olayın okyanus seviyesi (şarjda pil oranı, diğerlerinde 0).
     */
    private fun showEvent(title: String, value: String, level: Float = 0f) {
        attachView()
        view.eventTitle = title
        view.eventValue = value
        view.eventLevel = level
        if (view.toMode != IslandView.MODE_EVENT) {
            transitionTo(IslandView.MODE_EVENT)
        } else {
            view.invalidate()
            scheduleAutoCollapse()
        }
    }

    private fun showExpanded() {
        attachView()
        if (view.toMode != IslandView.MODE_EXPANDED) {
            transitionTo(IslandView.MODE_EXPANDED)
        } else {
            scheduleAutoCollapse()
        }
    }

    // --- Müzik ---

    private fun trackKey(s: MusicHub.Snapshot): String = "${s.title}|${s.artist}"

    private fun onMusicChanged() {
        val s = MusicHub.snapshot
        if (::view.isInitialized) view.music = s

        val key = s?.let { trackKey(it) }
        val newTrack = key != null && key != lastTrackKey
        lastTrackKey = key

        // Yeni parça başladıysa ada kısaca "Şimdi çalıyor" der. Genişletilmiş paneli bölmez.
        if (newTrack && s != null && s.playing &&
            (!attached || view.toMode != IslandView.MODE_EXPANDED)
        ) {
            showEvent(getString(R.string.event_now_playing), s.title)
        }

        if (attached) {
            refreshPhase()
            view.invalidate()
        }
    }

    override fun onPrevTap() {
        MusicHub.previous()
        scheduleAutoCollapse()
    }

    override fun onRewindTap() {
        MusicHub.seekBy(-REWIND_MS)
        scheduleAutoCollapse()
    }

    override fun onPlayPauseTap() {
        MusicHub.playPause()
        scheduleAutoCollapse()
    }

    override fun onForwardTap() {
        MusicHub.seekBy(REWIND_MS)
        scheduleAutoCollapse()
    }

    override fun onNextTap() {
        MusicHub.next()
        scheduleAutoCollapse()
    }

    override fun onSeekFraction(fraction: Float) {
        MusicHub.seekFraction(fraction)
        scheduleAutoCollapse()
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
        syncCollapsedWidth()
        view.invalidate()
    }

    private fun stopTimer() {
        timerEndAt = 0L
        view.timerActive = false
        handler.removeCallbacks(timerTick)
        syncCollapsedWidth()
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
        if (!::view.isInitialized) return
        val now = Date()
        view.timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        view.dateText = SimpleDateFormat("d MMMM EEEE", TR_LOCALE).format(now)
        readBattery()
        view.invalidate()
    }

    /** Pil yüzdesini okur, görünümü günceller ve yüzdeyi döndürür (bilinmiyorsa -1). */
    private fun readBattery(): Int {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val state = status.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val isCharging = state == BatteryManager.BATTERY_STATUS_CHARGING ||
            state == BatteryManager.BATTERY_STATUS_FULL
        if (::view.isInitialized) {
            if (pct >= 0) view.batteryPercent = pct
            view.charging = isCharging
        }
        return pct
    }

    // --- Yardımcılar ---

    /** Durum çubuğunun ortasının biraz yukarısına denk gelecek şekilde üst boşluk (en az 0). */
    private fun topOffset(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (id > 0) resources.getDimensionPixelSize(id) else dp(24f).roundToInt()
        val collapsed = view.heightFor(IslandView.MODE_COLLAPSED)
        return maxOf(0f, (bar - collapsed) / 2f - dp(3f)).roundToInt()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDestroy() {
        MusicHub.onChange = null
        handler.removeCallbacksAndMessages(null)
        transition?.cancel()
        widthAnim?.cancel()
        ocean?.cancel()
        ripple?.cancel()
        snap?.cancel()
        dismissAnim?.cancel()
        transition = null
        widthAnim = null
        ocean = null
        ripple = null
        snap = null
        dismissAnim = null

        runCatching { unregisterReceiver(powerReceiver) }

        val cm = cameraManager
        val id = torchId
        if (cm != null) {
            if (torchOn && id != null) runCatching { cm.setTorchMode(id, false) }
            runCatching { cm.unregisterTorchCallback(torchCallback) }
        }

        if (attached) {
            runCatching { wm.removeView(view) }
            attached = false
        }
        super.onDestroy()
    }

    companion object {
        /** GazeService bu eylemle paneli genişletir. */
        const val ACTION_GAZE_SHOW = "com.example.adapaneli.GAZE_SHOW"

        private const val CLOCK_MS = 15_000L
        private const val TIMER_MS = 5L * 60L * 1000L
        private const val TIMER_TICK_MS = 250L
        private const val AUTO_COLLAPSE_MS = 8_000L
        private const val EVENT_MS = 3_500L
        private const val OCEAN_MS = 2_400L
        private const val RIPPLE_MS = 1_100L
        private const val SNAP_MS = 360L
        private const val DISMISS_MS = 240L
        private const val WIDTH_MS = 260L
        private const val REWIND_MS = 10_000L
        private val TR_LOCALE: Locale = Locale.forLanguageTag("tr-TR")
    }
}
