package com.kaan.sozakisi

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await
import org.json.JSONArray

/** Google ML Kit ile telefonun içinde, ücretsiz İngilizce -> Türkçe çeviri. İlk seferde ~30 MB model iner. */
object Translator {
    private val client by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.TURKISH)
                .build()
        )
    }

    @Volatile
    private var ready = false

    suspend fun ensure() {
        if (ready) return
        client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        ready = true
    }

    suspend fun translate(text: String): String {
        ensure()
        return client.translate(text).await()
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
