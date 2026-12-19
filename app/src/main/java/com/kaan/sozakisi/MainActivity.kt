package com.kaan.sozakisi

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.material.button.MaterialButton

/** Kurulum ekranı: izinler + sözleri ve havuzu açma. */
class MainActivity : AppCompatActivity() {

    private lateinit var notifStatus: TextView
    private lateinit var overlayStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(24))
        }

        col.addView(text("Söz Akışı", 28f, Color.WHITE, bold = true))
        col.addView(text("Spotify'da çalan şarkının sözleri İngilizce + Türkçe akar. Kelimeye dokun, anlamı ve okunuşu çıksın, kelime havuzuna eklensin.", 15f, Color.LTGRAY))

        col.addView(section("1. Bildirim erişimi (zorunlu)"))
        col.addView(text("Hangi şarkının, kaçıncı saniyede çaldığını görmek için gerekli.", 14f, Color.LTGRAY))
        notifStatus = text("", 15f, Color.WHITE, bold = true)
        col.addView(notifStatus)
        col.addView(button("İzin ekranını aç") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        col.addView(text("Listede Söz Akışı gri / kilitli görünürse: aşağıdaki butona basın → sağ üstteki üç nokta (⋮) → \"Kısıtlı ayarlara izin ver\". Sonra yukarıdaki izni tekrar açın.", 13f, Color.parseColor("#8EC5FF")))
        col.addView(button("Uygulama bilgisini aç") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        })

        col.addView(section("2. Kilit ekranında kendiliğinden açılma (isteğe bağlı)"))
        col.addView(text("\"Diğer uygulamaların üzerinde göster\" izni verirseniz, müzik çalarken ekranı yaktığınız anda sözler kilit ekranında açılır.", 14f, Color.LTGRAY))
        overlayStatus = text("", 15f, Color.WHITE, bold = true)
        col.addView(overlayStatus)
        col.addView(button("İzni ver") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })
        val auto = SwitchCompat(this).apply {
            text = "Ekran açılınca sözleri göster"
            setTextColor(Color.WHITE)
            textSize = 15f
            isChecked = prefs.getBoolean(Prefs.AUTO_OPEN, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(Prefs.AUTO_OPEN, checked).apply()
            }
            setPadding(0, dp(8), 0, dp(8))
        }
        col.addView(auto)

        col.addView(section("3. Kullan"))
        col.addView(button("🎵  Sözleri aç") {
            startActivity(Intent(this, LyricsActivity::class.java))
        })
        col.addView(button("📚  Kelime havuzu") {
            startActivity(Intent(this, WordPoolActivity::class.java))
        })
        col.addView(text("İpucu: Sözler ekranı açıkken telefonu kilitleyin. Ekranı tekrar yaktığınızda sözler kilidi açmadan görünür; kelimelere oradan dokunabilirsiniz.", 13f, Color.parseColor("#8EC5FF")))

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        val notifOk = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        notifStatus.text = if (notifOk) "✅ Verildi" else "❌ Verilmedi"
        overlayStatus.text = if (Settings.canDrawOverlays(this)) "✅ Verildi" else "➖ Verilmedi"
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun section(s: String) = text(s, 18f, Color.parseColor("#FFD166"), bold = true).apply {
        setPadding(0, dp(22), 0, dp(2))
    }

    private fun button(label: String, onClick: () -> Unit) = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }
}
