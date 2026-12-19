package com.kaan.sozakisi

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.content.ContextCompat

/**
 * Bildirim erişimi verildiğinde sistem bu servisi açık tutar.
 * Böylece uygulama Spotify'da hangi şarkının çaldığını ve kaçıncı saniyede olduğunu görebilir.
 * Ayrıca ekran açıldığında, müzik çalıyorsa sözleri kilit ekranında açar.
 */
class MediaListenerService : NotificationListenerService() {

    private var screenReceiver: BroadcastReceiver? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (screenReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                maybeOpenLyrics()
            }
        }
        ContextCompat.registerReceiver(
            this, r, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        screenReceiver = r
    }

    override fun onListenerDisconnected() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        super.onDestroy()
    }

    private fun maybeOpenLyrics() {
        val prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        if (!prefs.getBoolean(Prefs.AUTO_OPEN, true)) return
        if (!Settings.canDrawOverlays(this)) return
        val playing = try {
            getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(this, MediaListenerService::class.java))
                .any { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        } catch (e: SecurityException) {
            false
        }
        if (!playing) return
        runCatching {
            startActivity(
                Intent(this, LyricsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }
}
