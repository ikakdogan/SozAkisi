package com.kaan.sozakisi

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max

/**
 * Sözlerin aktığı ekran. Kilit ekranının ÜSTÜNDE de görünür (showWhenLocked),
 * yani telefonun kilidini açmadan bakabilir, kelimelere dokunabilirsiniz.
 */
class LyricsActivity : AppCompatActivity() {

    private data class Row(val root: LinearLayout, val en: TextView, val tr: TextView)

    private val enActive = Color.WHITE
    private val enDim = Color.parseColor("#7A7A80")
    private val trActive = Color.parseColor("#FFD166")
    private val trDim = Color.parseColor("#5E5A50")

    private lateinit var prefs: SharedPreferences
    private lateinit var db: WordDb
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    private lateinit var titleView: TextView
    private lateinit var statusView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var container: LinearLayout
    private lateinit var modeBtn: MaterialButton
    private lateinit var keepOnBtn: MaterialButton
    private lateinit var offsetView: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var trackKey: String? = null
    private var songLabel = ""
    private var lyrics: Lyrics? = null
    private val rows = mutableListOf<Row>()
    private var current = -1
    private var offsetMs = 0L
    private var lastUserScroll = 0L
    private var loadJob: Job? = null

    // ---------------------------------------------------------------- yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        db = WordDb(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.US
                ttsReady = true
            }
        }
        msm = getSystemService(MediaSessionManager::class.java)
        buildUi()
        applyKeepOn()
    }

    override fun onStart() {
        super.onStart()
        try {
            msm?.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent(), handler)
        } catch (e: SecurityException) {
            showStatus("Bildirim erişimi izni gerekli. Uygulamanın ana ekranından izin verin.")
        }
        refreshSessions()
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        runCatching { msm?.removeOnActiveSessionsChangedListener(sessionsListener) }
        super.onStop()
    }

    override fun onDestroy() {
        controller?.unregisterCallback(controllerCallback)
        runCatching { tts.shutdown() }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- arayüz

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E0E10"))
            setPadding(dp(16), dp(28), dp(16), dp(8))
        }

        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 2
            text = "Spotify'da bir şarkı açın"
        }
        root.addView(titleView)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        modeBtn = smallBtn(modeLabel()) { cycleMode() }
        val minus = smallBtn("−½") { changeOffset(-500) }
        offsetView = TextView(this).apply {
            setTextColor(Color.LTGRAY)
            textSize = 12f
            setPadding(dp(4), 0, dp(4), 0)
        }
        val plus = smallBtn("+½") { changeOffset(500) }
        keepOnBtn = smallBtn("") { toggleKeepOn() }
        val pool = smallBtn("Havuz") { startActivity(Intent(this, WordPoolActivity::class.java)) }
        listOf(modeBtn, minus, offsetView, plus, keepOnBtn, pool).forEach { bar.addView(it) }
        root.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
        })
        updateOffsetLabel()

        statusView = TextView(this).apply {
            setTextColor(Color.parseColor("#8EC5FF"))
            textSize = 14f
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(statusView)

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(container)
            setOnTouchListener { _, _ ->
                lastUserScroll = SystemClock.elapsedRealtime()
                false
            }
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        scroll.post {
            // İlk ve son satır da ekranın ortasına gelebilsin diye boşluk
            val pad = scroll.height / 2
            container.setPadding(0, pad, 0, pad)
        }
    }

    private fun smallBtn(label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)
            ).apply { marginEnd = dp(6) }
            setOnClickListener { onClick() }
        }

    private fun mode(): Int = prefs.getInt(Prefs.MODE, 0)

    private fun modeLabel(): String = when (mode()) {
        1 -> "EN"
        2 -> "TR"
        else -> "EN+TR"
    }

    private fun cycleMode() {
        prefs.edit().putInt(Prefs.MODE, (mode() + 1) % 3).apply()
        modeBtn.text = modeLabel()
        applyMode()
    }

    private fun applyMode() {
        val m = mode()
        for (r in rows) {
            r.en.visibility = if (m == 2) View.GONE else View.VISIBLE
            r.tr.visibility = if (m == 1) View.GONE else View.VISIBLE
            r.tr.textSize = if (m == 2) 22f else 16f
        }
    }

    private fun applyKeepOn() {
        val on = prefs.getBoolean(Prefs.KEEP_ON, false)
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        keepOnBtn.text = if (on) "Ekran: açık" else "Ekran: normal"
    }

    private fun toggleKeepOn() {
        prefs.edit().putBoolean(Prefs.KEEP_ON, !prefs.getBoolean(Prefs.KEEP_ON, false)).apply()
        applyKeepOn()
    }

    private fun changeOffset(delta: Long) {
        offsetMs += delta
        updateOffsetLabel()
    }

    private fun updateOffsetLabel() {
        offsetView.text = if (offsetMs == 0L) "0 sn" else String.format(Locale.US, "%+.1f sn", offsetMs / 1000.0)
    }

    private fun showStatus(msg: String) {
        statusView.text = msg
        statusView.visibility = if (msg.isBlank()) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- Spotify takibi

    private fun listenerComponent() = ComponentName(this, MediaListenerService::class.java)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pickController(list ?: emptyList())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            onMetadata(metadata)
        }

        override fun onSessionDestroyed() {
            controller = null
            refreshSessions()
        }
    }

    private fun refreshSessions() {
        val m = msm ?: return
        try {
            pickController(m.getActiveSessions(listenerComponent()))
        } catch (e: SecurityException) {
            showStatus("Bildirim erişimi izni gerekli. Uygulamanın ana ekranından izin verin.")
        }
    }

    private fun pickController(list: List<MediaController>) {
        // Önce Spotify, yoksa o an çalan herhangi bir müzik uygulaması
        val chosen = list.firstOrNull { it.packageName == SPOTIFY_PACKAGE }
            ?: list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        if (chosen != null && chosen.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(controllerCallback)
        controller = chosen
        if (chosen == null) {
            showStatus("Spotify'da bir şarkı çalın, sözler burada akacak.")
            return
        }
        chosen.registerCallback(controllerCallback, handler)
        onMetadata(chosen.metadata)
    }

    private fun onMetadata(md: MediaMetadata?) {
        if (md == null) return
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val key = "$artist|$title"
        if (key == trackKey) return
        trackKey = key
        offsetMs = 0
        updateOffsetLabel()
        songLabel = if (artist.isBlank()) title else "$title — $artist"
        titleView.text = songLabel
        loadLyrics(title, artist, duration)
    }

    private fun position(c: MediaController): Long {
        val s = c.playbackState ?: return 0
        var p = s.position
        if (s.state == PlaybackState.STATE_PLAYING) {
            p += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        return p + offsetMs
    }

    // ---------------------------------------------------------------- sözler

    private fun loadLyrics(title: String, artist: String, durationMs: Long) {
        loadJob?.cancel()
        container.removeAllViews()
        rows.clear()
        current = -1
        lyrics = null
        showStatus("Sözler aranıyor…")
        loadJob = lifecycleScope.launch {
            val l = withContext(Dispatchers.IO) { LyricsRepository.find(title, artist, durationMs) }
            if (l == null) {
                showStatus("Bu şarkı için söz bulunamadı.")
                return@launch
            }
            lyrics = l
            buildRows(l)
            showStatus(if (l.synced) "Çeviri hazırlanıyor…" else "Zamanlı söz yok, metin akmadan gösteriliyor.")
            try {
                Translator.ensure()
                l.lines.forEachIndexed { i, line ->
                    if (line.text.isNotBlank()) {
                        val t = Translator.translate(line.text)
                        rows.getOrNull(i)?.tr?.text = t
                    }
                }
                if (l.synced) showStatus("")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatus("Türkçe çeviri modeli indirilemedi. İnterneti kontrol edin (ilk seferde ~30 MB iner).")
            }
        }
    }

    private fun buildRows(l: Lyrics) {
        val unsynced = !l.synced
        l.lines.forEachIndexed { i, line ->
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            val en = TextView(this).apply {
                textSize = 22f
                setTextColor(if (unsynced) enActive else enDim)
                text = clickableLine(line.text, i)
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
            }
            val tr = TextView(this).apply {
                textSize = 16f
                setTextColor(if (unsynced) trActive else trDim)
                setPadding(0, dp(2), 0, 0)
            }
            root.addView(en)
            root.addView(tr)
            container.addView(root)
            rows.add(Row(root, en, tr))
        }
        applyMode()
    }

    private fun clickableLine(text: String, lineIndex: Int): CharSequence {
        if (text.isBlank()) return "♪"
        val sp = SpannableString(text)
        Regex("[A-Za-z]+(?:['’][A-Za-z]+)?").findAll(text).forEach { m ->
            val w = m.value
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    onWord(w, lineIndex)
                }

                override fun updateDrawState(ds: TextPaint) {
                    ds.isUnderlineText = false // satırın rengini koru, link gibi görünmesin
                }
            }, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private val tick = object : Runnable {
        override fun run() {
            updateCurrentLine()
            handler.postDelayed(this, 150)
        }
    }

    private fun updateCurrentLine() {
        val l = lyrics ?: return
        if (!l.synced || rows.isEmpty()) return
        val c = controller ?: return
        val pos = position(c)
        var idx = -1
        var lo = 0
        var hi = l.lines.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (l.lines[mid].timeMs <= pos) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (idx == current) return
        setActive(current, false)
        setActive(idx, true)
        current = idx
        if (idx >= 0 && SystemClock.elapsedRealtime() - lastUserScroll > 3000) centerOn(idx)
    }

    private fun setActive(i: Int, active: Boolean) {
        val r = rows.getOrNull(i) ?: return
        r.en.setTextColor(if (active) enActive else enDim)
        r.tr.setTextColor(if (active) trActive else trDim)
        r.en.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun centerOn(i: Int) {
        val r = rows.getOrNull(i)?.root ?: return
        scroll.post {
            val y = r.top - scroll.height / 2 + r.height / 2
            scroll.smoothScrollTo(0, max(0, y))
        }
    }

    // ---------------------------------------------------------------- kelimeye dokununca

    private fun onWord(raw: String, lineIndex: Int) {
        val word = raw.replace('’', '\'').lowercase(Locale.US)
        val line = lyrics?.lines?.getOrNull(lineIndex)?.text ?: ""
        val song = songLabel

        val body = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            setPadding(dp(24), dp(8), dp(24), dp(4))
            text = "Bakılıyor…"
        }
        var slow = false
        var removed = false
        val dialog = AlertDialog.Builder(this)
            .setTitle(word)
            .setView(body)
            .setPositiveButton("Tamam", null)
            .setNeutralButton("Dinle", null)
            .setNegativeButton("Havuzdan çıkar") { _, _ ->
                removed = true
                lifecycleScope.launch(Dispatchers.IO) { db.remove(word) }
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                speak(word, slow)
                slow = !slow // ikinci basışta yavaş okur
            }
        }
        dialog.show()

        lifecycleScope.launch {
            val trJob = async { runCatching { Translator.translate(word) }.getOrNull() }
            val infoJob = async(Dispatchers.IO) { Dictionary.lookup(word) }
            val tr = trJob.await()
            val info = infoJob.await()
            body.text = buildString {
                append("🇹🇷  ").append(tr ?: "(çeviri yok – internet?)")
                info?.ipa?.let { append("\n🔊  ").append(it) }
                info?.partOfSpeech?.let { append("\n📘  ").append(it) }
                info?.definition?.let { append("\n\n").append(it) }
                if (line.isNotBlank()) append("\n\n“").append(line).append("”")
                append("\n\n✓ Kelime havuzuna eklendi")
            }
            if (!removed) {
                withContext(Dispatchers.IO) {
                    db.addOrBump(word, tr ?: "", info?.ipa ?: "", line, song)
                }
            }
        }
    }

    private fun speak(text: String, slow: Boolean) {
        if (!ttsReady) return
        tts.setSpeechRate(if (slow) 0.55f else 0.95f)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kelime")
    }
}
