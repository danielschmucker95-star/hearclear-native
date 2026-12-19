package com.hearclear.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.math.max
import kotlin.math.min

class AudioPassThroughService : Service() {

    companion object {
        const val CHANNEL_ID = "hearclear_live_channel"
        const val NOTIF_ID = 101
        const val ACTION_START = "com.hearclear.app.START"
        const val ACTION_STOP = "com.hearclear.app.STOP"
        const val ACTION_SET_PARAMS = "com.hearclear.app.PARAMS"
        const val EXTRA_GAIN = "gain"
        const val EXTRA_LOW = "low"
        const val EXTRA_MID = "mid"
        const val EXTRA_HIGH = "high"

        @Volatile var isRunning = false
    }

    @Volatile private var gainMultiplier = 1.2f
    @Volatile private var lowDb = -3f
    @Volatile private var midDb = 6f
    @Volatile private var highDb = 3f

    private var audioThread: Thread? = null
    private var equalizer: Equalizer? = null
    private var limiter: DynamicsProcessing? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPassThrough()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_PARAMS -> {
                gainMultiplier = intent.getFloatExtra(EXTRA_GAIN, gainMultiplier)
                lowDb = intent.getFloatExtra(EXTRA_LOW, lowDb)
                midDb = intent.getFloatExtra(EXTRA_MID, midDb)
                highDb = intent.getFloatExtra(EXTRA_HIGH, highDb)
                applyEffects()
                return START_STICKY
            }
            else -> {
                gainMultiplier = intent?.getFloatExtra(EXTRA_GAIN, gainMultiplier) ?: gainMultiplier
                lowDb = intent?.getFloatExtra(EXTRA_LOW, lowDb) ?: lowDb
                midDb = intent?.getFloatExtra(EXTRA_MID, midDb) ?: midDb
                highDb = intent?.getFloatExtra(EXTRA_HIGH, highDb) ?: highDb
                startForeground(NOTIF_ID, buildNotification())
                if (!isRunning) startPassThrough()
                return START_STICKY
            }
        }
    }

    private fun startPassThrough() {
        isRunning = true
        val sampleRate = 48000
        val channelConfigIn = AudioFormat.CHANNEL_IN_MONO
        val channelConfigOut = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT

        val minIn = AudioRecord.getMinBufferSize(sampleRate, channelConfigIn, encoding)
        val minOut = AudioTrack.getMinBufferSize(sampleRate, channelConfigOut, encoding)
        val bufSize = max(minIn, minOut)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            channelConfigIn,
            encoding,
            bufSize * 2
        )

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfigOut)
                    .build()
            )
            .setBufferSizeInBytes(bufSize * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        setupEffects(track.audioSessionId)

        audioThread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buffer = ShortArray(bufSize / 2)
            try {
                recorder.startRecording()
                track.play()
                while (isRunning) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        val g = gainMultiplier
                        for (i in 0 until read) {
                            val scaled = buffer[i] * g
                            buffer[i] = max(Short.MIN_VALUE.toFloat(), min(Short.MAX_VALUE.toFloat(), scaled)).toInt().toShort()
                        }
                        track.write(buffer, 0, read)
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                runCatching { track.stop() }
                runCatching { track.release() }
                releaseEffects()
            }
        }, "HearClearAudioThread").apply { start() }
    }

    private fun setupEffects(sessionId: Int) {
        releaseEffects()
        runCatching {
            equalizer = Equalizer(0, sessionId).apply { enabled = true }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    1,
                    false, 0,
                    false, 0,
                    true, 1,
                    true
                ).build()
                limiter = DynamicsProcessing(0, sessionId, cfg).apply { enabled = true }
            }
        }
        applyEffects()
    }

    private fun applyEffects() {
        equalizer?.let { eq ->
            val bands = eq.numberOfBands.toInt()
            if (bands >= 1) eq.setBandLevel(0, (lowDb * 100).toInt().toShort())
            if (bands >= 3) eq.setBandLevel(bands / 2, (midDb * 100).toInt().toShort())
            if (bands >= 2) eq.setBandLevel((bands - 1).toShort(), (highDb * 100).toInt().toShort())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            limiter?.setLimiterAllChannelsTo(
                DynamicsProcessing.Limiter(true, true, 10f, 1f, 60f, -2f, -1f)
            )
        }
    }

    private fun releaseEffects() {
        runCatching { equalizer?.release() }
        equalizer = null
        runCatching { limiter?.release() }
        limiter = null
    }

    private fun stopPassThrough() {
        isRunning = false
        audioThread?.join(500)
        audioThread = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HearClear Live Audio",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, AudioPassThroughService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("HearClear Active")
            .setContentText("Routing mic to Bluetooth headset")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        stopPassThrough()
        super.onDestroy()
    }
}
