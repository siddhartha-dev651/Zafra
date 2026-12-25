@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.family.zafra

import android.app.Application
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.effect.Presentation
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Audio track select karke deta hai; fail hone par extractor leak nahi hota. */
fun openAudio(context: Context, uri: Uri): Pair<MediaExtractor, MediaFormat> {
    val ex = MediaExtractor()
    try {
        ex.setDataSource(context, uri, null)
        val track = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        } ?: error("Is file mein audio nahi hai")
        ex.selectTrack(track)
        return ex to ex.getTrackFormat(track)
    } catch (e: Exception) { ex.release(); throw e }
}

suspend fun cachedWaveform(context: Context, uri: Uri): List<Float> = withContext(Dispatchers.IO) {
    val size = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()
    val cache = File(context.cacheDir, "wave_${"$uri|$size".hashCode()}.csv")
    if (cache.exists()) cache.readText().split(",").mapNotNull { it.toFloatOrNull() }
    else waveform(context, uri).also { cache.writeText(it.joinToString(",")) }
}

private fun displayHeight(context: Context, uri: Uri): Int {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(context, uri)
        fun read(key: Int) = r.extractMetadata(key)?.toInt() ?: 0
        return if (read(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0)
            read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        else read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
    } finally { r.release() }
}

/** Preview ke liye half-res copy; export hamesha original se hota hai. */
fun MixViewModel.makeProxy() = longJob("Half Res preview ban raha hai") {
    val video = mix.value.video ?: return@longJob
    val context = getApplication<Application>()
    val height = withContext(Dispatchers.IO) { displayHeight(context, video) }
    val target = minOf(height, maxOf(360, height / 2)) / 2 * 2
    val item = EditedMediaItem.Builder(MediaItem.fromUri(video))
        .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(target)))).build()
    val out = File(context.cacheDir, "proxy_${System.nanoTime()}.mp4")
    transform(context, out) { start(item, out.path) }
    if (mix.value.video == video) proxy.value = Uri.fromFile(out)
}
