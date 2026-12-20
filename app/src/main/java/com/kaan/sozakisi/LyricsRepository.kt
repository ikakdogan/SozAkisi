package com.kaan.sozakisi

import org.json.JSONArray
import kotlin.math.abs

data class LyricLine(val timeMs: Long, val text: String)
data class Lyrics(val lines: List<LyricLine>, val synced: Boolean)

/**
 * Şarkı sözlerini ücretsiz ve açık LRCLIB veritabanından (lrclib.net) çeker.
 * Zamanlı (senkron) söz varsa onu, yoksa düz metni döndürür.
 */
object LyricsRepository {

    fun find(title: String, artist: String, durationMs: Long, toleranceMs: Long = 15_000): Lyrics? {
        val attempts = linkedSetOf(
            title to artist,
            clean(title) to primaryArtist(artist),
        ).filter { it.first.isNotBlank() }
        var plainFallback: Lyrics? = null
        for ((t, a) in attempts) {
            val url = if (a.isBlank()) "https://lrclib.net/api/search?track_name=${enc(t)}"
            else "https://lrclib.net/api/search?track_name=${enc(t)}&artist_name=${enc(a)}"
            val r = pick(Net.get(url), durationMs, toleranceMs)
            if (r != null) {
                if (r.synced) return r
                if (plainFallback == null) plainFallback = r
            }
        }
        val q = "${clean(title)} ${primaryArtist(artist)}".trim()
        val r = pick(Net.get("https://lrclib.net/api/search?q=${enc(q)}"), durationMs, toleranceMs)
        if (r != null && r.synced) return r
        return plainFallback ?: r
    }

    /** "Song (feat. X) - Remastered 2011" -> "Song" */
    private fun clean(t: String): String =
        t.replace(Regex("\\s*[(\\[].*?[)\\]]"), "")
            .replace(Regex("\\s+-\\s+.*$"), "")
            .trim()
            .ifBlank { t }

    private fun primaryArtist(a: String): String =
        a.split(",", "&", " feat.", " ft.", " x ").first().trim().ifBlank { a }

    private fun pick(json: String?, durationMs: Long, toleranceMs: Long): Lyrics? {
        if (json == null) return null
        return try {
            val arr = JSONArray(json)
            var bestSynced: String? = null
            var bestScore = Double.MAX_VALUE
            var plain: String? = null
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val synced = o.str("syncedLyrics")
                val dur = o.optDouble("duration", 0.0) * 1000.0
                val score = if (durationMs > 0 && dur > 0) abs(dur - durationMs) else 0.0
                if (synced != null && score < bestScore) {
                    bestScore = score
                    bestSynced = synced
                }
                if (plain == null) plain = o.str("plainLyrics")
            }
            // Süre çok tutmuyorsa büyük ihtimalle başka bir sürüm/şarkı
            if (bestSynced != null && (durationMs <= 0 || bestScore < toleranceMs)) {
                val lines = parseLrc(bestSynced)
                if (lines.isNotEmpty()) return Lyrics(lines, true)
            }
            plain?.let { p ->
                Lyrics(p.lines().map { LyricLine(0, it.trim()) }, false)
            }
        } catch (e: Exception) {
            null
        }
    }

    fun parseLrc(s: String): List<LyricLine> {
        val tag = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
        val out = mutableListOf<LyricLine>()
        for (raw in s.lineSequence()) {
            val tags = tag.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val text = raw.replace(tag, "").trim()
            for (m in tags) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toDoubleOrNull() ?: continue
                out.add(LyricLine(min * 60_000 + (sec * 1000).toLong(), text))
            }
        }
        return out.sortedBy { it.timeMs }
    }
}
