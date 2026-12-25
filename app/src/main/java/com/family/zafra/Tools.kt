@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.family.zafra

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.compose.ui.geometry.Offset
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.effect.*
import androidx.media3.transformer.*
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.pow

suspend fun saveToZafra(context: Context, file: File, keep: Boolean = false) = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT >= 29) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Zafra")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
    } else {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Zafra")
        val copy = file.copyTo(File(dir, file.name))
        MediaScannerConnection.scanFile(context, arrayOf(copy.path), null, null)
    }
    if (!keep) file.delete()
}

private fun temp(context: Context, name: String) = File(context.cacheDir, "${name}_${System.currentTimeMillis()}.mp4")
private fun item(uri: Uri, from: Long, to: Long) = EditedMediaItem.Builder(
    MediaItem.Builder().setUri(uri).setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(from).setEndPositionMs(to).build()
    ).build()
).build()

/** Bolne wale hisse; har cut par 100ms ki saans chhodi jaati hai. */
fun keepRanges(energy: List<Float>, hopMs: Double, totalMs: Long, db: Float, minPauseMs: Long): List<LongRange> {
    val limit = 10f.pow(db / 20)
    val keep = mutableListOf<LongRange>()
    var from = 0L
    var quietAt = -1
    for (i in 0..energy.size) {
        if (i < energy.size && energy[i] < limit) { if (quietAt < 0) quietAt = i }
        else if (quietAt >= 0) {
            val a = (quietAt * hopMs).toLong()
            val b = if (i == energy.size) totalMs else (i * hopMs).toLong().coerceAtMost(totalMs)
            if (b - a >= minPauseMs) {
                val end = if (a == 0L) 0L else a + 100
                if (end > from) keep += from..end
                from = if (b == totalMs) totalMs else b - 100
            }
            quietAt = -1
        }
    }
    if (totalMs > from) keep += from..totalMs
    return keep
}

/** Har part <= 89s; cut 80-89s ke beech sabse shaant 300ms par. */
fun statusParts(energy: List<Float>, hopMs: Double, totalMs: Long): List<LongRange> {
    val parts = mutableListOf<LongRange>()
    val width = (300 / hopMs).toInt().coerceAtLeast(1)
    var start = 0L
    while (totalMs - start > 89_000) {
        val first = ((start + 80_000) / hopMs).toInt()
        val last = minOf(((start + 88_800) / hopMs).toInt(), energy.size) - width
        val cut = if (last < first) start + 88_800
            else (((first..last).minBy { i -> (i until i + width).sumOf { energy[it].toDouble() } } + width / 2) * hopMs).toLong()
        parts += start..cut
        start = cut
    }
    parts += start..totalMs
    return parts
}

fun MixViewModel.removeSilence(context: Context, db: Float, pauseMs: Long) = longJob("Silence hata rahe hain") {
    val video = mix.value.video ?: return@longJob
    val (energy, hop) = energyOf(context, video)
    val ranges = keepRanges(energy, hop, mix.value.videoMs, db, pauseMs)
    require(ranges.isNotEmpty()) { "Poora video silent nikla, threshold kam karein" }
    val out = temp(context, "Zafra_jumpcut")
    val sequence = EditedMediaItemSequence.Builder(ranges.map { item(video, it.first, it.last) }).build()
    transform(context, out) { start(Composition.Builder(listOf(sequence)).build(), out.path) }
    saveToZafra(context, out)
    done.value = "Movies/Zafra mein save: ${(mix.value.videoMs - ranges.sumOf { it.last - it.first }) / 1000}s silence hata"
}

fun MixViewModel.splitStatus(context: Context) = longJob("Status parts ban rahe hain") {
    val video = mix.value.video ?: return@longJob
    val (energy, hop) = energyOf(context, video)
    val parts = statusParts(energy, hop, mix.value.videoMs)
    val stamp = System.currentTimeMillis()
    parts.forEachIndexed { i, range ->
        val out = File(context.cacheDir, "Zafra_status_${stamp}_part${i + 1}.mp4")
        transform(context, out) { start(item(video, range.first, range.last), out.path) }
        saveToZafra(context, out)
    }
    done.value = "${parts.size} parts Movies/Zafra mein save"
}

fun MixViewModel.compress(context: Context, targetMb: Int) = longJob("Compress ho raha hai") {
    val video = mix.value.video ?: return@longJob
    val (width, height) = withContext(Dispatchers.IO) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, video)
            fun read(key: Int) = r.extractMetadata(key)?.toInt() ?: 0
            val w = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (read(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) h to w else w to h
        } finally { r.release() }
    }
    val limit = targetMb * 1_000_000L
    var bitrate = (limit * 8 * .93 / (mix.value.videoMs / 1000.0) - 135_000).toInt() // 135k audio ke liye
    require(bitrate >= 100_000) { "Video $targetMb MB ke liye bahut lamba hai, pehle split karein" }
    val side = when { bitrate >= 2_500_000 -> 1080; bitrate >= 1_200_000 -> 720; bitrate >= 600_000 -> 480; else -> 360 }
    val scaled = (height * minOf(1f, side.toFloat() / minOf(width, height)) / 2).toInt() * 2
    val source = EditedMediaItem.Builder(MediaItem.fromUri(video))
        .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(scaled)))).build()
    repeat(2) { attempt ->
        val out = temp(context, "Zafra_${targetMb}MB")
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build()).build()
        transform(context, out, encoder) { start(source, out.path) }
        val size = out.length()
        if (size <= limit) {
            saveToZafra(context, out)
            done.value = "${"%.1f".format(size / 1e6)} MB file Movies/Zafra mein save"
            return@longJob
        }
        out.delete()
        if (attempt == 0) bitrate = (bitrate * (limit.toDouble() / size) * .9).toInt()
    }
    error("Is phone ka encoder $targetMb MB se neeche nahi la paya")
}

/** logo = chhota PNG base64, taaki recipe ke saath dusre phone par bhi jaaye. */
data class Look(val aspect: String = "Original", val captionStyle: String = "Minimal White Shadow", val logo: String? = null)

val aspects = mapOf("Original" to null, "9:16" to 9f / 16, "1:1" to 1f, "16:9" to 16f / 9)

fun lookEffects(look: Look): List<Effect> = buildList<Effect> {
    aspects[look.aspect]?.let { add(Presentation.createForAspectRatio(it, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)) }
    look.logo?.let {
        val bytes = Base64.decode(it, Base64.NO_WRAP)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val corner = StaticOverlaySettings.Builder().setOverlayFrameAnchor(1f, 1f).setBackgroundFrameAnchor(.92f, .92f).build()
        add(OverlayEffect(ImmutableList.of<TextureOverlay>(BitmapOverlay.createStaticBitmapOverlay(bitmap, corner))))
    }
}

fun encodeLogo(context: Context, uri: Uri): String {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 192) }
    val full = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options)!! }
    val scale = minOf(1f, 192f / maxOf(full.width, full.height))
    val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
    val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
}

fun MixViewModel.recipeJson(): String {
    val g = grade.value
    val l = look.value
    return JSONObject().put("type", "zafra-recipe").put("version", 1)
        .put("grade", JSONArray(listOf(g.exposure, g.contrast, g.highlights, g.shadows, g.saturation, g.temperature, g.tint, g.glow).map { it.toDouble() }))
        .put("wheels", JSONArray(g.wheels.flatMap { listOf(it.x.toDouble(), it.y.toDouble()) }))
        .putOpt("lut", g.lut).put("captionStyle", l.captionStyle).put("aspect", l.aspect).putOpt("logo", l.logo)
        .put("videoVol", mix.value.videoVol.toDouble()).put("musicVol", mix.value.musicVol.toDouble())
        .toString()
}

fun MixViewModel.applyRecipe(context: Context, text: String) {
    val j = JSONObject(text)
    require(j.getString("type") == "zafra-recipe" && j.getInt("version") == 1) { "Yeh Zafra recipe nahi hai" }
    val v = j.getJSONArray("grade").let { a -> FloatArray(8) { a.getDouble(it).toFloat() } }
    val w = j.getJSONArray("wheels")
    val lut = j.optString("lut").takeIf { it in context.assets.list("luts").orEmpty() }
    grade.value = Grade(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7],
        List(4) { Offset(w.getDouble(it * 2).toFloat(), w.getDouble(it * 2 + 1).toFloat()) }, lut)
    look.value = Look(j.getString("aspect"), j.getString("captionStyle"), j.optString("logo").ifEmpty { null })
    edit { it.copy(videoVol = j.getDouble("videoVol").toFloat().coerceIn(0f, 2f), musicVol = j.getDouble("musicVol").toFloat().coerceIn(0f, 1f)) }
    File(context.filesDir, "last.zfr").writeText(text)
}
