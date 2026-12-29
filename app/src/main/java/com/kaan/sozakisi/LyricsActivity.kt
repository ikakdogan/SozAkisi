package com.kaan.sozakisi

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.graphics.RenderEffect
import android.graphics.Shader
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
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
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

    private data class Row(val root: LinearLayout, val en: TextView, val tr: TextView, val text: String)

    private companion object {
        const val DIM = 0.35f
        const val DIM_SCALE = 0.94f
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
    private var savedWords: Set<String> = emptySet()
    private var playerPkg: String? = null
    private var tickCount = 0
    private var captionMode = false
    private var seeking = false
    private var lastPlaying: Boolean? = null
    private var captionJob: Job? = null
    private var partialView: TextView? = null

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) prepareModelThenCapture()
        else showMessage("🎙\n\nCanlı altyazı için ses izni gerekiyor.\nİzin vermezsen çalan sesi yazıya dökemem.")
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, CaptionService::class.java)
                    .putExtra(CaptionService.EXTRA_CODE, r.resultCode)
                    .putExtra(CaptionService.EXTRA_DATA, data)
            )
            enterCaptionMode()
        } else {
            showMessage("🎙\n\nİzin verilmedi. Canlı altyazı için “Başlat”a basman gerekiyor.")
            b.btnStartCaption.visibility = View.VISIBLE
        }
    }
    private val lyricFont by lazy { ResourcesCompat.getFont(this, R.font.jakarta_extrabold) }
    private val trFont by lazy { ResourcesCompat.getFont(this, R.font.jakarta_semibold) }
    private val trFontBold by lazy { ResourcesCompat.getFont(this, R.font.jakarta_extrabold) }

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
        b.btnCaption.setOnClickListener { if (captionMode) stopCaptions() else startCaptions() }
        b.btnStartCaption.setOnClickListener { startCaptions() }
        if (CaptionBus.running.value) enterCaptionMode()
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

        // Müzik kontrolleri (Spotify / YouTube Music / YouTube)
        b.btnPrev.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            controller?.transportControls?.skipToPrevious()
        }
        b.btnNext.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            controller?.transportControls?.skipToNext()
        }
        b.btnPlay.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val c = controller ?: return@setOnClickListener
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
            else c.transportControls.play()
        }
        b.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) b.posText.text = fmt(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
                controller?.transportControls?.seekTo(sb.progress.toLong())
                lastUserScroll = 0L // sözler hemen yeni yere kaysın
            }
        })
    }

    private fun mode(): Int = prefs.getInt(Prefs.MODE, 0)

    private fun applyMode() {
        val m = mode()
        for (r in rows) {
            r.en.visibility = if (m == 2) View.GONE else View.VISIBLE
            r.tr.visibility = if (m == 1 || r.tr.text.isNullOrBlank()) View.GONE else View.VISIBLE
            r.tr.textSize = if (m == 2) 26f else 18f
            r.tr.typeface = if (m == 2) trFontBold else trFont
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
        // Önce o an çalan desteklenen uygulama (Spotify / YouTube Music / YouTube), sonra çalan herhangi biri
        fun playing(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING
        val chosen = list.firstOrNull { playing(it) && it.packageName in SUPPORTED_PLAYERS }
            ?: list.firstOrNull { playing(it) }
            ?: controller?.takeIf { cur -> list.any { it.sessionToken == cur.sessionToken } }
            ?: list.firstOrNull { it.packageName == SPOTIFY_PACKAGE }
            ?: list.firstOrNull { it.packageName in SUPPORTED_PLAYERS }
        if (chosen != null && chosen.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(controllerCallback)
        controller = chosen
        if (chosen == null) {
            if (lyrics == null) showMessage("🎵\n\nSpotify, YouTube Music ya da YouTube'da\nbir şarkı aç, sözler burada akacak.")
            return
        }
        playerPkg = chosen.packageName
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
        val track = TrackParser.parse(playerPkg, title, artist, duration)
        songLabel = if (track.artist.isBlank()) track.title else "${track.title} — ${track.artist}"
        b.songTitle.text = track.title
        val src = playerName(playerPkg)
        b.songArtist.text = listOfNotNull(track.artist.ifBlank { null }, src).joinToString("  ·  ")
        if (captionMode) return
        loadLyrics(track)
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
            // Spotify / Apple Music gibi: kapağın baskın renginden arka plan
            Palette.from(bmp).maximumColorCount(16).generate { p ->
                val base = ContextCompat.getColor(this, R.color.purple)
                val c = p?.getVibrantColor(p.getDominantColor(base)) ?: base
                val hsl = FloatArray(3)
                ColorUtils.colorToHSL(c, hsl)
                hsl[2] = hsl[2].coerceIn(0.18f, 0.32f)      // gözü yormayacak koyulukta
                hsl[1] = hsl[1].coerceAtMost(0.75f)
                val tint = ColorUtils.HSLToColor(hsl)
                b.rootFrame.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(tint, ContextCompat.getColor(this, R.color.bg))
                )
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

    private fun loadLyrics(track: Track) {
        loadJob?.cancel()
        b.lines.removeAllViews()
        rows.clear()
        current = -1
        lyrics = null
        note(null)
        b.btnStartCaption.visibility = View.GONE
        showLoading("Sözler aranıyor…")
        b.scroll.scrollTo(0, 0)
        loadJob = lifecycleScope.launch {
            savedWords = withContext(Dispatchers.IO) { db.wordSet() }
            val l = withContext(Dispatchers.IO) {
                LyricsRepository.find(track.title, track.artist, track.durationMs, track.toleranceMs)
            }
            if (l == null) {
                showMessage(
                    if (playerPkg == YOUTUBE_PACKAGE)
                        "🎬\n\nBu bir şarkı değil gibi.\nKonuşmaları canlı altyazıyla yazıya dökebilirim."
                    else "😕\n\nBu şarkının sözlerini bulamadım.\nİstersen çalan sesi canlı altyazıyla yazıya dökebilirim."
                )
                b.btnStartCaption.visibility = View.VISIBLE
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
        l.lines.forEach { line -> rows.add(makeRow(line.text, dimmed = l.synced)) }
        applyMode()
    }

    /** Bir söz/altyazı satırı: üstte İngilizce (kelimelere dokunulabilir), altta Türkçe. */
    private fun makeRow(text: String, dimmed: Boolean, index: Int = b.lines.childCount): Row {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            alpha = if (dimmed) DIM else 1f
            pivotX = 0f
            if (dimmed) { scaleX = DIM_SCALE; scaleY = DIM_SCALE }
        }
        val en = TextView(this).apply {
            textSize = 27f
            setTextColor(ContextCompat.getColor(this@LyricsActivity, R.color.text))
            typeface = lyricFont
            setLineSpacing(dp(2).toFloat(), 1f)
            this.text = clickableLine(text)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = 0x33FFD166
        }
        val tr = TextView(this).apply {
            textSize = 18f
            setTextColor(ContextCompat.getColor(this@LyricsActivity, R.color.accent))
            typeface = trFont
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
        }
        root.addView(en)
        root.addView(tr)
        b.lines.addView(root, index)
        return Row(root, en, tr, text)
    }

    private fun clickableLine(text: String): CharSequence {
        if (text.isBlank()) return "♪"
        val sp = SpannableString(text)
        val pink = ContextCompat.getColor(this, R.color.pink)
        Regex("[A-Za-z]+(?:['’][A-Za-z]+)?").findAll(text).forEach { m ->
            val w = m.value
            val saved = w.replace('’', '\'').lowercase(Locale.US) in savedWords
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    widget.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onWord(w, text)
                }

                override fun updateDrawState(ds: TextPaint) {
                    // Havuzdaki kelimeler pembe ve altı çizili: öğrendiklerini sözlerde gör
                    ds.isUnderlineText = saved
                    if (saved) ds.color = pink
                }
            }, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private val tick = object : Runnable {
        override fun run() {
            updateCurrentLine()
            updatePlayer()
            // Başka bir uygulamada müzik başlarsa ona geç (yaklaşık 3 sn'de bir kontrol)
            if (++tickCount % 25 == 0 && controller?.playbackState?.state != PlaybackState.STATE_PLAYING) {
                refreshSessions()
            }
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
        rows.getOrNull(current)?.root?.animate()?.alpha(DIM)?.scaleX(DIM_SCALE)?.scaleY(DIM_SCALE)?.setDuration(320)?.start()
        rows.getOrNull(idx)?.root?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)?.setDuration(320)?.start()
        current = idx
        if (idx >= 0 && SystemClock.elapsedRealtime() - lastUserScroll > 3500) centerOn(idx)
    }

    private fun updatePlayer() {
        val c = controller
        if (c == null) {
            b.player.visibility = View.GONE
            return
        }
        b.player.visibility = View.VISIBLE
        val st = c.playbackState
        val playing = st?.state == PlaybackState.STATE_PLAYING
        if (playing != lastPlaying) {
            lastPlaying = playing
            b.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        }
        val actions = st?.actions ?: 0L
        b.btnPrev.alpha = if ((actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L || actions == 0L) 1f else 0.35f
        b.btnNext.alpha = if ((actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L || actions == 0L) 1f else 0.35f

        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        b.seek.isEnabled = dur > 0 && (actions == 0L || (actions and PlaybackState.ACTION_SEEK_TO) != 0L)
        if (dur > 0) {
            if (b.seek.max != dur.toInt()) b.seek.max = dur.toInt()
            b.durText.text = fmt(dur)
        } else {
            b.durText.text = "--:--"
        }
        if (!seeking) {
            val pos = (position(c) - offsetMs).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
            b.seek.progress = pos.toInt()
            b.posText.text = fmt(pos)
        }
    }

    private fun fmt(ms: Long): String {
        val t = ms / 1000
        return if (t >= 3600) String.format(Locale.US, "%d:%02d:%02d", t / 3600, (t / 60) % 60, t % 60)
        else String.format(Locale.US, "%d:%02d", t / 60, t % 60)
    }

    private fun centerOn(i: Int) {
        val r = rows.getOrNull(i)?.root ?: return
        b.scroll.post {
            val y = r.top - b.scroll.height / 2 + r.height / 2
            b.scroll.smoothScrollTo(0, max(0, y))
        }
    }

    // ---------------------------------------------------------------- kelime kartı

    private fun onWord(raw: String, line: String) {
        val word = raw.replace('’', '\'').lowercase(Locale.US)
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
            savedWords = savedWords - word
            refreshHighlights()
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
                if (word !in savedWords) {
                    savedWords = savedWords + word
                    refreshHighlights()
                }
            }
        }
    }

    private fun refreshHighlights() {
        rows.forEach { r -> r.en.text = clickableLine(r.text) }
    }

    // ---------------------------------------------------------------- canlı altyazı (konuşma videoları)

    private fun startCaptions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) prepareModelThenCapture() else permLauncher.launch(missing.toTypedArray())
    }

    private fun prepareModelThenCapture() {
        b.btnStartCaption.visibility = View.GONE
        if (VoskModel.isReady(this)) {
            askProjection()
            return
        }
        showLoading("Konuşma tanıma modeli indiriliyor…\n(bir kereye mahsus, ~40 MB)")
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                VoskModel.download(this@LyricsActivity) { pct ->
                    runOnUiThread { b.statusText.text = "Konuşma tanıma modeli indiriliyor… %$pct\n(bir kereye mahsus, ~40 MB)" }
                }
            }
            if (ok) askProjection() else {
                showMessage("Model indirilemedi.\nİnternet bağlantını kontrol edip tekrar dene.")
                b.btnStartCaption.visibility = View.VISIBLE
            }
        }
    }

    private fun askProjection() {
        showMessage("🎙\n\nAçılan pencerede “Tüm ekran”ı seçip “Başlat”a bas.\nEkranın görüntüsü kaydedilmez; sadece çalan ses yazıya dökülür.")
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    private fun stopCaptions() {
        CaptionService.stop(this)
        exitCaptionMode()
    }

    private fun enterCaptionMode() {
        if (captionMode) return
        captionMode = true
        loadJob?.cancel()
        lyrics = null
        rows.clear()
        current = -1
        b.lines.removeAllViews()
        hideStatus()
        b.btnStartCaption.visibility = View.GONE
        b.btnCaption.alpha = 1f
        b.btnCaption.text = "⏹"
        note("🎙 Canlı altyazı açık: çalan ses yazıya dökülüyor. Durdurmak için ⏹")
        if (!CaptionBus.running.value) CaptionBus.clear()
        lifecycleScope.launch { savedWords = withContext(Dispatchers.IO) { db.wordSet() } }

        partialView = TextView(this).apply {
            textSize = 22f
            typeface = trFont
            setTextColor(ContextCompat.getColor(this@LyricsActivity, R.color.text3))
            setPadding(0, dp(12), 0, dp(12))
        }
        b.lines.addView(partialView)

        captionJob?.cancel()
        captionJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { CaptionBus.lines.collect { renderCaptions(it) } }
                launch {
                    CaptionBus.partial.collect { p ->
                        partialView?.text = if (p.isBlank()) "" else "$p…"
                        if (p.isNotBlank()) scrollToBottom()
                    }
                }
                launch {
                    var wasRunning = CaptionBus.running.value
                    CaptionBus.running.collect { r ->
                        if (wasRunning && !r && captionMode) exitCaptionMode()
                        wasRunning = r
                    }
                }
                launch {
                    CaptionBus.silent.collect { quiet ->
                        if (!captionMode) return@collect
                        note(
                            if (quiet) "Ses gelmiyor. Video oynuyor mu? (YouTube Premium yoksa YouTube'u küçük pencerede açık tut.)"
                            else "🎙 Canlı altyazı açık: çalan ses yazıya dökülüyor. Durdurmak için ⏹"
                        )
                    }
                }
                launch {
                    CaptionBus.status.collect { st -> if (st != null && captionMode) note(st) }
                }
            }
        }
    }

    private fun renderCaptions(all: List<String>) {
        if (all.size < rows.size) {
            rows.forEach { b.lines.removeView(it.root) }
            rows.clear()
        }
        val white = rows.size
        for (i in white until all.size) {
            rows.lastOrNull()?.root?.animate()?.alpha(0.55f)?.setDuration(250)?.start()
            val idx = b.lines.indexOfChild(partialView).let { if (it < 0) b.lines.childCount else it }
            val r = makeRow(all[i], dimmed = false, index = idx)
            rows.add(r)
            applyMode()
            lifecycleScope.launch {
                runCatching {
                    Translator.translateLines(listOf(r.text)) { _, t ->
                        r.tr.text = t
                        if (mode() != 1) r.tr.visibility = View.VISIBLE
                    }
                }
            }
        }
        if (all.size > white) scrollToBottom()
    }

    private fun scrollToBottom() {
        if (SystemClock.elapsedRealtime() - lastUserScroll < 3500) return
        b.scroll.post {
            val target = (partialView?.bottom ?: b.lines.height) - b.scroll.height / 2
            b.scroll.smoothScrollTo(0, max(0, target))
        }
    }

    private fun exitCaptionMode() {
        if (!captionMode) return
        captionMode = false
        captionJob?.cancel()
        captionJob = null
        partialView = null
        b.btnCaption.text = "🎙"
        note(null)
        trackKey = null
        rows.clear()
        b.lines.removeAllViews()
        refreshSessions()
        controller?.metadata?.let { onMetadata(it) }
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
