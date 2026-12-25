@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.family.zafra

import android.content.Context
import android.graphics.*
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import com.google.common.collect.ImmutableList
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Streaming decode -> mono PCM16 at [rate]. */
suspend fun decodeMono(context: Context, uri: Uri, rate: Int, sink: (ShortArray) -> Unit) = withContext(Dispatchers.Default) {
    val (ex, format) = openAudio(context, uri)
    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    var sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    var sonic: SonicAudioProcessor? = null
    fun emit(buffer: ByteBuffer) {
        val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        if (shorts.hasRemaining()) sink(ShortArray(shorts.remaining()).also { shorts.get(it) })
    }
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
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                sourceRate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else if (o >= 0) {
                val s = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val mono = ByteBuffer.allocateDirect(s.remaining() / channels * 2).order(ByteOrder.nativeOrder())
                while (s.remaining() >= channels) {
                    var sum = 0
                    repeat(channels) { sum += s.get() }
                    mono.putShort((sum / channels).toShort())
                }
                mono.flip()
                codec.releaseOutputBuffer(o, false)
                if (mono.hasRemaining()) {
                    if (sourceRate == rate) emit(mono) else {
                        val resampler = sonic ?: SonicAudioProcessor().apply {
                            setOutputSampleRateHz(rate)
                            configure(AudioProcessor.AudioFormat(sourceRate, 1, C.ENCODING_PCM_16BIT))
                            flush()
                        }.also { sonic = it }
                        resampler.queueInput(mono)
                        emit(resampler.output)
                    }
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        sonic?.let { it.queueEndOfStream(); emit(it.output) }
    } finally { codec.release(); ex.release() }
}

object RNNoise {
    init { System.loadLibrary("zafra_rnnoise") }
    external fun create(): Long
    external fun destroy(handle: Long)
    /** 480 samples (10ms at 48kHz) in place; return = speech probability. */
    external fun process(handle: Long, frame: FloatArray): Float
}

private fun wavHeader(data: Int, rate: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
    .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    .put("data".toByteArray()).putInt(data).array()

/** Saaf WAV likhta hai aur VAD se bolne wale hisse lautata hai. */
suspend fun denoise(context: Context, source: Uri, out: File): List<LongRange> {
    val handle = RNNoise.create()
    val speech = mutableListOf<LongRange>()
    try {
        RandomAccessFile(out, "rw").use { file ->
            file.write(ByteArray(44))
            val frame = FloatArray(480)
            val bytes = ByteBuffer.allocate(960).order(ByteOrder.LITTLE_ENDIAN)
            var filled = 0
            var index = 0L
            fun clean() {
                val voice = RNNoise.process(handle, frame) > .6f
                bytes.clear()
                frame.forEach { bytes.putShort(it.toInt().coerceIn(-32768, 32767).toShort()) }
                file.write(bytes.array())
                if (voice) {
                    val at = index * 10
                    val last = speech.lastOrNull()
                    if (last != null && at - last.last < 300) speech[speech.lastIndex] = last.first..at + 10
                    else speech += at..at + 10
                }
                index++
                filled = 0
            }
            decodeMono(context, source, 48_000) { chunk ->
                chunk.forEach { frame[filled++] = it.toFloat(); if (filled == 480) clean() }
            }
            if (filled > 0) { frame.fill(0f, filled); clean() }
            val size = (file.length() - 44).toInt()
            file.seek(0)
            file.write(wavHeader(size, 48_000))
        }
    } finally { RNNoise.destroy(handle) }
    return speech
}

/** Timeline time t par A3 gain: A1 speech mein 20%, 150ms attack, 500ms release. */
fun Mix.duck(t: Long): Float {
    if (!ducking) return 1f
    var level = 1f
    for (c in clips) {
        if (c.track != Track.A1) continue
        val end = c.startMs + length(c)
        for (r in c.speech) {
            val from = c.startMs + r.first - c.trimMs
            val to = minOf(c.startMs + r.last - c.trimMs, end)
            if (to <= c.startMs || from >= end) continue
            val away = if (t < from) (from - t) / 150f else if (t > to) (t - to) / 500f else 0f
            level = minOf(level, .2f + .8f * away.coerceIn(0f, 1f))
        }
    }
    return level
}

fun MixViewModel.cleanVoice(context: Context) = longJob("Cleaning voice...") {
    if (mix.value.clips.none { it.track == Track.A1 }) extractToA1()
    mix.value.clips.filter { it.track == Track.A1 && it.speech.isEmpty() }.forEach { c ->
        val out = File(context.filesDir, "clean_${System.nanoTime()}.wav")
        val speech = denoise(context, c.uri, out)
        edit { m -> m.copy(clips = m.clips.map { // naya id taaki preview player dobara bane
            if (it.id == c.id) it.copy(id = System.nanoTime(), uri = Uri.fromFile(out), speech = speech) else it
        }) }
    }
}

data class Caption(val startMs: Long, val endMs: Long, val text: String)

/** Energy se speech chunks (max 8s), taaki timestamps model par depend na karein. */
fun speechChunks(energy: List<Float>, hopMs: Double, totalMs: Long): List<LongRange> =
    keepRanges(energy, hopMs, totalMs, -35f, 350).flatMap { r ->
        val parts = mutableListOf<LongRange>()
        var from = r.first
        while (r.last - from > 8000) {
            val window = ((from + 4000) / hopMs).toInt()..((from + 8000) / hopMs).toInt()
            val cut = (window.minBy { energy.getOrElse(it) { 0f } } * hopMs).toLong()
            parts += from..cut
            from = cut
        }
        parts += from..r.last
        parts
    }.filter { it.last - it.first > 250 }

fun MixViewModel.autoCaption(context: Context, model: SpeechModel) = longJob("Generating captions...") {
    val video = mix.value.video ?: return@longJob
    require(mix.value.videoMs <= 600_000) { "Please choose a video up to 10 minutes" }
    val audio = FloatArray(((mix.value.videoMs + 1000) * 16).toInt())
    var size = 0
    decodeMono(context, video, 16_000) { chunk -> for (s in chunk) if (size < audio.size) audio[size++] = s / 32768f }
    captions.value = withContext(Dispatchers.Default) {
        val energy = List(size / 1024) { i ->
            var sum = 0.0
            for (j in i * 1024 until (i + 1) * 1024) sum += audio[j] * audio[j]
            sqrt(sum / 1024).toFloat()
        }
        val dir = modelDir(context, model)
        val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = File(dir, "encoder.int8.onnx").path, decoder = File(dir, "decoder.int8.onnx").path,
                language = model.language, task = "transcribe"),
            tokens = File(dir, "tokens.txt").path, numThreads = 2)))
        try {
            speechChunks(energy, 64.0, size / 16L).mapNotNull { r ->
                ensureActive()
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(audio.copyOfRange((r.first * 16).toInt(), minOf(size, (r.last * 16).toInt())), 16_000)
                    recognizer.decode(stream)
                    val text = recognizer.getResult(stream).text.trim()
                    if (text.isEmpty()) null else Caption(r.first, r.last, text)
                } finally { stream.release() }
            }
        } finally { recognizer.release() }
    }
    require(captions.value.isNotEmpty()) { "No speech detected" }
}

/** Current 3-word group aur active word; word timing lambai se andaza hai. */
fun wordsAt(captions: List<Caption>, t: Long): Pair<List<String>, Int>? {
    val c = captions.firstOrNull { t >= it.startMs && t < it.endMs } ?: return null
    val words = c.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    var left = (t - c.startMs) * words.sumOf { it.length + 1 } / (c.endMs - c.startMs)
    var i = 0
    while (i < words.lastIndex && left >= words[i].length + 1) left -= words[i++].length + 1
    val from = i / 3 * 3
    return words.subList(from, minOf(from + 3, words.size)) to i - from
}

/** Reels style: bold shabd, bolne wala Stamen Gold, chhota pop-in. */
private class CaptionOverlay(private val captions: List<Caption>) : BitmapOverlay() {
    private var width = 720
    private var shown: Pair<List<String>, Int>? = null
    private var since = 0L
    private val blank = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private var bitmap = blank

    override fun configure(videoSize: Size) { super.configure(videoSize); width = videoSize.width }
    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val now = wordsAt(captions, presentationTimeUs / 1000)
        if (now != shown) {
            if (now?.first != shown?.first) since = presentationTimeUs
            shown = now
            bitmap = now?.let { draw(it.first, it.second) } ?: blank
        }
        return bitmap
    }
    override fun getOverlaySettings(presentationTimeUs: Long) =
        (.85f + (presentationTimeUs - since) / 1_000_000f).coerceIn(.85f, 1f).let { pop ->
            StaticOverlaySettings.Builder().setScale(pop, pop).setBackgroundFrameAnchor(0f, -.55f).build()
        }
    private fun draw(words: List<String>, active: Int): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = width * .075f; typeface = Typeface.DEFAULT_BOLD }
        val line = words.joinToString(" ")
        paint.textSize *= minOf(1f, width * .9f / paint.measureText(line))
        paint.setShadowLayer(paint.textSize / 8, 0f, 0f, Color.BLACK)
        val result = Bitmap.createBitmap(width, (paint.textSize * 1.8f).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        var x = (width - paint.measureText(line)) / 2
        words.forEachIndexed { i, word ->
            paint.color = if (i == active) 0xFFFAA307.toInt() else Color.WHITE
            canvas.drawText(word, x, paint.textSize * 1.2f, paint)
            x += paint.measureText("$word ")
        }
        return result
    }
}

fun captionEffects(captions: List<Caption>): List<Effect> =
    if (captions.isEmpty()) emptyList()
    else listOf(OverlayEffect(ImmutableList.of<TextureOverlay>(CaptionOverlay(captions))))
