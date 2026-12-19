package com.kaan.sozakisi

import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kaan.sozakisi.databinding.ActivityPoolBinding
import com.kaan.sozakisi.databinding.ItemWordBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Dokunduğunuz kelimelerin toplandığı havuz. Dokun: dinle. Uzun bas: sil. */
class WordPoolActivity : AppCompatActivity() {

    private lateinit var b: ActivityPoolBinding
    private lateinit var db: WordDb
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private var all: List<Word> = emptyList()
    private var shown: List<Word> = emptyList()

    private class VH(val v: ItemWordBinding) : RecyclerView.ViewHolder(v.root)

    private val adapter = object : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemWordBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(h: VH, position: Int) {
            val w = shown[position]
            h.v.iWord.text = w.word
            h.v.iIpa.text = w.ipa
            h.v.iTr.text = w.tr.ifBlank { "—" }
            h.v.iCount.text = "${w.count}×"
            h.v.iCount.visibility = if (w.count > 1) View.VISIBLE else View.GONE
            h.v.iLine.text = if (w.line.isNotBlank()) "“${w.line}”" else ""
            h.v.iLine.visibility = if (w.line.isNotBlank()) View.VISIBLE else View.GONE
            h.v.iSong.text = w.song
            h.v.root.setOnClickListener { speak(w.word) }
            h.v.root.setOnLongClickListener {
                confirmDelete(w.word)
                true
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        b = ActivityPoolBinding.inflate(layoutInflater)
        setContentView(b.root)
        db = WordDb(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.US
                ttsReady = true
            }
        }
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.search.doAfterTextChanged { filter() }
        b.btnExport.setOnClickListener { exportCsv() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onDestroy() {
        runCatching { tts.shutdown() }
        super.onDestroy()
    }

    private fun load() {
        lifecycleScope.launch {
            all = withContext(Dispatchers.IO) { db.all() }
            b.countText.text = "${all.size} kelime  ·  dokun: dinle, uzun bas: sil"
            filter()
        }
    }

    private fun filter() {
        val q = b.search.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        shown = if (q.isEmpty()) all else all.filter {
            it.word.contains(q) || it.tr.lowercase(Locale.ROOT).contains(q)
        }
        @Suppress("NotifyDataSetChanged")
        adapter.notifyDataSetChanged()
        b.empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        if (all.isNotEmpty() && shown.isEmpty()) b.empty.text = "Bu aramaya uyan kelime yok."
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        tts.setSpeechRate(0.85f)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "havuz")
    }

    private fun confirmDelete(word: String) {
        AlertDialog.Builder(this)
            .setTitle(word)
            .setMessage("Bu kelimeyi havuzdan silelim mi?")
            .setPositiveButton("Sil") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { db.remove(word) }
                    load()
                }
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun exportCsv() {
        if (all.isEmpty()) return
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val csv = buildString {
            append("kelime,turkce,okunus,satir,sarki,kac_kez\n")
            for (w in all) {
                append(listOf(q(w.word), q(w.tr), q(w.ipa), q(w.line), q(w.song), w.count.toString()).joinToString(","))
                append('\n')
            }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Kelime havuzum")
            putExtra(Intent.EXTRA_TEXT, csv)
        }
        startActivity(Intent.createChooser(send, "Kelime havuzunu paylaş"))
    }
}
