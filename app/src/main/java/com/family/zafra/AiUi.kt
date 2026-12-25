@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.family.zafra

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class SpeechModel(val id: String, val label: String, val language: String)
val speechModels = listOf(
    SpeechModel("hinglish-swift", "Hinglish (Hindi2Hinglish-Swift)", "en"),
    SpeechModel("shruti-hindi", "हिन्दी (Shruti)", "hi")
)
private val modelFiles = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt")
fun modelDir(context: Context, model: SpeechModel) = File(context.filesDir, "models/${model.id}")
fun installed(context: Context, model: SpeechModel) = modelFiles.all { File(modelDir(context, model), it).exists() }

fun MixViewModel.downloadModel(context: Context, base: String, model: SpeechModel) = longJob("Model download ho raha hai") {
    require(base.startsWith("https://")) { "https:// URL daalein" }
    try {
        withContext(Dispatchers.IO) {
            val dir = modelDir(context, model).apply { mkdirs() }
            modelFiles.forEachIndexed { i, name ->
                val target = File(dir, name)
                if (target.exists()) return@forEachIndexed
                val connection = URL("${base.trimEnd('/')}/${model.id}/$name").openConnection() as HttpURLConnection
                try {
                    check(connection.responseCode == 200) { "HTTP ${connection.responseCode}: $name" }
                    val total = connection.contentLengthLong
                    val part = File(dir, "$name.part")
                    connection.inputStream.use { input ->
                        part.outputStream().use { output ->
                            val buffer = ByteArray(65_536)
                            var read = 0L
                            while (true) {
                                ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                                read += n
                                progress.value = model.id to (i + if (total > 0) read.toFloat() / total else 0f) / 3
                            }
                        }
                    }
                    check(total <= 0 || part.length() == total) { "Download adhoora: $name" }
                    check(part.renameTo(target)) { "File save nahi hui: $name" }
                } finally { connection.disconnect() }
            }
        }
    } finally { progress.value = null }
}

@Composable
fun AiSheet(vm: MixViewModel, busy: Boolean, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val m by vm.mix.collectAsState()
    val captions by vm.captions.collectAsState()
    ModalBottomSheet(close, containerColor = Color(0xFFFFF3E6)) {
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text(m.status)
                speechModels.forEach { model ->
                    val has = remember(busy) { installed(context, model) }
                    Button({ vm.autoCaption(context, model) }, enabled = !busy && m.video != null && has) {
                        Text("V3 captions: ${model.label}")
                    }
                }
                OutlinedButton({ vm.cleanVoice(context) }, enabled = !busy && m.video != null) { Text("Clean voice (A1)") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto-duck A3 music to 20%", Modifier.weight(1f))
                    Switch(m.ducking, { on -> vm.edit { it.copy(ducking = on) } })
                }
            }
            itemsIndexed(captions, key = { _, c -> c.startMs }) { i, c ->
                var text by remember(c.startMs) { mutableStateOf(c.text) }
                OutlinedTextField(text, { new ->
                    text = new
                    vm.captions.value = vm.captions.value.toMutableList().also { it[i] = c.copy(text = new) }
                }, Modifier.fillMaxWidth(), label = { Text("%.1fs".format(c.startMs / 1000f)) })
            }
            item { ModelManager(vm, busy) }
        }
    }
}

@Composable
private fun ModelManager(vm: MixViewModel, busy: Boolean) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { context.getSharedPreferences("ai", Context.MODE_PRIVATE) }
    var url by remember { mutableStateOf(prefs.getString("url", "") ?: "") }
    val progress by vm.progress.collectAsState()
    var deleted by remember { mutableIntStateOf(0) }
    Text("Model Manager", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(url, { url = it; prefs.edit().putString("url", it).apply() }, Modifier.fillMaxWidth(),
        label = { Text("Model server URL (https)") }, singleLine = true)
    speechModels.forEach { model ->
        val has = remember(deleted, busy) { installed(context, model) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(model.label, Modifier.weight(1f))
            TextButton({
                if (has) { modelDir(context, model).deleteRecursively(); deleted++ }
                else vm.downloadModel(context, url.trim(), model)
            }, enabled = !busy) { Text(if (has) "Delete" else "Download") }
        }
        if (progress?.first == model.id) LinearProgressIndicator({ progress?.second ?: 0f }, Modifier.fillMaxWidth())
    }
}

@Composable
fun CaptionPreview(vm: MixViewModel, head: Long, modifier: Modifier) {
    val captions by vm.captions.collectAsState()
    val (words, active) = wordsAt(captions, head) ?: return
    Text(buildAnnotatedString {
        words.forEachIndexed { i, word ->
            withStyle(SpanStyle(color = if (i == active) Color(0xFFFAA307) else Color.White)) { append("$word ") }
        }
    }, modifier.padding(bottom = 56.dp).background(Color(0x80000000)).padding(6.dp), fontSize = 22.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun V3Lane(vm: MixViewModel, videoMs: Long, head: Long, onOpen: () -> Unit) {
    val captions by vm.captions.collectAsState()
    Text("V3 Titles / GFX", color = Color(0xFF7C3AED))
    Canvas(Modifier.fillMaxWidth().height(32.dp).background(Color(0xFFFFF3E6)).clickable(onClick = onOpen)) {
        if (videoMs <= 0) return@Canvas
        val px = size.width / videoMs
        captions.forEach {
            drawRect(Color(0xFF7C3AED), Offset(it.startMs * px, 0f), Size(((it.endMs - it.startMs) * px - 2f).coerceAtLeast(1f), size.height))
        }
        drawRect(Color(0xFF1F1A17), Offset(head * px, 0f), Size(3f, size.height))
    }
}
