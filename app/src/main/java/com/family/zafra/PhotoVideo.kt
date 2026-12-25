@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.family.zafra

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.*
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.transformer.Composition
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.*
import androidx.media3.transformer.*
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.*
import java.io.File
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Pure Kotlin onset detector: energy ka achanak badhna = beat. */
object BeatDetector {
    fun detect(energy: List<Float>, hopMs: Double): List<Long> {
        val flux = FloatArray(energy.size) { i -> if (i == 0) 0f else maxOf(0f, energy[i] - energy[i - 1]) }
        val window = (1000 / hopMs).toInt()
        val beats = mutableListOf<Long>()
        for (i in 1 until flux.size - 1) {
            val from = maxOf(0, i - window)
            val to = minOf(flux.size - 1, i + window)
            var sum = 0f
            for (j in from..to) sum += flux[j]
            val time = (i * hopMs).toLong()
            val isPeak = flux[i] >= flux[i - 1] && flux[i] > flux[i + 1]
            if (isPeak && flux[i] > .005f && flux[i] > 1.5f * sum / (to - from + 1) &&
                (beats.isEmpty() || time - beats.last() >= 300)) beats += time
        }
        return beats
    }
    /** Har photo 1.5-4s, cut beat par; beat na mile to 2s. */
    fun durations(beats: List<Long>, count: Int): List<Long> {
        var last = 0L
        return List(count) {
            val next = beats.firstOrNull { it >= last + 1500 && it <= last + 4000 } ?: (last + 2000)
            (next - last).also { last = next }
        }
    }
}

suspend fun energyOf(context: Context, uri: Uri): Pair<List<Float>, Double> = withContext(Dispatchers.Default) {
    val (ex, format) = openAudio(context, uri)
    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    val energy = ArrayList<Float>()
    var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    try {
        codec.configure(format, null, null, 0); codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var sum = 0.0
        var count = 0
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
                rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else if (o >= 0) {
                val s = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                while (s.remaining() >= channels) {
                    var v = 0f
                    repeat(channels) { v += s.get() / 32768f }
                    v /= channels
                    sum += v * v
                    if (++count == 1024) { energy += sqrt(sum / count).toFloat(); sum = 0.0; count = 0 }
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    } finally { codec.release(); ex.release() }
    energy to 1024_000.0 / rate
}
private suspend fun beatsOf(context: Context, uri: Uri) =
    energyOf(context, uri).let { BeatDetector.detect(it.first, it.second) }

/** Crossfade: pichhli photo upar se 400ms mein gayab hoti hai. */
private class FadeFrom(private val context: Context, private val uri: Uri) : BitmapOverlay() {
    private var first: Long? = null
    private var bitmap: Bitmap? = null
    override fun getBitmap(presentationTimeUs: Long): Bitmap = bitmap ?: ThumbnailUtils.extractThumbnail(
        DataSourceBitmapLoader(context).loadBitmap(uri).get(), 720, 1280, ThumbnailUtils.OPTIONS_RECYCLE_INPUT
    ).also { bitmap = it }
    override fun release() { super.release(); bitmap?.recycle(); bitmap = null }
    override fun getOverlaySettings(presentationTimeUs: Long) = StaticOverlaySettings.Builder()
        .setAlphaScale((1f - (presentationTimeUs - (first ?: presentationTimeUs.also { first = it })) / 400_000f).coerceIn(0f, 1f))
        .setScale(1.08f, 1.08f).build()
}

private fun slideshow(context: Context, photos: List<Uri>, song: Uri, durations: List<Long>): Composition {
    val items = photos.mapIndexed { i, uri ->
        var first: Long? = null
        val zoom = MatrixTransformation { time ->
            val start = first ?: time.also { first = it }
            val s = 1f + .08f * ((time - start) / (durations[i] * 1000f)).coerceIn(0f, 1f)
            Matrix().apply { postScale(s, s) }
        }
        val effects = buildList<androidx.media3.common.Effect> {
            add(Presentation.createForWidthAndHeight(720, 1280, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
            add(zoom)
            if (i > 0) add(OverlayEffect(ImmutableList.of<TextureOverlay>(FadeFrom(context, photos[i - 1]))))
        }
        EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setImageDurationMs(durations[i]).build())
            .setFrameRate(30).setEffects(Effects(emptyList(), effects)).build()
    }
    val music = EditedMediaItem.Builder(MediaItem.fromUri(song)).setRemoveVideo(true).build()
    return Composition.Builder(listOf(
        EditedMediaItemSequence.Builder(items).build(),
        EditedMediaItemSequence.Builder(music).setIsLooping(true).build()
    )).build()
}

fun MixViewModel.photoVideo(context: Context, photos: List<Uri>, song: Uri) = longJob("Beat-sync video ban raha hai") {
    val durations = BeatDetector.durations(beatsOf(context, song), photos.size)
    val out = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "zafra_photos_${System.currentTimeMillis()}.mp4")
    val composition = slideshow(context, photos, song, durations)
    transform(context, out) { start(composition, out.path) }
    saveToZafra(context, out, keep = true)
    setVideo(Uri.fromFile(out))
}

@Composable
fun PhotoSheet(vm: MixViewModel, busy: Boolean, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var photos by remember { mutableStateOf(emptyList<Uri>()) }
    var song by remember { mutableStateOf<Uri?>(null) }
    val pickPhotos = rememberLauncherForActivityResult(PickMultipleVisualMedia(30)) { photos = it }
    val pickSong = rememberLauncherForActivityResult(OpenDocument()) { song = it }
    ModalBottomSheet(close) {
        Column(Modifier.padding(16.dp)) {
            Text("Photo to Music Video", style = MaterialTheme.typography.titleLarge)
            OutlinedButton({ pickPhotos.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }) {
                Text("Choose 5-30 photos (${photos.size} selected)")
            }
            OutlinedButton({ pickSong.launch(arrayOf("audio/*")) }) { Text(if (song == null) "Choose song" else "Change song") }
            Text("Naya video bante hi current timeline replace ho jayegi.")
            Button(
                { song?.let { vm.photoVideo(context, photos, it) }; close() },
                enabled = !busy && photos.size in 5..30 && song != null
            ) { Text("Make video") }
        }
    }
}
