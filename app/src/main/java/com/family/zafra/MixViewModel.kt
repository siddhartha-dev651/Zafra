@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.family.zafra

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.URL

data class LibItem(val mood: String, val track: Track, val title: String, val src: String)

class MixViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val _mix = MutableStateFlow(Mix())
    val mix = _mix.asStateFlow()
    val recording = MutableStateFlow(false)
    val grade = MutableStateFlow(Grade())
    val look = MutableStateFlow(Look())
    val done = MutableStateFlow("")
    val proxy = MutableStateFlow<Uri?>(null)
    val captions = MutableStateFlow(emptyList<Caption>())
    val progress = MutableStateFlow<Pair<String, Float>?>(null)

    val library: List<LibItem> = runCatching {
        val a = JSONArray(app.assets.open("library/catalog.json").bufferedReader().use { it.readText() })
        List(a.length()) { a.getJSONObject(it) }.map {
            LibItem(it.getString("mood"), Track.valueOf(it.getString("track")), it.getString("title"), it.getString("src"))
        }
    }.getOrDefault(emptyList())

    fun edit(f: (Mix) -> Mix) = _mix.update(f)
    fun change(c: Clip) = edit { m -> m.copy(clips = m.clips.map { if (it.id == c.id) c else it }) }
    fun job(message: String, block: suspend () -> Unit) = viewModelScope.launch {
        edit { it.copy(status = message) }
        val result = runCatching { block() }
        edit { m -> m.copy(status = result.exceptionOrNull()?.let { "Failed: ${it.message}" } ?: "") }
    }
    private suspend fun duration(uri: Uri): Long = withContext(Dispatchers.IO) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        } finally { r.release() }
    }
    private suspend fun insert(track: Track, uri: Uri, title: String, startMs: Long) {
        val c = Clip(System.nanoTime(), track, title, uri, duration(uri), startMs)
        edit { it.copy(clips = it.clips + c) }
        val wave = cachedWaveform(ctx, uri)
        edit { m -> m.copy(clips = m.clips.map { if (it.id == c.id) it.copy(wave = wave) else it }) }
    }
    fun setVideo(uri: Uri) = job("Loading video...") {
        val ms = duration(uri)
        captions.value = emptyList()
        proxy.value = null
        edit { Mix(video = uri, videoMs = ms, videoVol = it.videoVol, musicVol = it.musicVol) }
    }
    fun add(track: Track, uri: Uri, startMs: Long) = job("Adding audio...") {
        val name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.take(24) ?: track.label
        insert(track, uri, name, startMs)
    }

    fun addFromLibrary(item: LibItem, startMs: Long) = job("Loading ${item.title}...") {
        val file = withContext(Dispatchers.IO) {
            val f = File(ctx.filesDir, "lib_${item.src.hashCode()}.${item.src.substringAfterLast('.')}")
            if (!f.exists()) {
                val tmp = File(f.path + ".part")
                val input = if (item.src.startsWith("https://")) URL(item.src).openStream() else ctx.assets.open(item.src)
                input.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                check(tmp.renameTo(f)) { "Could not save file" }
            }
            f
        }
        insert(item.track, Uri.fromFile(file), item.title, startMs)
    }
    fun extractAudio() = job("Extracting audio...") { extractToA1() }
    suspend fun extractToA1() {
        val video = mix.value.video ?: return
        val out = File(ctx.filesDir, "extract_${System.currentTimeMillis()}.m4a")
        transform(ctx, out) {
            start(EditedMediaItem.Builder(MediaItem.fromUri(video)).setRemoveVideo(true).build(), out.path)
        }
        insert(Track.A1, Uri.fromFile(out), "Extracted", 0)
        edit { it.copy(videoVol = 0f) }
    }
    fun voiceover(startMs: Long) = job("Recording...") {
        val file = File(ctx.filesDir, "vo_${System.currentTimeMillis()}.wav")
        try { record(file) { recording.value } } finally { recording.value = false }
        insert(Track.A1, Uri.fromFile(file), "Voiceover", startMs)
    }
    fun export() = longJob("Exporting video...") {
        val out = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "zafra_${System.currentTimeMillis()}.mp4")
        val comp = composition(mix.value, videoEffects(ctx, grade) + lookEffects(look.value) + captionEffects(captions.value))
        transform(ctx, out) { start(comp, out.path) }
        saveToZafra(ctx, out)
        done.value = "Exported to Movies/Zafra"
    }
}