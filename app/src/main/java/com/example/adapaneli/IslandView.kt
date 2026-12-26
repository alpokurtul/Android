package com.example.adapaneli

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Adanın çizimi ve dokunmaları. Boyut ve animasyon durumunu IslandService yönetir,
 * bu sınıf verilen durumu çizer.
 *
 * Üç görünüm var: kapalı (saat ve küçük göstergeler), olay (şarj, şimdi çalıyor,
 * süre doldu) ve genişletilmiş (saat veya müzik kartı, kontroller).
 * Genişletilmiş halde alttan dalgalı bir okyanus yükselir.
 */
class IslandView(context: Context) : View(context) {

    interface Listener {
        fun onPillTap()
        fun onTorchTap()
        fun onTimerTap()
        fun onPrevTap()
        fun onRewindTap()
        fun onPlayPauseTap()
        fun onForwardTap()
        fun onNextTap()
        fun onSeekFraction(fraction: Float)
        fun onDragMove(offset: Float)
        fun onDragEnd(offset: Float, velocityY: Float)
    }

    companion object {
        const val MODE_COLLAPSED = 0
        const val MODE_EVENT = 1
        const val MODE_EXPANDED = 2

        private const val HIT_NONE = 0
        private const val HIT_PILL = 1
        private const val HIT_TORCH = 2
        private const val HIT_TIMER = 3
        private const val HIT_PREV = 4
        private const val HIT_REW = 5
        private const val HIT_PLAY = 6
        private const val HIT_FWD = 7
        private const val HIT_NEXT = 8
        private const val HIT_SEEK = 9

        // Genişletilmiş adada su yüzeyinin alttan oranı, zamanlayıcı yokken.
        private const val EXPANDED_BASE_LEVEL = 0.26f
        private const val EXPANDED_H_DP = 188f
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
    // Olayın okyanus seviyesi: yalnızca şarj olayında pil yüzdesi, diğerlerinde 0
    var eventLevel = 0f
    var music: MusicHub.Snapshot? = null
    var expandedW = 360f * density

    private val labelTorch = context.getString(R.string.btn_torch)
    private val labelTimer = context.getString(R.string.btn_timer)
    private val labelHint = context.getString(R.string.music_hint)
    private val timerColor = Color.rgb(77, 163, 255)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ocean = Paint(Paint.ANTI_ALIAS_FLAG)
    private val foam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 170, 230, 255)
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pillPath = Path()
    private val wavePath = Path()
    private val artPath = Path()
    private val iconPath = Path()
    private val rect = RectF()
    private val artRect = RectF()
    private val srcRect = Rect()
    private val torchRect = RectF()
    private val timerRect = RectF()
    private val prevRect = RectF()
    private val rewRect = RectF()
    private val playRect = RectF()
    private val fwdRect = RectF()
    private val nextRect = RectF()
    private val seekRect = RectF()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var oceanKeyH = -1f
    private var pressedHit = HIT_NONE
    private var downX = 0f
    private var downRawY = 0f
    private var dragging = false
    private var velocityTracker: VelocityTracker? = null

    init {
        contentDescription = context.getString(R.string.app_name)
    }

    fun widthFor(mode: Int): Float = when (mode) {
        MODE_EXPANDED -> expandedW
        MODE_EVENT -> dp(230f)
        // Zamanlayıcı çalışırken kapalı ada, kalan süreye yer açacak kadar genişler.
        else -> if (timerActive) dp(160f) else dp(120f)
    }

    fun heightFor(mode: Int): Float = when (mode) {
        MODE_EXPANDED -> dp(EXPANDED_H_DP)
        MODE_EVENT -> dp(56f)
        else -> dp(30f)
    }

    private fun dp(v: Float): Float = v * density

    private fun sp(v: Float): Float = v * scaledDensity

    private fun a255(a: Float): Int = (a * 255f).toInt().coerceIn(0, 255)

    private fun lerp(x: Float, y: Float, t: Float): Float = x + (y - x) * t

    /** Kapalı adada gösterilecek bir şey yoksa (müzik, zamanlayıcı, fener) ada görünmez. */
    private fun collapsedIdle(): Boolean = music?.playing != true && !timerActive && !torchOn

    private fun levelFor(mode: Int): Float = when (mode) {
        MODE_EXPANDED ->
            if (timerActive) EXPANDED_BASE_LEVEL + (1f - EXPANDED_BASE_LEVEL) * timerFraction
            else EXPANDED_BASE_LEVEL
        MODE_EVENT -> eventLevel.coerceIn(0f, 1f)
        else -> 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // Kapalı adada gösterilecek bir şey yoksa hiçbir şey çizilmez; yalnızca dokunma alanı kalır.
        if (toMode == MODE_COLLAPSED && progress >= 1f && collapsedIdle()) return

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
        // Müzik çalıyorsa ekolayzır: zamanlayıcı açıksa solda, değilse ortada.
        if (music?.playing == true) {
            val cx = if (timerActive) dp(14f) else w / 2f
            drawEqualizer(canvas, cx, h / 2f, a, true)
        }

        // Sağ: kalan süre (zamanlayıcı açıksa), solunda fener noktası (fener açıksa).
        var rx = w - dp(14f)
        if (timerActive) {
            setText(sp(11f), timerColor, a, true, Paint.Align.RIGHT)
            canvas.drawText(timerLabel, rx, centerBaseline(h / 2f), paint)
            rx -= paint.measureText(timerLabel) + dp(8f)
        }
        if (torchOn) drawDot(canvas, rx - dp(3f), h / 2f, Color.rgb(255, 176, 32), a)
    }

    private fun drawEqualizer(canvas: Canvas, cx: Float, cy: Float, a: Float, playing: Boolean) {
        val barW = dp(2.5f)
        val gap = dp(2f)
        val maxH = dp(14f)
        fill.style = Paint.Style.FILL
        fill.color = Color.WHITE
        fill.alpha = a255(a)
        for (i in 0 until 4) {
            // Çubuklar birbirinden farklı hızda ve yükseklikte oynar (ses dalgası gibi).
            val level = if (playing) {
                0.25f + 0.75f * abs(sin(phase * 3f + i * 1.9f) * cos(phase * 1.7f + i * 0.7f))
            } else {
                0.25f
            }
            val hgt = maxH * level
            val x = cx + (i - 1.5f) * (barW + gap)
            rect.set(x - barW / 2f, cy - hgt / 2f, x + barW / 2f, cy + hgt / 2f)
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, fill)
        }
    }

    private fun drawDot(canvas: Canvas, x: Float, y: Float, color: Int, a: Float) {
        fill.style = Paint.Style.FILL
        fill.color = color
        fill.alpha = a255(a)
        canvas.drawCircle(x, y, dp(3f), fill)
    }

    private fun drawEvent(canvas: Canvas, w: Float, h: Float, a: Float) {
        val ew = widthFor(MODE_EVENT)
        val ox = (w - ew) / 2f
        val pad = dp(20f)

        setText(sp(14f), Color.WHITE, a, false, Paint.Align.LEFT)
        canvas.drawText(eventTitle, ox + pad, centerBaseline(h / 2f), paint)
        val leftW = paint.measureText(eventTitle)

        // Sağ taraf kalan genişliğe sığacak kadar kısaltılır (örn. şarkı adı).
        setText(sp(15f), Color.WHITE, a, true, Paint.Align.RIGHT)
        val maxW = ew - pad * 2f - leftW - dp(12f)
        canvas.drawText(fit(eventValue, maxW), ox + ew - pad, centerBaseline(h / 2f), paint)
    }

    private fun drawExpanded(canvas: Canvas, w: Float, a: Float) {
        val ew = widthFor(MODE_EXPANDED)
        val eh = heightFor(MODE_EXPANDED)
        val ox = (w - ew) / 2f
        val pad = dp(20f)
        val m = music

        if (m == null) {
            setText(sp(40f), Color.WHITE, a, true, Paint.Align.LEFT)
            val timeBase = pad - paint.ascent()
            canvas.drawText(timeText, ox + pad, timeBase, paint)

            setText(sp(14f), Color.WHITE, a * 0.75f, false, Paint.Align.LEFT)
            canvas.drawText(dateText, ox + pad, timeBase + dp(22f), paint)

            setText(sp(13f), Color.WHITE, a * 0.55f, false, Paint.Align.CENTER)
            canvas.drawText(labelHint, ox + ew / 2f, centerBaseline(dp(118f)), paint)
        } else {
            setText(sp(13f), Color.WHITE, a * 0.75f, true, Paint.Align.LEFT)
            canvas.drawText(timeText, ox + pad, centerBaseline(dp(24f)), paint)
            drawMusicCard(canvas, ox, ew, a, m)
        }

        drawBattery(canvas, ox + ew - pad, dp(10f), a)
        drawBottomButtons(canvas, ox, ew, eh, a)
    }

    private fun drawMusicCard(canvas: Canvas, ox: Float, ew: Float, a: Float, m: MusicHub.Snapshot) {
        val pad = dp(20f)
        val left = ox + pad
        val right = ox + ew - pad
        val center = ox + ew / 2f

        // Albüm kapağı ve başlık
        artRect.set(left, dp(40f), left + dp(48f), dp(88f))
        drawArt(canvas, m.art, artRect, a)

        val textLeft = artRect.right + dp(12f)
        val textW = right - textLeft
        setText(sp(16f), Color.WHITE, a, true, Paint.Align.LEFT)
        canvas.drawText(fit(m.title, textW), textLeft, centerBaseline(dp(58f)), paint)
        setText(sp(13f), Color.WHITE, a * 0.7f, false, Paint.Align.LEFT)
        canvas.drawText(fit(m.artist, textW), textLeft, centerBaseline(dp(77f)), paint)

        // İlerleme çubuğu
        val pos = MusicHub.positionNow()
        val dur = m.durationMs
        val frac = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        val barH = dp(3f)
        val barY = dp(98f)
        seekRect.set(left, barY - dp(7f), right, barY + dp(7f))
        fill.style = Paint.Style.FILL
        fill.color = Color.WHITE
        fill.alpha = a255(a * 0.25f)
        rect.set(left, barY - barH / 2f, right, barY + barH / 2f)
        canvas.drawRoundRect(rect, barH / 2f, barH / 2f, fill)
        fill.alpha = a255(a)
        rect.set(left, barY - barH / 2f, left + (right - left) * frac, barY + barH / 2f)
        canvas.drawRoundRect(rect, barH / 2f, barH / 2f, fill)

        // Süre: solda geçen, sağda kalan
        setText(sp(11f), Color.WHITE, a * 0.7f, false, Paint.Align.LEFT)
        canvas.drawText(formatTime(pos), left, centerBaseline(dp(114f)), paint)
        setText(sp(11f), Color.WHITE, a * 0.7f, false, Paint.Align.RIGHT)
        val remain = if (dur > 0L) "-" + formatTime((dur - pos).coerceAtLeast(0L)) else ""
        canvas.drawText(remain, right, centerBaseline(dp(114f)), paint)

        drawControls(canvas, center, dp(126f), a, m.playing)
    }

    private fun drawArt(canvas: Canvas, bmp: Bitmap?, r: RectF, a: Float) {
        val radius = dp(12f)
        artPath.reset()
        artPath.addRoundRect(r, radius, radius, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(artPath)
        if (bmp != null && !bmp.isRecycled) {
            // Kapağı ortadan kare kırp
            val s = min(bmp.width, bmp.height)
            val x0 = (bmp.width - s) / 2
            val y0 = (bmp.height - s) / 2
            srcRect.set(x0, y0, x0 + s, y0 + s)
            bitmapPaint.alpha = a255(a)
            canvas.drawBitmap(bmp, srcRect, r, bitmapPaint)
        } else {
            // Kapak yoksa sade bir nota simgesi
            fill.style = Paint.Style.FILL
            fill.color = Color.WHITE
            fill.alpha = a255(a * 0.14f)
            canvas.drawRect(r, fill)
            fill.alpha = a255(a * 0.85f)
            canvas.drawCircle(r.centerX() - dp(4f), r.centerY() + dp(8f), dp(7f), fill)
            rect.set(
                r.centerX() + dp(2f),
                r.centerY() - dp(14f),
                r.centerX() + dp(5f),
                r.centerY() + dp(8f)
            )
            canvas.drawRect(rect, fill)
        }
        canvas.restore()
    }

    /** Geri, ileri, önceki, oynat/duraklat, sonraki. Alan dokunma için de hesaplanır. */
    private fun drawControls(canvas: Canvas, cx: Float, cy: Float, a: Float, playing: Boolean) {
        val side = dp(18f)
        place(prevRect, cx - dp(92f), cy, side)
        place(rewRect, cx - dp(46f), cy, side)
        place(playRect, cx, cy, dp(22f))
        place(fwdRect, cx + dp(46f), cy, side)
        place(nextRect, cx + dp(92f), cy, side)

        pressRing(canvas, prevRect, pressedHit == HIT_PREV, a)
        pressRing(canvas, rewRect, pressedHit == HIT_REW, a)
        pressRing(canvas, fwdRect, pressedHit == HIT_FWD, a)
        pressRing(canvas, nextRect, pressedHit == HIT_NEXT, a)

        fill.style = Paint.Style.FILL
        fill.color = Color.WHITE
        fill.alpha = a255(a)

        // Önceki parça: çubuk + sola üçgen
        val px = prevRect.centerX()
        bar(canvas, px - dp(5f), cy, dp(6f), dp(2.5f))
        triangle(canvas, px + dp(2f), cy, dp(6f), dp(7f), right = false)

        // Sonraki parça: sağa üçgen + çubuk
        val nx = nextRect.centerX()
        triangle(canvas, nx - dp(2f), cy, dp(6f), dp(7f), right = true)
        bar(canvas, nx + dp(5f), cy, dp(6f), dp(2.5f))

        // 10 saniye geri ve ileri: çift üçgen
        val rx = rewRect.centerX()
        triangle(canvas, rx - dp(3.2f), cy, dp(6f), dp(6f), right = false)
        triangle(canvas, rx + dp(3.2f), cy, dp(6f), dp(6f), right = false)
        val fx = fwdRect.centerX()
        triangle(canvas, fx - dp(3.2f), cy, dp(6f), dp(6f), right = true)
        triangle(canvas, fx + dp(3.2f), cy, dp(6f), dp(6f), right = true)

        // Oynat / duraklat: beyaz daire içinde siyah simge
        fill.style = Paint.Style.FILL
        fill.color = Color.WHITE
        fill.alpha = a255(a * 0.95f)
        canvas.drawCircle(playRect.centerX(), playRect.centerY(), playRect.width() / 2f, fill)
        fill.color = Color.BLACK
        fill.alpha = a255(a)
        if (playing) {
            bar(canvas, cx - dp(4f), cy, dp(8f), dp(3.5f))
            bar(canvas, cx + dp(4f), cy, dp(8f), dp(3.5f))
        } else {
            triangle(canvas, cx + dp(2f), cy, dp(9f), dp(9f), right = true)
        }
        fill.color = Color.WHITE
        fill.alpha = a255(a)
    }

    private fun place(r: RectF, cx: Float, cy: Float, half: Float) {
        r.set(cx - half, cy - half, cx + half, cy + half)
    }

    private fun pressRing(canvas: Canvas, r: RectF, pressed: Boolean, a: Float) {
        if (!pressed) return
        fill.style = Paint.Style.FILL
        fill.color = Color.WHITE
        fill.alpha = a255(a * 0.22f)
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, fill)
    }

    /** Üçgen: halfH dikey yarı yükseklik, width yatay genişlik. */
    private fun triangle(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        halfH: Float,
        width: Float,
        right: Boolean
    ) {
        iconPath.reset()
        if (right) {
            iconPath.moveTo(cx - width / 2f, cy - halfH)
            iconPath.lineTo(cx + width / 2f, cy)
            iconPath.lineTo(cx - width / 2f, cy + halfH)
        } else {
            iconPath.moveTo(cx + width / 2f, cy - halfH)
            iconPath.lineTo(cx - width / 2f, cy)
            iconPath.lineTo(cx + width / 2f, cy + halfH)
        }
        iconPath.close()
        canvas.drawPath(iconPath, fill)
    }

    private fun bar(canvas: Canvas, cx: Float, cy: Float, halfH: Float, w: Float) {
        canvas.drawRect(cx - w / 2f, cy - halfH, cx + w / 2f, cy + halfH, fill)
    }

    private fun drawBottomButtons(canvas: Canvas, ox: Float, ew: Float, eh: Float, a: Float) {
        val pad = dp(20f)
        val btnH = dp(32f)
        val cy = eh - dp(24f)
        torchRect.set(ox + pad, cy - btnH / 2f, ox + pad + dp(104f), cy + btnH / 2f)
        timerRect.set(ox + ew - pad - dp(160f), cy - btnH / 2f, ox + ew - pad, cy + btnH / 2f)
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

        setText(sp(13f), if (active) Color.BLACK else Color.WHITE, a, true, Paint.Align.CENTER)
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

    /** Metni verilen genişliğe sığdırır; sığmazsa sonuna üç nokta koyar. Yazı boyutu önceden ayarlı olmalı. */
    private fun fit(text: String, maxW: Float): String {
        if (text.isEmpty()) return text
        if (paint.measureText(text) <= maxW) return text
        val ell = "…"
        val room = maxW - paint.measureText(ell)
        if (room <= 0f) return ell
        val n = paint.breakText(text, true, room, null)
        return text.substring(0, n) + ell
    }

    private fun formatTime(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000L
        return "%d:%02d".format(s / 60L, s % 60L)
    }

    private fun centerBaseline(cy: Float): Float = cy - (paint.ascent() + paint.descent()) / 2f

    private fun hitTest(x: Float, y: Float): Int {
        val interactive = toMode == MODE_EXPANDED && progress >= 0.95f
        if (interactive) {
            if (music != null) {
                if (prevRect.contains(x, y)) return HIT_PREV
                if (rewRect.contains(x, y)) return HIT_REW
                if (playRect.contains(x, y)) return HIT_PLAY
                if (fwdRect.contains(x, y)) return HIT_FWD
                if (nextRect.contains(x, y)) return HIT_NEXT
                if (seekRect.contains(x, y)) return HIT_SEEK
            }
            if (torchRect.contains(x, y)) return HIT_TORCH
            if (timerRect.contains(x, y)) return HIT_TIMER
        }
        return HIT_PILL
    }

    private fun dispatch(hit: Int, x: Float) {
        val l = listener ?: return
        when (hit) {
            HIT_TORCH -> l.onTorchTap()
            HIT_TIMER -> l.onTimerTap()
            HIT_PREV -> l.onPrevTap()
            HIT_REW -> l.onRewindTap()
            HIT_PLAY -> l.onPlayPauseTap()
            HIT_FWD -> l.onForwardTap()
            HIT_NEXT -> l.onNextTap()
            HIT_SEEK -> l.onSeekFraction(((x - seekRect.left) / seekRect.width()).coerceIn(0f, 1f))
            else -> l.onPillTap()
        }
    }

    /**
     * Dikey sürükleme ham (ekran) koordinatıyla ölçülür, çünkü pencere sürüklenirken
     * yerel koordinatlar kayar. Aşağı yönde hafif direnç uygulanır.
     */
    private fun dragOffset(dy: Float): Float = if (dy < 0f) dy else dy * 0.25f

    private fun recycleVelocity() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downRawY = event.rawY
                dragging = false
                pressedHit = hitTest(event.x, event.y)
                recycleVelocity()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dy = event.rawY - downRawY
                val dx = event.x - downX
                if (!dragging) {
                    if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        dragging = true
                        pressedHit = HIT_NONE
                    } else if (abs(dx) > touchSlop) {
                        pressedHit = HIT_NONE
                    }
                    invalidate()
                }
                if (dragging) listener?.onDragMove(dragOffset(dy))
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocity()

                if (dragging) {
                    dragging = false
                    pressedHit = HIT_NONE
                    listener?.onDragEnd(dragOffset(event.rawY - downRawY), vy)
                    invalidate()
                    return true
                }

                val hit = if (pressedHit != HIT_NONE && hitTest(event.x, event.y) == pressedHit) {
                    pressedHit
                } else {
                    HIT_NONE
                }
                pressedHit = HIT_NONE
                invalidate()
                if (hit != HIT_NONE) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    dispatch(hit, event.x)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                recycleVelocity()
                if (dragging) {
                    dragging = false
                    listener?.onDragEnd(dragOffset(event.rawY - downRawY), 0f)
                }
                pressedHit = HIT_NONE
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
