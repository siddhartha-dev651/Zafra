package com.family.zafra

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File

private fun load(vm: MixViewModel, context: Context, uri: Uri) = runCatching {
    val text = context.contentResolver.openInputStream(uri)!!.use { input ->
        val bytes = ByteArray(1_000_001)
        var size = 0
        while (size < bytes.size) { val n = input.read(bytes, size, bytes.size - size); if (n < 0) break; size += n }
        require(size < bytes.size) { "File is too large" }
        String(bytes, 0, size)
    }
    vm.applyRecipe(context, text)
}.fold({ vm.done.value = "Recipe applied" }, { vm.done.value = "Could not open recipe: ${it.message}" })

@Composable
fun ZafraRoot(incoming: Uri?, vm: MixViewModel = viewModel()) {
    val context = LocalContext.current.applicationContext
    var studio by remember { mutableStateOf(false) }
    val storage = rememberLauncherForActivityResult(RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT < 29) storage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33) storage.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (Jobs.current?.isActive != true) context.cacheDir.listFiles { x -> x.extension == "mp4" }?.forEach { it.delete() }
        val saved = File(context.filesDir, "last.zfr")
        if (incoming != null) load(vm, context, incoming)
        else if (saved.exists()) runCatching { vm.applyRecipe(context, saved.readText()) }
    }
    if (studio) {
        BackHandler { if (!vm.recording.value) studio = false }
        ZafraScreen(vm) { studio = false }
    } else Home(vm) { studio = true }
}

@Composable
private fun Home(vm: MixViewModel, openStudio: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val m by vm.mix.collectAsState()
    val done by vm.done.collectAsState()
    val look by vm.look.collectAsState()
    var db by remember { mutableFloatStateOf(-35f) }
    var pause by remember { mutableFloatStateOf(.5f) }
    val busy = m.status.isNotEmpty() && !m.status.startsWith("Failed")
    val ready = m.video != null && !busy
    val normalBtn = ButtonDefaults.buttonColors(containerColor = ZafraBtn, contentColor = Color.White)
    val sliderColors = SliderDefaults.colors(thumbColor = ZafraPurple, activeTrackColor = ZafraPurple, inactiveTrackColor = ZafraBtn)

    val pickVideo = rememberLauncherForActivityResult(PickVisualMedia()) { it?.let(vm::setVideo) }
    val pickLogo = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) runCatching { encodeLogo(context, uri) }
            .onSuccess { vm.look.value = vm.look.value.copy(logo = it) }.onFailure { vm.done.value = "Could not load logo" }
    }
    val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(vm.recipeJson().toByteArray()) } }
            .onSuccess { vm.done.value = "Recipe saved" }.onFailure { vm.done.value = "Could not save recipe" }
    }
    val open = rememberLauncherForActivityResult(OpenDocument()) { it?.let { uri -> load(vm, context, uri) } }
    val share = LocalContext.current

    Column(
        Modifier.fillMaxSize().background(ZafraBg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Zafra", style = MaterialTheme.typography.headlineLarge, color = ZafraText)
        Button({ pickVideo.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }, enabled = !busy) {
            Text(if (m.video == null) "Choose video" else "Change video (${m.videoMs / 1000}s)")
        }
        val statusText = m.status.ifEmpty { done }
        if (statusText.isNotEmpty()) Text(statusText, color = ZafraMuted)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = ZafraPurple, trackColor = ZafraBtn)

        Tool("Silence remover") {
            Text("Threshold ${db.toInt()} dB", color = ZafraMuted)
            Slider(db, { db = it }, valueRange = -60f..-20f, colors = sliderColors)
            Text("Minimum pause ${"%.1f".format(pause)}s", color = ZafraMuted)
            Slider(pause, { pause = it }, valueRange = .3f..2f, colors = sliderColors)
            Button({ vm.removeSilence(context, db, (pause * 1000).toLong()) }, enabled = ready) { Text("Remove silence") }
        }
        Tool("WhatsApp Status splitter") {
            Button({ vm.splitStatus(context) }, enabled = ready) { Text("Split into 89s parts") }
        }
        Tool("Size compressor") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 16, 25).forEach { mb ->
                    Button({ vm.compress(context, mb) }, enabled = ready, colors = normalBtn) { Text("$mb MB") }
                }
            }
        }
        Tool("Edit recipes (.zfr)") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                aspects.keys.forEach { a ->
                    FilterChip(
                        selected = look.aspect == a,
                        onClick = { vm.look.value = look.copy(aspect = a) },
                        label = { Text(a) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = ZafraBtn,
                            labelColor = ZafraText,
                            selectedContainerColor = ZafraPurple,
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ pickLogo.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, colors = normalBtn) {
                    Text(if (look.logo == null) "Add logo" else "Change logo")
                }
                if (look.logo != null) {
                    Button({ vm.look.value = look.copy(logo = null) }, colors = normalBtn) { Text("Remove logo") }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save.launch("family-look.zfr") }) { Text("Save recipe") }
                Button({
                    val file = File(context.cacheDir, "recipes/family-look.zfr").apply { parentFile!!.mkdirs(); writeText(vm.recipeJson()) }
                    val uri = FileProvider.getUriForFile(context, "com.family.zafra.files", file)
                    val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    share.startActivity(Intent.createChooser(send, "Share recipe"))
                }, colors = normalBtn) { Text("Share") }
                Button({ open.launch(arrayOf("*/*")) }, colors = normalBtn) { Text("Import") }
            }
        }
        Button(openStudio, Modifier.fillMaxWidth()) { Text("Open Pro Studio") }
    }
}

@Composable
private fun Tool(title: String, content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(containerColor = ZafraPanel, contentColor = ZafraText)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = ZafraText)
            content()
        }
    }
}