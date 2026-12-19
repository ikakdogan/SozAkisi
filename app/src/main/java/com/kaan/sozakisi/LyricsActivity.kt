package com.kaan.sozakisi

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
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
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.kaan.sozakisi.databinding.ActivityLyricsBinding
import com.kaan.sozakisi.databinding.SheetWordBinding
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
 * yani kilidi açmadan bakabilir, kelimelere dokunabilirsiniz.
 */
class LyricsActivity : AppCompatActivity() {

    private data class Row(val root: LinearLayout, val en: TextView, val tr: TextView)

    private companion object {
        const val DIM = 0.32f
    }

    private lateinit var b: ActivityLyricsBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var db: WordDb
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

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
    private var lastArt: Bitmap? = null
    private var lastArtUri: String? = null

    // ---------------------------------------------------------------- yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        b = ActivityLyricsBinding.inflate(layoutInflater)
        setContentView(b.root)

        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        db = WordDb(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale.US
                ttsReady = true
            }
        }
        msm = getSystemService(MediaSessionManager::class.java)

        setupControls()
        applyKeepOn()
        b.scroll.setOnTouchListener { _, _ ->
            lastUserScroll = SystemClock.elapsedRealtime()
            false
        }
        b.scroll.post {
            // İlk ve son satır da ekranın ortasına gelebilsin
            val pad = b.scroll.height / 2
            b.lines.setPadding(b.lines.paddingLeft, pad, b.lines.paddingRight, pad)
        }
    }

    override fun onStart() {
        super.onStart()
        try {
            msm?.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent(), handler)
        } catch (e: SecurityException) {
            showMessage("Bildirim erişimi izni gerekli.\nUygulamanın ana ekranından izin verin.")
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

    // ---------------------------------------------------------------- kontroller

    private fun setupControls() {
        b.modeGroup.check(
            when (mode()) {
                1 -> b.modeEn.id
                2 -> b.modeTr.id
                else -> b.modeBoth.id
            }
        )
        b.modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val m = when (id) {
                b.modeEn.id -> 1
                b.modeTr.id -> 2
                else -> 0
            }
            prefs.edit().putInt(Prefs.MODE, m).apply()
            applyMode()
        }
        b.btnMinus.setOnClickListener { changeOffset(-500) }
        b.btnPlus.setOnClickListener { changeOffset(500) }
        b.btnKeepOn.setOnClickListener {
            val on = !prefs.getBoolean(Prefs.KEEP_ON, false)
            prefs.edit().putBoolean(Prefs.KEEP_ON, on).apply()
            applyKeepOn()
            Toast.makeText(
                this,
                if (on) "Ekran bu sayfada kapanmayacak" else "Ekran normal şekilde kapanır",
                Toast.LENGTH_SHORT
            ).show()
        }
        b.btnPool.setOnClickListener { startActivity(Intent(this, WordPoolActivity::class.java)) }
        updateOffsetLabel()
    }

    private fun mode(): Int = prefs.getInt(Prefs.MODE, 0)

    private fun applyMode() {
        val m = mode()
        for (r in rows) {
            r.en.visibility = if (m == 2) View.GONE else View.VISIBLE
            r.tr.visibility = if (m == 1 || r.tr.text.isNullOrBlank()) View.GONE else View.VISIBLE
            r.tr.textSize = if (m == 2) 26f else 18f
            r.tr.setTypeface(null, if (m == 2) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun applyKeepOn() {
        val on = prefs.getBoolean(Prefs.KEEP_ON, false)
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        b.btnKeepOn.alpha = if (on) 1f else 0.4f
    }

    private fun changeOffset(delta: Long) {
        offsetMs += delta
        updateOffsetLabel()
    }

    private fun updateOffsetLabel() {
        b.offsetText.text = String.format(Locale.US, if (offsetMs == 0L) "%.1fs" else "%+.1fs", offsetMs / 1000.0)
    }

    private fun showLoading(msg: String) {
        b.statusBox.visibility = View.VISIBLE
        b.progress.visibility = View.VISIBLE
        b.statusText.text = msg
    }

    private fun showMessage(msg: String) {
        b.statusBox.visibility = View.VISIBLE
        b.progress.visibility = View.GONE
        b.statusText.text = msg
    }

    private fun hideStatus() {
        b.statusBox.visibility = View.GONE
    }

    private fun note(msg: String?) {
        b.note.text = msg ?: ""
        b.note.visibility = if (msg.isNullOrBlank()) View.GONE else View.VISIBLE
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
            showMessage("Bildirim erişimi izni gerekli.\nUygulamanın ana ekranından izin verin.")
        }
    }

    private fun pickController(list: List<MediaController>) {
        val chosen = list.firstOrNull { it.packageName == SPOTIFY_PACKAGE }
            ?: list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        if (chosen != null && chosen.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(controllerCallback)
        controller = chosen
        if (chosen == null) {
            if (lyrics == null) showMessage("🎵\n\nSpotify'da bir şarkı çal,\nsözler burada akacak.")
            return
        }
        chosen.registerCallback(controllerCallback, handler)
        onMetadata(chosen.metadata)
    }

    private fun onMetadata(md: MediaMetadata?) {
        if (md == null) return
        setArt(md)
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
        b.songTitle.text = title
        b.songArtist.text = artist
        loadLyrics(title, artist, duration)
    }

    private fun setArt(md: MediaMetadata) {
        val bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (bmp != null) {
            applyArt(bmp)
            return
        }
        val uri = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: md.getString(MediaMetadata.METADATA_KEY_ART_URI)
        if (uri != null && uri.startsWith("http") && uri != lastArtUri) {
            lastArtUri = uri
            lifecycleScope.launch {
                val loaded = withContext(Dispatchers.IO) { Net.bitmap(uri) }
                if (loaded != null) applyArt(loaded)
            }
        }
    }

    private fun applyArt(bmp: Bitmap) {
        if (bmp === lastArt) return
        lastArt = bmp
        try {
            b.artThumb.setImageBitmap(bmp)
            val small = Bitmap.createScaledBitmap(bmp, 32, 32, true)
            b.bgArt.setImageBitmap(small)
            if (Build.VERSION.SDK_INT >= 31) {
                b.bgArt.setRenderEffect(RenderEffect.createBlurEffect(50f, 50f, Shader.TileMode.CLAMP))
            }
        } catch (e: Exception) {
            // kapak gösterilemezse varsayılan arka plan kalır
        }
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
        b.lines.removeAllViews()
        rows.clear()
        current = -1
        lyrics = null
        note(null)
        showLoading("Sözler aranıyor…")
        b.scroll.scrollTo(0, 0)
        loadJob = lifecycleScope.launch {
            val l = withContext(Dispatchers.IO) { LyricsRepository.find(title, artist, durationMs) }
            if (l == null) {
                showMessage("😕\n\nBu şarkının sözlerini bulamadım.\nBaşka bir şarkı deneyin.")
                return@launch
            }
            lyrics = l
            buildRows(l)
            hideStatus()
            note(if (l.synced) "Çeviri hazırlanıyor…" else "Bu şarkıda zamanlı söz yok; metin akmadan gösteriliyor.")
            try {
                Translator.translateLines(l.lines.map { it.text }) { i, t ->
                    rows.getOrNull(i)?.let { r ->
                        r.tr.text = t
                        if (mode() != 1) r.tr.visibility = View.VISIBLE
                    }
                }
                if (l.synced) note(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note("Çeviri yapılamadı. İnternet bağlantınızı kontrol edin.")
            }
        }
    }

    private fun buildRows(l: Lyrics) {
        val startAlpha = if (l.synced) DIM else 1f
        val white = ContextCompat.getColor(this, R.color.text)
        val yellow = ContextCompat.getColor(this, R.color.accent)
        l.lines.forEachIndexed { i, line ->
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, dp(12))
                alpha = startAlpha
            }
            val en = TextView(this).apply {
                textSize = 26f
                setTextColor(white)
                setTypeface(typeface, Typeface.BOLD)
                setLineSpacing(dp(2).toFloat(), 1f)
                text = clickableLine(line.text, i)
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = 0x33FFD166
            }
            val tr = TextView(this).apply {
                textSize = 18f
                setTextColor(yellow)
                setPadding(0, dp(4), 0, 0)
                visibility = View.GONE
            }
            root.addView(en)
            root.addView(tr)
            b.lines.addView(root)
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
                    ds.isUnderlineText = false
                }
            }, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private val tick = object : Runnable {
        override fun run() {
            updateCurrentLine()
            handler.postDelayed(this, 120)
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
        rows.getOrNull(current)?.root?.animate()?.alpha(DIM)?.setDuration(300)?.start()
        rows.getOrNull(idx)?.root?.animate()?.alpha(1f)?.setDuration(300)?.start()
        current = idx
        if (idx >= 0 && SystemClock.elapsedRealtime() - lastUserScroll > 3500) centerOn(idx)
    }

    private fun centerOn(i: Int) {
        val r = rows.getOrNull(i)?.root ?: return
        b.scroll.post {
            val y = r.top - b.scroll.height / 2 + r.height / 2
            b.scroll.smoothScrollTo(0, max(0, y))
        }
    }

    // ---------------------------------------------------------------- kelime kartı

    private fun onWord(raw: String, lineIndex: Int) {
        val word = raw.replace('’', '\'').lowercase(Locale.US)
        val line = lyrics?.lines?.getOrNull(lineIndex)?.text ?: ""
        val song = songLabel

        val s = SheetWordBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(s.root)

        s.wWord.text = word
        s.wIpa.text = ""
        s.wTr.text = "…"
        if (line.isNotBlank()) {
            s.wLine.text = "“$line”"
            s.wLine.visibility = View.VISIBLE
        }
        var removed = false
        s.wSpeak.setOnClickListener { speak(word, false) }
        s.wSlow.setOnClickListener { speak(word, true) }
        s.wRemove.setOnClickListener {
            removed = true
            lifecycleScope.launch(Dispatchers.IO) { db.remove(word) }
            s.wSaved.text = "Havuzdan çıkarıldı"
            s.wSaved.setTextColor(ContextCompat.getColor(this, R.color.text2))
            s.wRemove.visibility = View.GONE
        }
        dialog.show()

        lifecycleScope.launch {
            val trJob = async { runCatching { Translator.word(word) }.getOrNull() }
            val infoJob = async(Dispatchers.IO) { Dictionary.lookup(word) }
            val tr = trJob.await()
            val info = infoJob.await()

            s.wTr.text = tr?.main ?: "Çeviri bulunamadı"
            info?.ipa?.let { s.wIpa.text = it }
            if (tr != null && tr.alts.isNotEmpty()) {
                s.wAlts.text = tr.alts.joinToString("\n") { (pos, list) -> "$pos:  ${list.joinToString(", ")}" }
                s.wAlts.visibility = View.VISIBLE
            }
            val def = info?.definition
            if (def != null) {
                val pos = info?.partOfSpeech
                s.wDef.text = if (pos != null) "($pos) $def" else def
                s.wDef.visibility = View.VISIBLE
            }
            if (!removed) {
                withContext(Dispatchers.IO) {
                    db.addOrBump(word, tr?.main ?: "", info?.ipa ?: "", line, song)
                }
            }
        }
    }

    private fun speak(text: String, slow: Boolean) {
        if (!ttsReady) {
            Toast.makeText(this, "Seslendirme hazır değil", Toast.LENGTH_SHORT).show()
            return
        }
        tts.setSpeechRate(if (slow) 0.5f else 0.95f)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kelime")
    }
}
