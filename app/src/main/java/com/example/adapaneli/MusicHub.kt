package com.example.adapaneli

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock

/**
 * Çalan müziğin son durumu ve medya komutları.
 *
 * MusicListenerService bu nesneyi günceller, IslandService ve IslandView okur.
 * Her şey ana iş parçacığında çalışır; ayrı bir senkronizasyon gerekmez.
 */
object MusicHub {

    data class Snapshot(
        val title: String,
        val artist: String,
        val playing: Boolean,
        /** Son güncellemedeki konum (ms). */
        val positionMs: Long,
        /** Parça süresi (ms); bilinmiyorsa -1. */
        val durationMs: Long,
        val speed: Float,
        /** Konumun ölçüldüğü an (SystemClock.elapsedRealtime). */
        val updatedAt: Long,
        val art: Bitmap?
    )

    @Volatile
    var snapshot: Snapshot? = null
        private set

    @Volatile
    var controller: MediaController? = null
        private set

    /** Durum her değiştiğinde ana iş parçacığında çağrılır. */
    var onChange: (() -> Unit)? = null

    private const val ART_PX = 160
    private const val MAX_EXTRAPOLATE_MS = 10L * 60L * 1000L

    private var artSource: Bitmap? = null
    private var artSmall: Bitmap? = null

    internal fun publish(c: MediaController?) {
        controller = c
        snapshot = c?.let { build(it) }
        onChange?.invoke()
    }

    private fun build(c: MediaController): Snapshot {
        val meta = c.metadata
        val state = c.playbackState

        val rawArt = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (rawArt !== artSource) {
            artSource = rawArt
            artSmall = shrink(rawArt)
        }

        val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)

        return Snapshot(
            title = if (title.isNullOrBlank()) "Müzik" else title,
            artist = artist.orEmpty(),
            playing = state?.state == PlaybackState.STATE_PLAYING,
            positionMs = state?.position ?: 0L,
            durationMs = if (duration > 0L) duration else -1L,
            speed = state?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            updatedAt = state?.lastPositionUpdateTime?.takeIf { it > 0L }
                ?: SystemClock.elapsedRealtime(),
            art = artSmall
        )
    }

    /** Albüm kapağını küçültür; çizimde yeterli, bellekte yer kaplamaz. */
    private fun shrink(b: Bitmap?): Bitmap? {
        if (b == null || b.isRecycled) return null
        if (b.width <= ART_PX) return b
        val h = (b.height.toLong() * ART_PX / b.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(b, ART_PX, h, true)
    }

    /** Şu anki konum. Oynarken son ölçümden ileri sarar. */
    fun positionNow(now: Long = SystemClock.elapsedRealtime()): Long {
        val s = snapshot ?: return 0L
        if (!s.playing) return s.positionMs.coerceAtLeast(0L)
        val dt = now - s.updatedAt
        // Uygulama saat tabanını yanlış kullanırsa ileri sarmayı durdur.
        val extra = if (dt in 0L..MAX_EXTRAPOLATE_MS) (dt * s.speed).toLong() else 0L
        val p = s.positionMs + extra
        return if (s.durationMs > 0L) p.coerceIn(0L, s.durationMs) else p.coerceAtLeast(0L)
    }

    fun playPause() {
        val t = controller?.transportControls ?: return
        if (snapshot?.playing == true) t.pause() else t.play()
    }

    fun next() {
        controller?.transportControls?.skipToNext()
    }

    fun previous() {
        controller?.transportControls?.skipToPrevious()
    }

    fun seekBy(deltaMs: Long) {
        seekTo(positionNow() + deltaMs)
    }

    /** Parçanın oranına göre (0..1) konuma atla. */
    fun seekFraction(fraction: Float) {
        val d = snapshot?.durationMs ?: return
        if (d > 0L) seekTo((d * fraction.coerceIn(0f, 1f)).toLong())
    }

    fun seekTo(ms: Long) {
        val t = controller?.transportControls ?: return
        val d = snapshot?.durationMs ?: -1L
        t.seekTo(if (d > 0L) ms.coerceIn(0L, d) else ms.coerceAtLeast(0L))
    }
}
