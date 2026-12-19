package com.kaan.sozakisi

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Dokunduğunuz kelimelerin toplandığı havuz. Dokun: dinle. Uzun bas: sil. */
class WordPoolActivity : AppCompatActivity() {

    private lateinit var db: WordDb
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private lateinit var countView: TextView
    private var items: List<Word> = emptyList()

    private class VH(
        root: LinearLayout,
        val word: TextView,
        val tr: TextView,
        val context: TextView,
    ) : RecyclerView.ViewHolder(root)

    private val adapter = object : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT
                )
            }
            val w = TextView(ctx).apply {
                setTextColor(Color.WHITE)
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
            }
            val tr = TextView(ctx).apply {
                setTextColor(Color.parseColor("#FFD166"))
                textSize = 16f
            }
            val c = TextView(ctx).apply {
                setTextColor(Color.parseColor("#8A8A90"))
                textSize = 13f
                setPadding(0, dp(4), 0, 0)
            }
            root.addView(w)
            root.addView(tr)
            root.addView(c)
            return VH(root, w, tr, c)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val it = items[position]
            h.word.text = if (it.ipa.isNotBlank()) "${it.word}   ${it.ipa}" else it.word
            h.tr.text = it.tr.ifBlank { "—" }
            val times = if (it.count > 1) "  ·  ${it.count} kez baktın" else ""
            h.context.text = buildString {
                if (it.line.isNotBlank()) append("“").append(it.line).append("”\n")
                append(it.song).append(times)
            }
            h.itemView.setOnClickListener { _ -> speak(it.word) }
            h.itemView.setOnLongClickListener { _ ->
                confirmDelete(it.word)
                true
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        db = WordDb(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.US
                ttsReady = true
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(28), 0, 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        val title = TextView(this).apply {
            text = "Kelime Havuzu"
            setTextColor(Color.WHITE)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        }
        countView = TextView(this).apply {
            setTextColor(Color.LTGRAY)
            textSize = 14f
            setPadding(dp(10), 0, 0, 0)
        }
        val spacer = android.view.View(this)
        val export = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Dışa aktar"
            isAllCaps = false
            setOnClickListener { exportCsv() }
        }
        header.addView(title)
        header.addView(countView)
        header.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(export)
        root.addView(header)

        val hint = TextView(this).apply {
            text = "Dokun: dinle  ·  Uzun bas: sil"
            setTextColor(Color.parseColor("#8EC5FF"))
            textSize = 13f
            setPadding(dp(16), 0, dp(16), dp(6))
        }
        root.addView(hint)

        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@WordPoolActivity)
            adapter = this@WordPoolActivity.adapter
        }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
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
            val all = withContext(Dispatchers.IO) { db.all() }
            items = all
            countView.text = "${all.size} kelime"
            @Suppress("NotifyDataSetChanged")
            adapter.notifyDataSetChanged()
        }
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
        if (items.isEmpty()) return
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val csv = buildString {
            append("kelime,turkce,okunus,satir,sarki,kac_kez\n")
            for (w in items) {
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
