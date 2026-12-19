package com.kaan.sozakisi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
    private const val UA = "Mozilla/5.0 (Linux; Android 14) SozAkisi/1.1"

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", UA)
            connectTimeout = 8000
            readTimeout = 15000
        }

    fun get(url: String): String? = try {
        val c = open(url)
        try {
            if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        null
    }

    fun post(url: String, form: String): String? = try {
        val c = open(url)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            c.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        null
    }

    fun bitmap(url: String): Bitmap? = try {
        val c = open(url)
        try {
            if (c.responseCode == 200) c.inputStream.use { BitmapFactory.decodeStream(it) } else null
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        null
    }
}
