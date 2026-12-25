package com.example.adapaneli

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Adanın çizimi ve dokunmaları. Boyut ve animasyon durumunu IslandService yönetir,
 * bu sınıf verilen durumu çizer.
 *
 * Üç görünüm var: kapalı (saat), olay (şarj, süre doldu) ve genişletilmiş (panel).
 * Genişletilmiş halde alttan dalgalı bir okyanus yükselir. Zamanlayıcı çalışırken
 * su seviyesi süreyle birlikte tamamen dolana kadar yükselir.
 */
class IslandView(context: Context) : View(context) {

    interface Listener {
        fun onPillTap()
        fun onTorchTap()
        fun onTimerTap()
    }

    companion object {
        const val MODE_COLLAPSED = 0
        const val MODE_EVENT = 1
        const val MODE_EXPANDED = 2

        private const val HIT_NONE = 0
        private const val HIT_PILL = 1
        private const val HIT_TORCH = 2
        private const val HIT_TIMER = 3

        // Genişletilmiş adada su yüzeyinin alttan oranı, zamanlayıcı yokken.
        private const val EXPANDED_BASE_LEVEL = 0.34f
    }

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    var listener: Listener? = null

    // Geçiş durumu (IslandService günceller)
    var fromMode = MODE_COLLAPSED
    var toMode = MODE_COLLAPSED
    var progress = 1f
    var phase = 0f
    var rippleStrength = 0f
    var lowRam = false

    // İçerik (IslandService günceller)
    var timeText = "--:--"
    var dateText = ""
    var batteryPercent = -1
    var charging = false
    var torchOn = false
    var timerActive = false
    var timerFraction = 0f
    var timerLabel = ""
    var eventTitle = ""
    var eventValue = ""
    var expandedW = 360f * density

    private val labelTorch = context.getString(R.string.btn_torch)
    private val labelTimer = context.getString(R.string.btn_timer)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ocean = Paint(Paint.ANTI_ALIAS_FLAG)
    private val foam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 170, 230, 255)
    }
    private val pillPath = Path()
    private val wavePath = Path()
    private val rect = RectF()
    private val torchRect = RectF()
    private val timerRect = RectF()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var oceanKeyH = -1f
    private var pressedHit = HIT_NONE
    private var downX = 0f
    private var downY = 0f

    init {
        contentDescription = context.getString(R.string.app_name)
    }

    fun widthFor(mode: Int): Float = when (mode) {
        MODE_EXPANDED -> expandedW
        MODE_EVENT -> dp(230f)
        else -> dp(120f)
    }

    fun heightFor(mode: Int): Float = when (mode) {
        MODE_EXPANDED -> dp(132f)
        MODE_EVENT -> dp(56f)
        else -> dp(36f)
    }

    private fun dp(v: Float): Float = v * density

    private fun sp(v: Float): Float = v * scaledDensity

    private fun a255(a: Float): Int = (a * 255f).toInt().coerceIn(0, 255)

    private fun lerp(x: Float, y: Float, t: Float): Float = x + (y - x) * t

    private fun levelFor(mode: Int): Float = when (mode) {
        MODE_EXPANDED ->
            if (timerActive) EXPANDED_BASE_LEVEL + (1f - EXPANDED_BASE_LEVEL) * timerFraction
            else EXPANDED_BASE_LEVEL
        MODE_EVENT -> batteryPercent.coerceIn(0, 100) / 100f
        else -> 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        rect.set(0f, 0f, w, h)
        val radius = min(h / 2f, dp(36f))
        pillPath.reset()
        pillPath.addRoundRect(rect, radius, radius, Path.Direction.CW)

        val save = canvas.save()
        canvas.clipPath(pillPath)

        fill.style = Paint.Style.FILL
        fill.color = Color.BLACK
        fill.alpha = 255
        canvas.drawRect(rect, fill)

        val level = lerp(levelFor(fromMode), levelFor(toMode), progress.coerceIn(0f, 1f))
        if (level > 0.002f) drawOcean(canvas, w, h, level)

        drawContent(canvas, w, h)
        canvas.restoreToCount(save)
    }

    private fun drawOcean(canvas: Canvas, w: Float, h: Float, level: Float) {
        ensureOceanShader()
        val surfaceY = h * (1f - level)
        val amp = dp(1.2f) + rippleStrength * dp(9f)
        val k = (2.0 * PI / dp(140f)).toFloat()
        val step = dp(3f)

        buildWave(w, h, surfaceY, k, amp, phase, step)
        canvas.drawPath(wavePath, ocean)

        if (!lowRam) {
            buildWave(w, h, surfaceY + dp(5f), k * 1.7f, amp * 0.6f, -phase * 1.4f + 1.3f, step)
            canvas.drawPath(wavePath, foam)
        }
    }

    private fun buildWave(
        w: Float,
        h: Float,
        baseY: Float,
        k: Float,
        amp: Float,
        ph: Float,
        step: Float
    ) {
        wavePath.reset()
        wavePath.moveTo(0f, baseY + amp * sin(ph))
        var x = 0f
        while (x < w) {
            x = min(x + step, w)
            wavePath.lineTo(x, baseY + amp * sin(k * x + ph))
        }
        wavePath.lineTo(w, h)
        wavePath.lineTo(0f, h)
        wavePath.close()
    }

    private fun ensureOceanShader() {
        val key = heightFor(MODE_EXPANDED)
        if (key == oceanKeyH) return
        oceanKeyH = key
        ocean.shader = LinearGradient(
            0f, 0f, 0f, key,
            Color.rgb(63, 176, 255),
            Color.rgb(10, 58, 140),
            Shader.TileMode.CLAMP
        )
    }

    private fun drawContent(canvas: Canvas, w: Float, h: Float) {
        if (fromMode == toMode) {
            drawMode(canvas, w, h, toMode, 1f)
            return
        }
        // Eski içerik erken söner, yeni içerik geç belirir.
        val outA = 1f - (progress / 0.4f).coerceIn(0f, 1f)
        val inA = ((progress - 0.5f) / 0.5f).coerceIn(0f, 1f)
        if (outA > 0f) drawMode(canvas, w, h, fromMode, outA)
        if (inA > 0f) drawMode(canvas, w, h, toMode, inA)
    }

    private fun drawMode(canvas: Canvas, w: Float, h: Float, mode: Int, a: Float) {
        when (mode) {
            MODE_EXPANDED -> drawExpanded(canvas, w, a)
            MODE_EVENT -> drawEvent(canvas, w, h, a)
            else -> drawCollapsed(canvas, w, h, a)
        }
    }

    private fun drawCollapsed(canvas: Canvas, w: Float, h: Float, a: Float) {
        setText(sp(15f), Color.WHITE, a, true, Paint.Align.CENTER)
        canvas.drawText(timeText, w / 2f, centerBaseline(h / 2f), paint)

        if (torchOn) {
            fill.style = Paint.Style.FILL
            fill.color = Color.rgb(255, 176, 32)
            fill.alpha = a255(a)
            canvas.drawCircle(dp(16f), h / 2f, dp(3f), fill)
        }
        if (timerActive) {
            fill.style = Paint.Style.FILL
            fill.color = Color.rgb(77, 163, 255)
            fill.alpha = a255(a)
            canvas.drawCircle(w - dp(16f), h / 2f, dp(3f), fill)
        }
    }

    private fun drawEvent(canvas: Canvas, w: Float, h: Float, a: Float) {
        val ew = widthFor(MODE_EVENT)
        val ox = (w - ew) / 2f
        val pad = dp(20f)

        setText(sp(14f), Color.WHITE, a, false, Paint.Align.LEFT)
        canvas.drawText(eventTitle, ox + pad, centerBaseline(h / 2f), paint)

        setText(sp(16f), Color.WHITE, a, true, Paint.Align.RIGHT)
        canvas.drawText(eventValue, ox + ew - pad, centerBaseline(h / 2f), paint)
    }

    private fun drawExpanded(canvas: Canvas, w: Float, a: Float) {
        val ew = widthFor(MODE_EXPANDED)
        val eh = heightFor(MODE_EXPANDED)
        val ox = (w - ew) / 2f
        val pad = dp(20f)

        setText(sp(40f), Color.WHITE, a, true, Paint.Align.LEFT)
        val timeBase = pad - paint.ascent()
        canvas.drawText(timeText, ox + pad, timeBase, paint)

        setText(sp(14f), Color.WHITE, a * 0.75f, false, Paint.Align.LEFT)
        canvas.drawText(dateText, ox + pad, timeBase + dp(22f), paint)

        drawBattery(canvas, ox + ew - pad, pad, a)

        val btnH = dp(36f)
        val btnTop = eh - dp(14f) - btnH
        torchRect.set(ox + pad, btnTop, ox + pad + dp(128f), btnTop + btnH)
        timerRect.set(ox + ew - pad - dp(176f), btnTop, ox + ew - pad, btnTop + btnH)
        drawButton(canvas, torchRect, labelTorch, torchOn, pressedHit == HIT_TORCH, a)
        drawButton(
            canvas,
            timerRect,
            if (timerActive) timerLabel else labelTimer,
            timerActive,
            pressedHit == HIT_TIMER,
            a
        )
    }

    private fun drawBattery(canvas: Canvas, rightX: Float, top: Float, a: Float) {
        if (batteryPercent < 0) return
        val capW = dp(3f)
        val bodyW = dp(42f)
        val bodyH = dp(20f)
        val bodyRight = rightX - capW - dp(2f)
        val bodyLeft = bodyRight - bodyW
        val bodyTop = top + dp(4f)
        val bodyBottom = bodyTop + bodyH
        val radius = dp(5f)

        // Gövde çerçevesi
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = dp(1.5f)
        fill.color = Color.WHITE
        fill.alpha = a255(a * 0.7f)
        rect.set(bodyLeft, bodyTop, bodyRight, bodyBottom)
        canvas.drawRoundRect(rect, radius, radius, fill)

        // Uç
        fill.style = Paint.Style.FILL
        rect.set(bodyRight + dp(1f), bodyTop + bodyH * 0.3f, bodyRight + dp(1f) + capW, bodyBottom - bodyH * 0.3f)
        canvas.drawRect(rect, fill)

        // Dolum: şarjdayken yeşil ve yumuşakça nabız atar, düşükken kırmızı
        val inner = dp(3f)
        val maxW = bodyW - inner * 2f
        val fillW = maxW * (batteryPercent / 100f).coerceIn(0f, 1f)
        val pulse = if (charging) 0.55f + 0.45f * (0.5f + 0.5f * sin(phase * 2f)) else 1f
        fill.color = when {
            charging -> Color.rgb(52, 211, 153)
            batteryPercent <= 20 -> Color.rgb(248, 113, 113)
            else -> Color.WHITE
        }
        fill.alpha = a255(a * pulse)
        rect.set(bodyLeft + inner, bodyTop + inner, bodyLeft + inner + fillW, bodyBottom - inner)
        canvas.drawRoundRect(rect, dp(2f), dp(2f), fill)

        setText(sp(13f), Color.WHITE, a, true, Paint.Align.RIGHT)
        canvas.drawText(
            "$batteryPercent%",
            bodyLeft - dp(6f),
            centerBaseline((bodyTop + bodyBottom) / 2f),
            paint
        )
    }

    private fun drawButton(
        canvas: Canvas,
        r: RectF,
        label: String,
        active: Boolean,
        pressed: Boolean,
        a: Float
    ) {
        val radius = r.height() / 2f
        val k = when {
            active -> 0.92f
            pressed -> 0.30f
            else -> 0.16f
        }
        fill.style = Paint.Style.FILL
        fill.color = Color.WHITE
        fill.alpha = a255(a * k)
        canvas.drawRoundRect(r, radius, radius, fill)

        setText(sp(14f), if (active) Color.BLACK else Color.WHITE, a, true, Paint.Align.CENTER)
        canvas.drawText(label, r.centerX(), centerBaseline(r.centerY()), paint)
    }

    private fun setText(size: Float, color: Int, a: Float, bold: Boolean, align: Paint.Align) {
        paint.style = Paint.Style.FILL
        paint.textSize = size
        paint.color = color
        paint.alpha = a255(a)
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textAlign = align
    }

    private fun centerBaseline(cy: Float): Float = cy - (paint.ascent() + paint.descent()) / 2f

    private fun hitTest(x: Float, y: Float): Int {
        val interactive = toMode == MODE_EXPANDED && progress >= 0.95f
        if (interactive) {
            if (torchRect.contains(x, y)) return HIT_TORCH
            if (timerRect.contains(x, y)) return HIT_TIMER
        }
        return HIT_PILL
    }

    private fun dispatch(hit: Int) {
        val l = listener ?: return
        when (hit) {
            HIT_TORCH -> l.onTorchTap()
            HIT_TIMER -> l.onTimerTap()
            else -> l.onPillTap()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                pressedHit = hitTest(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop) {
                    pressedHit = HIT_NONE
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val hit = if (pressedHit != HIT_NONE && hitTest(event.x, event.y) == pressedHit) {
                    pressedHit
                } else {
                    HIT_NONE
                }
                pressedHit = HIT_NONE
                invalidate()
                if (hit != HIT_NONE) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    dispatch(hit)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedHit = HIT_NONE
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
