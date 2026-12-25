@file:androidx.annotation.OptIn(UnstableApi::class)
package com.family.zafra

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.*
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

enum class Track(val label: String, val color: Long) {
    A1("A1 Dialogue", 0xFF16A34A), A2("A2 SFX / Foley", 0xFF0D9488), A3("A3 Music", 0xFFDC2626)
}
data class Clip(
    val id: Long, val track: Track, val title: String, val uri: Uri, val srcMs: Long, val startMs: Long,
    val trimMs: Long = 0, val loop: Boolean = false, val fadeInMs: Long = 0, val fadeOutMs: Long = 0,
    val volume: Float = 1f, val wave: List<Float> = emptyList(), val speech: List<LongRange> = emptyList()
)
data class Mix(
    val video: Uri? = null, val videoMs: Long = 0, val videoVol: Float = 1f, val musicVol: Float = .6f,
    val clips: List<Clip> = emptyList(), val status: String = "", val ducking: Boolean = true
) {
    fun gain(c: Clip) = c.volume * if (c.track == Track.A3) musicVol else 1f
    fun length(c: Clip): Long {
        val left = videoMs - c.startMs
        return (if (c.loop) left else minOf(c.srcMs - c.trimMs, left)).coerceAtLeast(0)
    }
}
fun fade(t: Long, len: Long, fadeIn: Long, fadeOut: Long): Float = minOf(
    if (fadeIn > 0) t.toFloat() / fadeIn else 1f,
    if (fadeOut > 0) (len - t).toFloat() / fadeOut else 1f
).coerceIn(0f, 1f)

/** Gain (0-200%), fade envelope aur peak meter. Preview aur export dono mein. */
class Fx(private val envelope: (Long) -> Float = { 1f }) : BaseAudioProcessor() {
    @Volatile var gain = 1f
    @Volatile var peak = 0f
    private var frames = 0L
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT)
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }
    override fun queueInput(inputBuffer: ByteBuffer) {
        val out = replaceOutputBuffer(inputBuffer.remaining())
        var max = 0
        while (inputBuffer.remaining() >= inputAudioFormat.bytesPerFrame) {
            val g = gain * envelope(frames++ * 1000 / inputAudioFormat.sampleRate)
            repeat(inputAudioFormat.channelCount) {
                val v = (inputBuffer.short * g).toInt().coerceIn(-32768, 32767)
                max = maxOf(max, abs(v))
                out.putShort(v.toShort())
            }
        }
        peak = max / 32768f
        out.flip()
    }
    override fun onFlush() { frames = 0 }
}

private fun mixer(gain: Float) = ChannelMixingAudioProcessor().apply {
    for (ch in 1..2) putChannelMixingMatrix(ChannelMixingMatrix.create(ch, 2).scaleBy(gain))
}
private fun resample() = SonicAudioProcessor().apply { setOutputSampleRateHz(48_000) }

fun composition(m: Mix, fx: List<androidx.media3.common.Effect> = emptyList()): Composition {
    val video = EditedMediaItem.Builder(MediaItem.fromUri(m.video!!))
        .setEffects(Effects(listOf(mixer(m.videoVol), resample()), fx)).build()
    val audio = m.clips.filter { m.length(it) > 0 }.map { c ->
        val seq = EditedMediaItemSequence.Builder()
        if (c.startMs > 0) seq.addGap(c.startMs * 1000)
        val len = m.length(c)
        var at = 0L
        while (at < len) { // loop = video khatam hone tak repeat
            val n = minOf(c.srcMs - c.trimMs, len - at)
            val offset = at
            val item = MediaItem.Builder().setUri(c.uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(c.trimMs).setEndPositionMs(c.trimMs + n).build()
            ).build()
            var bucket = -1L
            var duck = 1f
            val envelope = Fx { t ->
                val at = c.startMs + offset + t
                if (c.track == Track.A3 && at / 10 != bucket) { bucket = at / 10; duck = m.duck(at) }
                fade(offset + t, len, c.fadeInMs, c.fadeOutMs) * duck
            }
            seq.addItem(EditedMediaItem.Builder(item).setRemoveVideo(true)
                .setEffects(Effects(listOf(mixer(m.gain(c)), resample(), envelope), emptyList())).build())
            at += n
        }
        seq.build()
    }
    return Composition.Builder(listOf(EditedMediaItemSequence.Builder(video).build()) + audio)
        .experimentalSetForceAudioTrack(true).build()
}

suspend fun waveform(ctx: Context, uri: Uri): List<Float> = withContext(Dispatchers.Default) {
    val (ex, format) = openAudio(ctx, uri)
    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    val peaks = ArrayList<Float>()
    try {
        codec.configure(format, null, null, 0); codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        while (true) {
            ensureActive()
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(5000)
                if (i >= 0) {
                    val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                    } else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 5000)
            if (o >= 0) {
                val s = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                var max = 0
                while (s.hasRemaining()) max = maxOf(max, abs(s.get().toInt()))
                peaks += max / 32768f
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    } finally { codec.release(); ex.release() }
    peaks.chunked(maxOf(1, peaks.size / 100)).map { it.max() }
}

@SuppressLint("MissingPermission") // UI permission lene ke baad hi call karta hai
suspend fun record(file: File, running: () -> Boolean) = withContext(Dispatchers.IO) {
    val rate = 48_000
    val size = AudioRecord.getMinBufferSize(rate, AudioFormat_MONO, PCM16) * 2
    val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat_MONO, PCM16, size)
    val ns = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
    try {
        RandomAccessFile(file, "rw").use { w ->
            w.write(ByteArray(44))
            val buf = ByteArray(size)
            rec.startRecording()
            while (running()) { val n = rec.read(buf, 0, buf.size); if (n > 0) w.write(buf, 0, n) }
            rec.stop()
            val data = (w.length() - 44).toInt()
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(data)
            w.seek(0); w.write(h.array())
        }
    } finally { ns?.release(); rec.release() }
}
private const val AudioFormat_MONO = android.media.AudioFormat.CHANNEL_IN_MONO
private const val PCM16 = android.media.AudioFormat.ENCODING_PCM_16BIT

/** Video player master clock hai; har audio clip ka apna player usse sync hota hai. */
class Preview(private val ctx: Context) {
    private val videoFx = Fx()
    val video = player(videoFx)
    private val audio = mutableMapOf<Long, Pair<ExoPlayer, Fx>>()

    private fun player(fx: Fx) = ExoPlayer.Builder(ctx, object : DefaultRenderersFactory(ctx) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf<AudioProcessor>(fx)).build()
    }).build()

    private var active = true
    private var released = false
    fun setActive(on: Boolean) {
        if (released || on == active) return
        active = on
        if (on) video.prepare() else { video.pause(); video.stop(); clearAudio() }
    }
    private fun clearAudio() { audio.values.forEach { it.first.release() }; audio.clear() }

    fun sync(m: Mix, recording: Boolean): Float {
        if (released || !active) return 0f
        val now = video.currentPosition
        // sirf abhi ya agle 2s wale clips ke players, max 4 (RAM bachane ke liye)
        val near = m.clips.filter { now >= it.startMs - 2000 && now < it.startMs + m.length(it) }
            .sortedBy { if (now >= it.startMs) 0 else 1 }.take(4)
        (audio.keys - near.map { it.id }.toSet()).forEach { audio.remove(it)?.first?.release() }
        videoFx.gain = m.videoVol
        video.volume = if (recording) 0f else 1f
        var level = if (video.isPlaying && !recording) videoFx.peak else 0f
        near.forEach { c ->
            val (p, fx) = audio.getOrPut(c.id) {
                val fx = Fx()
                player(fx).apply { setMediaItem(MediaItem.fromUri(c.uri)); prepare() } to fx
            }
            val t = now - c.startMs
            val len = m.length(c)
            val on = video.isPlaying && !recording && t >= 0 && t < len
            if (on) {
                val pos = c.trimMs + t % (c.srcMs - c.trimMs)
                if (abs(p.currentPosition - pos) > 200) p.seekTo(pos)
                fx.gain = m.gain(c)
                p.volume = fade(t, len, c.fadeInMs, c.fadeOutMs) * (if (c.track == Track.A3) m.duck(now) else 1f)
                level = maxOf(level, fx.peak * p.volume)
            }
            p.playWhenReady = on
        }
        return level
    }
    fun release() { released = true; video.release(); clearAudio() }
}
