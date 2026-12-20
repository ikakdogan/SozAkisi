package com.kaan.sozakisi

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import kotlin.math.abs
import kotlin.math.max

/**
 * Telefonda çalan sesi (YouTube, podcast...) yakalayıp telefonun içinde yazıya döker.
 * Android'in kendi Canlı Altyazı özelliğinin kullandığı AudioPlaybackCapture API'si ile çalışır.
 */
class CaptionService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "dur"
        private const val CHANNEL = "altyazi"
        private const val RATE = 16000

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, CaptionService::class.java).setAction(ACTION_STOP))
        }
    }

    private var projection: MediaProjection? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        startForegroundNow()
        if (running) return START_NOT_STICKY

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        }
        val mp = try {
            data?.let { getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, it) }
        } catch (e: Exception) {
            null
        }
        if (mp == null) {
            CaptionBus.status.value = "Ses yakalama izni alınamadı."
            shutdown()
            return START_NOT_STICKY
        }
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                shutdown()
            }
        }, Handler(Looper.getMainLooper()))
        projection = mp
        startCapture(mp)
        return START_NOT_STICKY
    }

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Canlı altyazı", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, LyricsActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, CaptionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_mono)
            .setContentTitle("Canlı altyazı açık")
            .setContentText("Çalan ses yazıya dökülüyor")
            .setContentIntent(open)
            .addAction(0, "Durdur", stopPi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(7, n)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCapture(mp: MediaProjection) {
        if (!VoskModel.isReady(this)) {
            CaptionBus.status.value = "Konuşma tanıma modeli bulunamadı."
            shutdown()
            return
        }
        val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(max(minBuf, RATE * 2))
                .setAudioPlaybackCaptureConfig(cfg)
                .build()
        } catch (e: Exception) {
            null
        }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            CaptionBus.status.value = "Ses kaydı başlatılamadı. Mikrofon iznini kontrol edin."
            rec?.release()
            shutdown()
            return
        }

        running = true
        CaptionBus.running.value = true
        CaptionBus.status.value = null
        worker = Thread {
            var model: Model? = null
            var recog: Recognizer? = null
            try {
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                model = Model(VoskModel.dir(this).absolutePath)
                recog = Recognizer(model, RATE.toFloat())
                rec.startRecording()
                val buf = ByteArray(4096)
                var silentMs = 0L
                var lastPartial = ""
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue

                    // Tamamen sessizlik: uygulama ses yakalamaya izin vermiyor ya da video duraklatıldı
                    var peak = 0
                    var i = 0
                    while (i + 1 < n) {
                        val s = ((buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                        val a = abs(s)
                        if (a > peak) peak = a
                        i += 2
                    }
                    silentMs = if (peak < 8) silentMs + n * 1000L / (RATE * 2) else 0L
                    val isSilent = silentMs > 8000
                    if (CaptionBus.silent.value != isSilent) CaptionBus.silent.value = isSilent

                    if (recog.acceptWaveForm(buf, n)) {
                        CaptionBus.addFinal(JSONObject(recog.result).optString("text"))
                        lastPartial = ""
                        CaptionBus.partial.value = ""
                    } else {
                        val p = JSONObject(recog.partialResult).optString("partial").trim()
                        if (p.split(' ').size >= 16) {
                            // Durmadan konuşulursa satırı böl, okunabilir kalsın
                            CaptionBus.addFinal(JSONObject(recog.finalResult).optString("text"))
                            lastPartial = ""
                            CaptionBus.partial.value = ""
                        } else if (p != lastPartial) {
                            lastPartial = p
                            CaptionBus.partial.value = p
                        }
                    }
                }
            } catch (e: Throwable) {
                CaptionBus.status.value = "Altyazı motoru durdu: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                runCatching { rec.stop() }
                runCatching { rec.release() }
                runCatching { recog?.close() }
                runCatching { model?.close() }
            }
        }.apply {
            name = "altyazi"
            start()
        }
    }

    private fun shutdown() {
        if (stopped) return
        stopped = true
        running = false
        runCatching { projection?.stop() }
        projection = null
        CaptionBus.running.value = false
        CaptionBus.partial.value = ""
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        CaptionBus.running.value = false
        super.onDestroy()
    }
}
