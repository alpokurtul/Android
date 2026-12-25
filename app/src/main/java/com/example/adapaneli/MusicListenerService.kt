package com.example.adapaneli

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService

/**
 * Bildirim erişimi verildiğinde aktif medya oturumlarını izler (Spotify vb.).
 *
 * Bildirim içeriğini okumaz; yalnızca MediaSession üzerinden parça bilgisi ve
 * oynatma komutları kullanılır. Erişim Ayarlar'dan kullanıcı tarafından verilir.
 */
class MusicListenerService : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private var current: MediaController? = null
    private val component by lazy { ComponentName(this, MusicListenerService::class.java) }

    private val sessionsListener = object : MediaSessionManager.OnActiveSessionsChangedListener {
        override fun onActiveSessionsChanged(controllers: MutableList<MediaController>?) {
            choose(controllers)
        }
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            MusicHub.publish(current)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            MusicHub.publish(current)
        }

        override fun onSessionDestroyed() {
            current?.unregisterCallback(this)
            current = null
            choose(runCatching { manager?.getActiveSessions(component) }.getOrNull())
        }
    }

    override fun onListenerConnected() {
        val m = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
        manager = m
        try {
            m.addOnActiveSessionsChangedListener(sessionsListener, component, main)
            choose(m.getActiveSessions(component))
        } catch (e: SecurityException) {
            // Erişim yok ya da az önce geri alındı; sessizce bekle.
        }
    }

    override fun onListenerDisconnected() {
        manager?.removeOnActiveSessionsChangedListener(sessionsListener)
        current?.unregisterCallback(callback)
        current = null
        MusicHub.publish(null)
    }

    /** Çalan oturumu tercih eder; yoksa ilk oturumu seçer. */
    private fun choose(list: List<MediaController>?) {
        val best = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull()

        val old = current
        if (best != null && old != null && best.sessionToken == old.sessionToken) {
            MusicHub.publish(old)
            return
        }

        old?.unregisterCallback(callback)
        current = best
        best?.registerCallback(callback, main)
        MusicHub.publish(best)
    }
}
