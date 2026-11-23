package com.babysteps.nurserysensor.nursery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.babysteps.nurserysensor.R
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The nursery camera's stream, kept outside any screen so its sound carries on
 * with the screen off or the app in the background, and the picture is back the
 * moment the live view reopens (the player is reused, not reconnected).
 * [NurseryListenService] keeps the app in the foreground while it plays, with a
 * notification to return or stop. Closing the live view stops it.
 */
@OptIn(UnstableApi::class)
object NurseryPlayer {
    val meter = LevelMeter()
    /** Turns down the white-noise machine (see [Denoiser]); switched from the live view. */
    val noiseFilter = NoiseFilter()
    /** The stream failed; it retries by itself every few seconds while the live view is on. */
    val failed = MutableStateFlow(false)
    /** Bumped on every stop, so an open live view can close when the notification's Stop is used. */
    val stops = MutableStateFlow(0)
    var muted = false
        set(value) { field = value; player?.volume = if (value) 0f else 1f }

    private var player: ExoPlayer? = null
    private var source: String? = null
    private val main = Handler(Looper.getMainLooper())

    val playing get() = player != null

    /**
     * An RTSP stream can stall in buffering without ever raising an error (seen 2026-11-23: the
     * sound kept coming, the picture never came back), and errors are the only thing that
     * reconnects. Buffering for [STUCK_MS] reconnects it too.
     */
    private var stuckSince = 0L
    private const val WATCHDOG_MS = 2_000L
    private const val STUCK_MS = 10_000L
    private val watchdog: Runnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (stuckSince != 0L && System.currentTimeMillis() - stuckSince > STUCK_MS) {
                stuckSince = 0L
                p.stop(); p.prepare()
            }
            main.postDelayed(this, WATCHDOG_MS)
        }
    }

    /** The player for [url], reusing the running one when it's the same stream. */
    fun play(context: Context, url: String): ExoPlayer {
        val app = context.applicationContext
        player?.let { if (source == url) return it; it.release() }
        meter.clear()
        failed.value = false
        stuckSince = 0L
        val renderers = object : DefaultRenderersFactory(app) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                // The meter reads the stream as it arrives; the noise filter is what you hear.
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf<AudioProcessor>(meter,noiseFilter)).build()
        }
        val p = ExoPlayer.Builder(app, renderers)
            // A monitor wants to be close to live, not smooth: keep the buffer short.
            // And small in bytes: the default lets a video track hold ~130 MB on the 256 MB heap, enough to run the
            // app out of memory if the picture stalls while the stream keeps arriving (OOM 2026-11-23). Three
            // seconds of the camera's HD stream is well under 1 MB.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 3_000, 300, 600)
                .setTargetBufferBytes(8 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build())
            // Wi-Fi and CPU stay awake while it plays with the screen off.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Not paused or ducked by other sounds: it's a monitor.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            .build()
        p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(8_000)
            .createMediaSource(MediaItem.fromUri(url)))
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                failed.value = true
                main.postDelayed({ if (player === p) p.prepare() }, 5_000)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) failed.value = false
                stuckSince = if (state == Player.STATE_BUFFERING) System.currentTimeMillis() else 0L
            }
        })
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, WATCHDOG_MS)
        p.volume = if (muted) 0f else 1f
        p.playWhenReady = true
        p.prepare()
        player = p
        source = url
        runCatching { app.startForegroundService(Intent(app, NurseryListenService::class.java)) }
        return p
    }

    fun retry() { player?.prepare() }

    /** How much is buffered ahead of what's playing: roughly how far behind live it is, plus the camera's own ~0.5 s. */
    fun bufferedMs(): Long? = player?.totalBufferedDuration

    fun stop(context: Context) {
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        source = null
        failed.value = false
        meter.clear()
        stops.value++
        context.applicationContext.stopService(Intent(context.applicationContext, NurseryListenService::class.java))
    }
}

/**
 * Passes the decoded sound through untouched and keeps its level, 20 readings a
 * second, for the live view's sound bars. Runs before the volume is applied, so
 * the bars still move while muted.
 */
@OptIn(UnstableApi::class)
class LevelMeter : BaseAudioProcessor() {
    private val history = FloatArray(SIZE)
    private var next = 0
    private var sum = 0.0
    private var count = 0
    private var chunk = 800
    private var channels = 1

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        channels = inputAudioFormat.channelCount
        chunk = inputAudioFormat.sampleRate * channels / 20
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val out = replaceOutputBuffer(inputBuffer.remaining())
        while (inputBuffer.remaining() >= 2) {
            val s = inputBuffer.short
            out.putShort(s)
            sum += s.toDouble() * s
            if (++count >= chunk) {
                add(background.level(sqrt(sum / count) / 32768.0))
                sum = 0.0; count = 0
            }
        }
        out.flip()
    }

    @Synchronized private fun add(value: Float) { history[next] = value; next = (next + 1) % SIZE }

    /** The last [SIZE] readings, oldest first, each 0 (silence) to 1 (loud). */
    @Synchronized fun recent(): FloatArray = FloatArray(SIZE) { history[(next + it) % SIZE] }

    private val background = Background()

    @Synchronized fun clear() { history.fill(0f); sum = 0.0; count = 0; background.reset() }

    override fun onFlush() { sum = 0.0; count = 0 }

    companion object {
        const val SIZE = 40
    }
}

/**
 * Bar height from loudness above the room's steady background (the white-noise
 * machine), so the bars sit flat on the background alone and move only for a
 * sound over it: empty within [MARGIN] dB of the background, full [RANGE] dB past that.
 * The background follows a quieter room quickly and a louder one only slowly, so a
 * minute of crying isn't learned as the new normal.
 */
class Background {
    private var floorDb = Double.NaN

    fun level(rms: Double): Float {
        val db = if (rms <= 0) -120.0 else 20 * log10(rms)
        floorDb = when {
            floorDb.isNaN() -> db
            db < floorDb + MARGIN -> floorDb + 0.05 * (db - floorDb)     // part of the background: settle onto it
            else -> floorDb + RISE                                      // louder: only creep up
        }
        return ((db - floorDb - MARGIN) / RANGE).toFloat().coerceIn(0f, 1f)
    }

    fun reset() { floorDb = Double.NaN }

    companion object {
        const val MARGIN = 6.0
        const val RANGE = 30.0
        /** dB per reading (20 a second): about 3 dB a minute. */
        const val RISE = 0.0025
    }
}

/**
 * [Denoiser] per channel, as a Media3 audio processor. Off, it passes the sound
 * through untouched; switching re-learns the room from scratch.
 */
@OptIn(UnstableApi::class)
class NoiseFilter : BaseAudioProcessor() {
    @Volatile var enabled = true
        set(value) { if (field != value) { field = value; restart = true } }
    @Volatile private var restart = false
    private var channels = 1
    private var filters = emptyArray<Denoiser>()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        channels = inputAudioFormat.channelCount
        filters = Array(channels) { Denoiser() }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (restart) { restart = false; filters.forEach { it.reset() } }
        if (!enabled) {
            val out = replaceOutputBuffer(inputBuffer.remaining())
            out.put(inputBuffer).flip()
            return
        }
        // Each channel's filter emits the same number of samples at the same time, so frames stay interleaved.
        val frames = inputBuffer.remaining() / (2 * channels)
        val out = replaceOutputBuffer(frames * 2 * channels + Denoiser.HOP * 2 * channels)
        val samples = ShortArray(channels)
        repeat(frames) {
            for (c in 0 until channels) samples[c] = inputBuffer.short
            var ready = false
            for (c in 0 until channels) ready = filters[c].push(samples[c])
            if (ready) for (k in 0 until Denoiser.HOP) for (c in 0 until channels) out.putShort(filters[c].ready(k))
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    override fun onFlush() { filters.forEach { it.reset() } }
}

/** Keeps the nursery sound playing in the background; its notification returns to the live view or stops it. */
class NurseryListenService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !NurseryPlayer.playing) {
            if (NurseryPlayer.playing) NurseryPlayer.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Nursery live sound", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTIFICATION_ID, notification())
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        // Like tapping the app icon: back to the running app, where the live view is still open.
        val open = PendingIntent.getActivity(this, 0, packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, NurseryListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Listening to the nursery")
            .setContentText("Tap to see the camera")
            .setContentIntent(open).setOngoing(true).setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away from recents: stop listening with it.
        NurseryPlayer.stop(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL = "nursery_live"
        const val ACTION_STOP = "com.babysteps.nurserysensor.NURSERY_LIVE_STOP"
        const val NOTIFICATION_ID = 30
    }
}
