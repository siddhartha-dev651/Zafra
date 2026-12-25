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

val ZafraBg = Color(0xFF121212)
val ZafraPanel = Color(0xFF1E1E1E)
val ZafraBtn = Color(0xFF2C2C2C)
val ZafraPurple = Color(0xFF7C5CFF)
val ZafraText = Color(0xFFEDEDED)
val ZafraMuted = Color(0xFFA0A0A0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.statusBarColor = 0xFF121212.toInt()
        @Suppress("DEPRECATION")
        window.navigationBarColor = 0xFF121212.toInt()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = ZafraPurple,
                    onPrimary = Color.White,
                    secondary = ZafraBtn,
                    onSecondary = Color.White,
                    secondaryContainer = ZafraBtn,
                    onSecondaryContainer = Color.White,
                    background = ZafraBg,
                    onBackground = ZafraText,
                    surface = ZafraPanel,
                    onSurface = ZafraText,
                    surfaceVariant = ZafraPanel,
                    onSurfaceVariant = ZafraMuted,
                    outline = Color(0xFF3A3A3A)
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = ZafraBg, contentColor = ZafraText) {
                    ZafraRoot(intent?.data)
                }
            }
        }
    }
}

@Composable
fun ZafraScreen(vm: MixViewModel = viewModel(), onHome: () -> Unit = {}) {
    val context = LocalContext.current
    val m by vm.mix.collectAsState()
    val done by vm.done.collectAsState()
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
    val pickAudio = rememberLauncherForActivityResult(OpenDocument()) { it?.let { uri -> vm.add(target, uri, head); tab = "" } }
    val mic = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        if (ok && m.video != null) {
            vm.recording.value = true
            vm.voiceover(preview.video.currentPosition)
            preview.video.play()
        }
    }
    val busy = m.status.isNotEmpty() && !m.status.startsWith("Failed")
    val normalBtn = ButtonDefaults.buttonColors(containerColor = ZafraBtn, contentColor = Color.White)

    Column(Modifier.fillMaxSize().background(ZafraBg).safeDrawingPadding()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
            AndroidView({ PlayerView(it).apply { player = preview.video } }, Modifier.fillMaxSize())
            CaptionPreview(vm, head, Modifier.align(Alignment.BottomCenter))
            if (tab == "Voice") Text(
                script, color = Color.White.copy(alpha = opacity), fontSize = 24.sp, lineHeight = 34.sp,
                modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(scroll).padding(top = 80.dp, bottom = 200.dp)
            )
        }
        Row(
            Modifier.fillMaxWidth().background(ZafraPanel).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(m.status.ifEmpty { done }, Modifier.weight(1f), maxLines = 2, color = ZafraMuted, fontSize = 13.sp)
            Button(onHome, enabled = !recording, colors = normalBtn, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                Text("Tools")
            }
            FilterChip(
                selected = proxy != null,
                onClick = { if (proxy != null) vm.proxy.value = null else vm.makeProxy() },
                label = { Text("Half Res") },
                enabled = m.video != null && !busy,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = ZafraBtn,
                    labelColor = Color.White,
                    selectedContainerColor = ZafraPurple,
                    selectedLabelColor = Color.White
                )
            )
            Button(vm::export, enabled = m.video != null && !busy) { Text("Export") }
        }
        if (tab == "Color") GradeInspector(vm) else if (tab == "Voice") {
            Column(Modifier.height(280.dp).background(ZafraPanel).verticalScroll(rememberScrollState()).padding(12.dp)) {
                OutlinedTextField(script, { script = it }, Modifier.fillMaxWidth(), label = { Text("Paste your script") }, maxLines = 4)
                Knob("Scroll speed", speed, 10f..100f) { speed = it }
                Knob("Text opacity", opacity, .2f..1f) { opacity = it }
                Button(
                    { if (recording) { vm.recording.value = false; preview.video.pause() } else mic.launch(Manifest.permission.RECORD_AUDIO) },
                    enabled = m.video != null && (recording || !busy)
                ) { Text(if (recording) "Stop recording" else "Record on A1") }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(280.dp).background(ZafraPanel).padding(8.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    V3Lane(vm, m.videoMs, head) { tab = "Captions" }
                    Text("V1 Main Video", color = ZafraText, fontSize = 13.sp)
                    Box(Modifier.fillMaxWidth().height(32.dp).background(if (m.video != null) ZafraPurple else ZafraBtn))
                    Track.entries.forEach { track ->
                        Text(track.label, color = ZafraMuted, fontSize = 13.sp)
                        Lane(m, track, head) { selected = it }
                    }
                }
                Canvas(Modifier.padding(start = 6.dp).width(14.dp).fillMaxHeight()) {
                    val db = 20 * log10(level.coerceAtLeast(.001f))
                    val h = size.height * ((db + 60) / 60).coerceIn(0f, 1f)
                    drawRect(ZafraBg)
                    val color = if (db > -3) Color(0xFFDC2626) else if (db > -12) Color(0xFFFAA307) else Color(0xFF16A34A)
                    drawRect(color, Offset(0f, size.height - h), Size(size.width, h))
                }
            }
        }
        NavigationBar(containerColor = ZafraPanel, contentColor = ZafraText) {
            listOf("Media", "Audio", "Library", "Voice", "Color", "Photo", "AI").forEach { name ->
                NavigationBarItem(
                    selected = tab == name,
                    onClick = { if (!recording) tab = if (tab == name) "" else name },
                    icon = {},
                    label = { Text(name, fontSize = 11.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Color.White,
                        selectedTextColor = Color.White,
                        indicatorColor = ZafraPurple,
                        unselectedIconColor = ZafraMuted,
                        unselectedTextColor = ZafraMuted
                    )
                )
            }
        }
    }

    if (tab == "Media" || tab == "Audio" || tab == "Library") ModalBottomSheet({ tab = "" }, containerColor = ZafraPanel, contentColor = ZafraText) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tab) {
                "Media" -> {
                    Button({ pickVideo.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Choose video")
                    }
                    Button({ vm.extractAudio(); tab = "" }, enabled = m.video != null && !busy, colors = normalBtn, modifier = Modifier.fillMaxWidth()) {
                        Text("Extract audio to A1")
                    }
                }
                "Audio" -> {
                    Knob("Original video ${(m.videoVol * 100).toInt()}%", m.videoVol, 0f..2f) { v -> vm.edit { it.copy(videoVol = v) } }
                    Knob("BG music ${(m.musicVol * 100).toInt()}%", m.musicVol, 0f..1f) { v -> vm.edit { it.copy(musicVol = v) } }
                    Track.entries.forEach { t ->
                        Button({ target = t; pickAudio.launch(arrayOf("audio/*")) }, enabled = m.video != null && !busy, colors = normalBtn, modifier = Modifier.fillMaxWidth()) {
                            Text("Add audio file to ${t.label}")
                        }
                    }
                }
                else -> {
                    if (m.video == null) Text("Choose a video first to add music.", color = ZafraMuted)
                    Button({ target = Track.A3; pickAudio.launch(arrayOf("audio/*")) }, enabled = m.video != null && !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Pick song from phone (A3 Music)")
                    }
                    Button({ target = Track.A2; pickAudio.launch(arrayOf("audio/*")) }, enabled = m.video != null && !busy, colors = normalBtn, modifier = Modifier.fillMaxWidth()) {
                        Text("Pick SFX from phone (A2)")
                    }
                    if (vm.library.isEmpty()) {
                        Text("No built-in tracks yet. Pick any song from your phone above.", color = ZafraMuted)
                    }
                    vm.library.groupBy { it.mood }.forEach { (mood, items) ->
                        Text(mood, style = MaterialTheme.typography.titleMedium, color = ZafraText)
                        items.forEach { item ->
                            Button({ vm.addFromLibrary(item, head); tab = "" }, enabled = m.video != null && !busy, colors = normalBtn, modifier = Modifier.fillMaxWidth()) {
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
        ModalBottomSheet({ selected = null }, containerColor = ZafraPanel, contentColor = ZafraText) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${c.title} on ${c.track.label}", style = MaterialTheme.typography.titleMedium, color = ZafraText)
                Knob("Start ${c.startMs / 1000}s", c.startMs.toFloat(), 0f..m.videoMs.toFloat()) { vm.change(c.copy(startMs = it.toLong())) }
                Knob("Trim start ${c.trimMs / 1000}s", c.trimMs.toFloat(), 0f..(c.srcMs - 500).coerceAtLeast(0).toFloat()) { vm.change(c.copy(trimMs = it.toLong())) }
                Knob("Clip volume ${(c.volume * 100).toInt()}%", c.volume, 0f..1f) { vm.change(c.copy(volume = it)) }
                Knob("Fade in ${c.fadeInMs / 1000f}s", c.fadeInMs.toFloat(), 0f..5000f) { vm.change(c.copy(fadeInMs = it.toLong())) }
                Knob("Fade out ${c.fadeOutMs / 1000f}s", c.fadeOutMs.toFloat(), 0f..5000f) { vm.change(c.copy(fadeOutMs = it.toLong())) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Loop", Modifier.weight(1f), color = ZafraText)
                    Switch(c.loop, { vm.change(c.copy(loop = it)) })
                }
                Button({ vm.edit { it.copy(clips = it.clips.filter { x -> x.id != c.id }) } }, colors = normalBtn, modifier = Modifier.fillMaxWidth()) {
                    Text("Delete clip")
                }
            }
        }
    }
}

@Composable
private fun Knob(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Text(label, color = ZafraMuted, fontSize = 13.sp)
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        colors = SliderDefaults.colors(
            thumbColor = ZafraPurple,
            activeTrackColor = ZafraPurple,
            inactiveTrackColor = ZafraBtn
        )
    )
}

@Composable
private fun Lane(m: Mix, track: Track, head: Long, onSelect: (Long) -> Unit) {
    val clips = m.clips.filter { it.track == track }
    Canvas(Modifier.fillMaxWidth().height(36.dp).background(ZafraBg).pointerInput(clips, m.videoMs) {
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
        drawRect(Color.White, Offset(head * pxPerMs, 0f), Size(3f, size.height))
    }
}