package com.kaan.sozakisi

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.kaan.sozakisi.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ana ekran: sözleri aç, havuz, kurulum izinleri. */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        val prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)

        b.btnOpen.setOnClickListener { startActivity(Intent(this, LyricsActivity::class.java)) }
        b.btnPool.setOnClickListener { startActivity(Intent(this, WordPoolActivity::class.java)) }
        b.btnNotif.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        b.btnAppInfo.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        b.btnOverlay.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        b.switchAuto.isChecked = prefs.getBoolean(Prefs.AUTO_OPEN, true)
        b.switchAuto.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Prefs.AUTO_OPEN, checked).apply()
        }
    }

    override fun onResume() {
        super.onResume()
        val ok = ContextCompat.getColor(this, R.color.ok)
        val warn = ContextCompat.getColor(this, R.color.accent)

        val notifOk = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        b.notifChip.text = if (notifOk) "✓ Açık" else "Kapalı"
        b.notifChip.setTextColor(if (notifOk) ok else warn)
        b.notifActions.visibility = if (notifOk) View.GONE else View.VISIBLE
        b.btnOpen.isEnabled = notifOk
        b.btnOpen.text = if (notifOk) "Sözleri Aç" else "Önce bildirim erişimini açın"

        val overlayOk = Settings.canDrawOverlays(this)
        b.overlayChip.text = if (overlayOk) "✓ Açık" else "Kapalı"
        b.overlayChip.setTextColor(if (overlayOk) ok else warn)
        b.btnOverlay.visibility = if (overlayOk) View.GONE else View.VISIBLE

        lifecycleScope.launch {
            val (total, today) = withContext(Dispatchers.IO) { WordDb(this@MainActivity).stats() }
            b.statTotal.text = "📚 $total kelime"
            b.statToday.text = if (today > 0) "✨ bugün $today yeni" else "✨ bugün henüz yok"
            b.btnPool.text = if (total > 0) "Kelime Havuzu  ·  $total" else "Kelime Havuzu"
        }
    }
}
