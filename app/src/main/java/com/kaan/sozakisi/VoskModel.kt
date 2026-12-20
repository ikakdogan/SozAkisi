package com.kaan.sozakisi

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Telefonda çalışan İngilizce konuşma tanıma modeli (Vosk, ~40 MB).
 * İlk kullanımda bir kez indirilir, sonra internetsiz çalışır.
 */
object VoskModel {
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"

    fun dir(ctx: Context) = File(ctx.filesDir, "vosk-en")

    fun isReady(ctx: Context): Boolean {
        val d = dir(ctx)
        return File(d, "am").isDirectory && File(d, "conf").isDirectory
    }

    /** İndirir ve açar. [onProgress] 0..100 arası yüzde verir (arka plan iş parçacığında çağrılır). */
    fun download(ctx: Context, onProgress: (Int) -> Unit): Boolean {
        val zip = File(ctx.cacheDir, "vosk-en.zip")
        val tmp = File(ctx.filesDir, "vosk-tmp")
        return try {
            val c = URL(MODEL_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.instanceFollowRedirects = true
            if (c.responseCode != 200) return false
            val total = c.contentLengthLong
            c.inputStream.use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                }
            }
            c.disconnect()

            tmp.deleteRecursively()
            tmp.mkdirs()
            val root = tmp.canonicalPath + File.separator
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    val f = File(tmp, e.name)
                    if (!f.canonicalPath.startsWith(root)) throw SecurityException("zip yolu")
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { z.copyTo(it) }
                    }
                    e = z.nextEntry
                }
            }
            val inner = tmp.listFiles()?.firstOrNull { it.isDirectory && File(it, "am").isDirectory } ?: tmp
            dir(ctx).deleteRecursively()
            if (!inner.renameTo(dir(ctx))) inner.copyRecursively(dir(ctx), overwrite = true)
            isReady(ctx)
        } catch (e: Exception) {
            false
        } finally {
            zip.delete()
            tmp.deleteRecursively()
        }
    }
}
