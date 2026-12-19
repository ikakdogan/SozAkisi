package com.kaan.sozakisi

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.math.min

data class WordTr(val main: String?, val alts: List<Pair<String, List<String>>>)

/**
 * İngilizce -> Türkçe çeviri.
 * 1) Önce Google Çeviri'nin herkese açık adresi (hızlı, kelimede birden çok anlam verir).
 * 2) Olmazsa telefonun içindeki ML Kit modeli (ilk seferde ~30 MB iner).
 */
object Translator {

    // ---------------------------------------------------------------- online

    private fun gtx(text: String, dict: Boolean): JSONArray? {
        val dt = if (dict) "&dt=t&dt=bd" else "&dt=t"
        val body = Net.post(
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=tr&ie=UTF-8&oe=UTF-8$dt",
            "q=" + enc(text)
        ) ?: return null
        return try { JSONArray(body) } catch (e: Exception) { null }
    }

    private fun joined(arr: JSONArray): String? {
        val segs = arr.optJSONArray(0) ?: return null
        val sb = StringBuilder()
        for (i in 0 until segs.length()) {
            val s = segs.optJSONArray(i) ?: continue
            if (!s.isNull(0)) sb.append(s.optString(0))
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }

    // ---------------------------------------------------------------- ML Kit (yedek)

    private val mlkit by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.TURKISH)
                .build()
        )
    }

    @Volatile
    private var mlReady = false

    private suspend fun ml(text: String): String {
        if (!mlReady) {
            mlkit.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            mlReady = true
        }
        return mlkit.translate(text).await()
    }

    // ---------------------------------------------------------------- dışarıya açık

    /**
     * Şarkı satırlarını çevirir. Her satır hazır oldukça [onLine] çağrılır (ana iş parçacığında).
     * Hiçbir yöntem çalışmazsa hata fırlatır.
     */
    suspend fun translateLines(lines: List<String>, onLine: (Int, String) -> Unit) {
        val idx = lines.indices.filter { lines[it].isNotBlank() }
        if (idx.isEmpty()) return

        // 1) Tüm sözler tek istekte
        val first = withContext(Dispatchers.IO) { gtx(idx.joinToString("\n") { lines[it] }, false) }
        if (first != null) {
            val parts = joined(first)?.split("\n")?.map { it.trim() }
            if (parts != null && parts.size == idx.size) {
                idx.forEachIndexed { k, i -> onLine(i, parts[k]) }
                return
            }
            // Satır sayısı tutmadıysa satır satır, yine online
            for (i in idx) {
                val t = withContext(Dispatchers.IO) { gtx(lines[i], false)?.let { joined(it) } }
                onLine(i, t ?: ml(lines[i]))
            }
            return
        }

        // 2) İnternet çeviri adresine ulaşılamadı: telefondaki model
        for (i in idx) onLine(i, ml(lines[i]))
    }

    /** Tek kelime: ana anlam + türüne göre diğer anlamlar (isim, fiil...). */
    suspend fun word(w: String): WordTr {
        val arr = withContext(Dispatchers.IO) { gtx(w, true) }
        if (arr != null) {
            val main = joined(arr)
            val alts = mutableListOf<Pair<String, List<String>>>()
            val bd = arr.optJSONArray(1)
            if (bd != null) {
                for (i in 0 until bd.length()) {
                    val e = bd.optJSONArray(i) ?: continue
                    val terms = e.optJSONArray(1) ?: continue
                    val list = (0 until min(terms.length(), 6))
                        .map { terms.optString(it) }
                        .filter { it.isNotBlank() }
                    if (list.isNotEmpty()) alts.add(posTr(e.optString(0)) to list)
                }
            }
            if (main != null) return WordTr(main, alts)
        }
        return WordTr(runCatching { ml(w) }.getOrNull(), emptyList())
    }

    private fun posTr(p: String): String = when (p.lowercase()) {
        "noun" -> "isim"
        "verb" -> "fiil"
        "adjective" -> "sıfat"
        "adverb" -> "zarf"
        "pronoun" -> "zamir"
        "preposition" -> "edat"
        "conjunction" -> "bağlaç"
        "interjection" -> "ünlem"
        "abbreviation" -> "kısaltma"
        "phrase" -> "deyim"
        else -> p
    }
}

data class WordInfo(val ipa: String?, val partOfSpeech: String?, val definition: String?)

/** Okunuş (IPA) ve İngilizce tanım için ücretsiz sözlük: dictionaryapi.dev */
object Dictionary {
    fun lookup(word: String): WordInfo? {
        val json = Net.get("https://api.dictionaryapi.dev/api/v2/entries/en/${enc(word)}") ?: return null
        return try {
            val o = JSONArray(json).getJSONObject(0)
            var ipa = o.str("phonetic")
            if (ipa == null) {
                val ph = o.optJSONArray("phonetics")
                if (ph != null) {
                    for (i in 0 until ph.length()) {
                        val t = ph.optJSONObject(i)?.str("text")
                        if (t != null) { ipa = t; break }
                    }
                }
            }
            val m = o.optJSONArray("meanings")?.optJSONObject(0)
            val pos = m?.str("partOfSpeech")
            val def = m?.optJSONArray("definitions")?.optJSONObject(0)?.str("definition")
            WordInfo(ipa, pos, def)
        } catch (e: Exception) {
            null
        }
    }
}
