@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.family.zafra

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlin.math.log10

private val Kesar = Color(0xFFE85D04)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Kesar, secondaryContainer = Color(0xFFFFF3E6), background = Color.White,
                surface = Color(0xFFFFFBF7), onSurface = Color(0xFF1F1A17)
            )) { Surface(Modifier.fillMaxSize()) { ZafraRoot(intent?.data) } }
        }
    }
}

@Composable
fun ZafraScreen(vm: MixViewModel = viewModel(), onHome: () -> Unit = {}) {
    val context = LocalContext.current
    val m by vm.mix.collectAsState()
    val recording by vm.recording.collectAsState()
    val preview = remember { Preview(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { vm.recording.value = false; preview.release() } }
    val g by vm.grade.collectAsState()
    LaunchedEffect(g.lut) { preview.video.setVideoEffects(videoEffects(context, vm.grade)) }
    LaunchedEffect(g) { if (!preview.video.isPlaying) preview.video.seekTo(preview.video.currentPosition) }
    val proxy by vm.proxy.collectAsState()
    val source = proxy ?: m.video
    LaunchedEffect(m.video) { preview.video.seekTo(0) }
    LaunchedEffect(source) {
        source?.let { preview.video.setMediaItem(MediaItem.fromUri(it), preview.video.currentPosition); preview.video.prepare() }
    }
    val working = Jobs.state.collectAsState().value != null
    LifecycleStartEffect(Unit) {
        preview.setActive(Jobs.state.value == null)
        onStopOrDispose { vm.recording.value = false; preview.setActive(false) }
    }
    LaunchedEffect(working) { preview.setActive(!working) }

    var level by remember { mutableFloatStateOf(0f) }
    var head by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            level = maxOf(preview.sync(vm.mix.value, vm.recording.value), level * .85f)
            head = preview.video.currentPosition
            delay(50)
        }
    }
    var tab by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Long?>(null) }
    var target by remember { mutableStateOf(Track.A3) }
    var script by remember { mutableStateOf("") }
    var speed by remember { mutableFloatStateOf(30f) }
    var opacity by remember { mutableFloatStateOf(.9f) }
    val scroll = rememberScrollState()
    val density = LocalDensity.current.density
    LaunchedEffect(recording) {
        if (recording) {
            scroll.scrollTo(0)
            while (true) { scroll.scrollBy(speed * density / 20); delay(50) }
        }
    }

    val pickVideo = rememberLauncherForActivityResult(PickVisualMedia()) { it?.let(vm::setVideo) }
    val pickAudio = rememberLauncherForActivityResult(OpenDocument()) { it?.let { uri -> vm.add(target, uri, head) } }
    val mic = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        if (ok && m.video != null) {
            vm.recording.value = true
            vm.voiceover(preview.video.currentPosition)
            preview.video.play()
        }
    }
    val busy = m.status.isNotEmpty() && !m.status.startsWith("Failed")

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF1F1A17))) {
            AndroidView({ PlayerView(it).apply { player = preview.video } }, Modifier.fillMaxSize())
            CaptionPreview(vm, head, Modifier.align(Alignment.BottomCenter))
            if (tab == "Voice") Text(
                script, color = Color.White.copy(alpha = opacity), fontSize = 24.sp, lineHeight = 34.sp,
                modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(scroll).padding(top = 80.dp, bottom = 200.dp)
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(m.status, Modifier.weight(1f), maxLines = 2)
            TextButton(onHome, enabled = !recording) { Text("Tools") }
            FilterChip(proxy != null, { if (proxy != null) vm.proxy.value = null else vm.makeProxy() }, { Text("Half Res") },
                enabled = m.video != null && !busy)
            Button(vm::export, enabled = m.video != null && !busy) { Text("Export") }
        }
        if (tab == "Color") GradeInspector(vm) else if (tab == "Voice") {
            Column(Modifier.height(280.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
                OutlinedTextField(script, { script = it }, Modifier.fillMaxWidth(), label = { Text("Script paste karein") }, maxLines = 4)
                Knob("Scroll speed", speed, 10f..100f) { speed = it }
                Knob("Text opacity", opacity, .2f..1f) { opacity = it }
                Button(
                    { if (recording) { vm.recording.value = false; preview.video.pause() } else mic.launch(Manifest.permission.RECORD_AUDIO) },
                    enabled = m.video != null && (recording || !busy)
                ) { Text(if (recording) "Stop recording" else "Record on A1") }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(280.dp).padding(8.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    V3Lane(vm, m.videoMs, head) { tab = "Captions" }
                    Text("V1 Main Video")
                    Box(Modifier.fillMaxWidth().height(32.dp).background(if (m.video != null) Color(0xFF2563EB) else Color(0xFFFFF3E6)))
                    Track.entries.forEach { track ->
                        Text(track.label, color = Color(track.color))
                        Lane(m, track, head) { selected = it }
                    }
                }
                Canvas(Modifier.padding(start = 6.dp).width(14.dp).fillMaxHeight()) {
                    val db = 20 * log10(level.coerceAtLeast(.001f))
                    val h = size.height * ((db + 60) / 60).coerceIn(0f, 1f)
                    drawRect(Color(0xFF1F1A17))
                    val color = if (db > -3) Color(0xFFDC2626) else if (db > -12) Color(0xFFFAA307) else Color(0xFF16A34A)
                    drawRect(color, Offset(0f, size.height - h), Size(size.width, h))
                }
            }
        }
        NavigationBar {
            listOf("Media", "Audio", "Library", "Voice", "Color", "Photo", "AI").forEach { name ->
                NavigationBarItem(tab == name, { if (!recording) tab = if (tab == name) "" else name },
                    icon = {}, label = { Text(name) })
            }
        }
    }

    if (tab == "Media" || tab == "Audio" || tab == "Library") ModalBottomSheet({ tab = "" }) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
            when (tab) {
                "Media" -> {
                    Button({ pickVideo.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }, enabled = !busy) { Text("Choose video") }
                    OutlinedButton({ vm.extractAudio(); tab = "" }, enabled = m.video != null && !busy) { Text("Extract audio to A1") }
                }
                "Audio" -> {
                    Knob("Original video ${(m.videoVol * 100).toInt()}%", m.videoVol, 0f..2f) { v -> vm.edit { it.copy(videoVol = v) } }
                    Knob("BG music ${(m.musicVol * 100).toInt()}%", m.musicVol, 0f..1f) { v -> vm.edit { it.copy(musicVol = v) } }
                    Track.entries.forEach { t ->
                        OutlinedButton({ target = t; pickAudio.launch(arrayOf("audio/*")) }, enabled = m.video != null && !busy) {
                            Text("Add file to ${t.label}")
                        }
                    }
                }
                else -> {
                    if (vm.library.isEmpty()) Text("Library khali hai. assets/library/catalog.json mein tracks add karein.")
                    vm.library.groupBy { it.mood }.forEach { (mood, items) ->
                        Text(mood, style = MaterialTheme.typography.titleMedium)
                        items.forEach { item ->
                            TextButton({ vm.addFromLibrary(item, head); tab = "" }, enabled = m.video != null && !busy) {
                                Text("${item.title} (${item.track.label})")
                            }
                        }
                    }
                }
            }
        }
    }

    if (tab == "Photo") PhotoSheet(vm, busy) { tab = "" }
    if (tab == "AI" || tab == "Captions") AiSheet(vm, busy) { tab = "" }

    m.clips.find { it.id == selected }?.let { c ->
        ModalBottomSheet({ selected = null }) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                Text("${c.title} on ${c.track.label}")
                Knob("Start ${c.startMs / 1000}s", c.startMs.toFloat(), 0f..m.videoMs.toFloat()) { vm.change(c.copy(startMs = it.toLong())) }
                Knob("Trim start ${c.trimMs / 1000}s", c.trimMs.toFloat(), 0f..(c.srcMs - 500).coerceAtLeast(0).toFloat()) { vm.change(c.copy(trimMs = it.toLong())) }
                Knob("Clip volume ${(c.volume * 100).toInt()}%", c.volume, 0f..1f) { vm.change(c.copy(volume = it)) }
                Knob("Fade in ${c.fadeInMs / 1000f}s", c.fadeInMs.toFloat(), 0f..5000f) { vm.change(c.copy(fadeInMs = it.toLong())) }
                Knob("Fade out ${c.fadeOutMs / 1000f}s", c.fadeOutMs.toFloat(), 0f..5000f) { vm.change(c.copy(fadeOutMs = it.toLong())) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Loop", Modifier.weight(1f))
                    Switch(c.loop, { vm.change(c.copy(loop = it)) })
                }
                TextButton({ vm.edit { it.copy(clips = it.clips.filter { x -> x.id != c.id }) } }) { Text("Delete clip") }
            }
        }
    }
}

@Composable
private fun Knob(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Text(label)
    Slider(value, onChange, valueRange = range)
}

/** Ek lane; overlapping clips par tap karne se sabse naya clip select hota hai. */
@Composable
private fun Lane(m: Mix, track: Track, head: Long, onSelect: (Long) -> Unit) {
    val clips = m.clips.filter { it.track == track }
    Canvas(Modifier.fillMaxWidth().height(36.dp).background(Color(0xFFFFF3E6)).pointerInput(clips, m.videoMs) {
        detectTapGestures { o ->
            val ms = (o.x / size.width * m.videoMs).toLong()
            clips.lastOrNull { ms >= it.startMs && ms <= it.startMs + m.length(it) }?.let { onSelect(it.id) }
        }
    }) {
        if (m.videoMs <= 0) return@Canvas
        val pxPerMs = size.width / m.videoMs
        clips.forEach { c ->
            val x = c.startMs * pxPerMs
            val width = m.length(c) * pxPerMs
            drawRect(Color(track.color), Offset(x, 0f), Size(width, size.height))
            var i = 0f
            while (i < width && c.wave.isNotEmpty()) {
                val ms = c.trimMs + (i / pxPerMs).toLong() % (c.srcMs - c.trimMs).coerceAtLeast(1)
                val amp = c.wave[(ms * c.wave.size / c.srcMs.coerceAtLeast(1)).toInt().coerceIn(0, c.wave.lastIndex)]
                val h = amp * size.height * .9f
                drawRect(Color.White, Offset(x + i, (size.height - h) / 2), Size(3f, h))
                i += 6f
            }
        }
        drawRect(Color(0xFF1F1A17), Offset(head * pxPerMs, 0f), Size(3f, size.height))
    }
}
