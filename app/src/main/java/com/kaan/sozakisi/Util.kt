package com.kaan.sozakisi

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Prefs {
    const val NAME = "ayarlar"
    const val MODE = "mod"              // 0 = EN+TR, 1 = sadece EN, 2 = sadece TR
    const val AUTO_OPEN = "otomatik_ac" // ekran açılınca sözleri göster
    const val KEEP_ON = "ekran_acik"    // söz ekranındayken ekran kapanmasın
}

const val SPOTIFY_PACKAGE = "com.spotify.music"

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

/** JSON null değerlerini gerçekten null döndürür (optString "null" yazısı döndürüyor). */
fun JSONObject.str(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

object Net {
    fun get(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "SozAkisi/1.0 (Android; kisisel kullanim)")
        c.connectTimeout = 8000
        c.readTimeout = 12000
        try {
            if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        null
    }
}
