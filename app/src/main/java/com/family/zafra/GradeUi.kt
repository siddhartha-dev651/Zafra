package com.family.zafra

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

@Composable
fun GradeInspector(vm: MixViewModel) {
    val g by vm.grade.collectAsState()
    val context = LocalContext.current
    val luts = remember { context.assets.list("luts").orEmpty().filter { it.endsWith(".cube") } }
    Column(Modifier.height(280.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            presets.forEach { (name, p) -> AssistChip({ vm.grade.value = p.copy(lut = g.lut) }, { Text(name) }) }
            AssistChip({ vm.grade.value = Grade() }, { Text("Reset") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            luts.forEach { file ->
                FilterChip(g.lut == file, { vm.grade.value = g.copy(lut = file.takeIf { it != g.lut }) },
                    { Text("LUT: ${file.removeSuffix(".cube")}") })
            }
        }
        listOf("Lift / Shadows", "Gamma / Midtones", "Gain / Highlights", "Offset").withIndex().chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { (i, label) ->
                    Wheel(label, g.wheels[i]) { v ->
                        vm.grade.value = g.copy(wheels = g.wheels.toMutableList().also { it[i] = v })
                    }
                }
            }
        }
        Param("Exposure", g.exposure) { vm.grade.value = g.copy(exposure = it) }
        Param("Contrast", g.contrast) { vm.grade.value = g.copy(contrast = it) }
        Param("Highlights", g.highlights) { vm.grade.value = g.copy(highlights = it) }
        Param("Shadows", g.shadows) { vm.grade.value = g.copy(shadows = it) }
        Param("Saturation", g.saturation) { vm.grade.value = g.copy(saturation = it) }
        Param("Temperature", g.temperature) { vm.grade.value = g.copy(temperature = it) }
        Param("Tint", g.tint) { vm.grade.value = g.copy(tint = it) }
        Param("Soft Glow", g.glow, 0f..1f) { vm.grade.value = g.copy(glow = it) }
    }
}

@Composable
private fun Param(label: String, value: Float, range: ClosedFloatingPointRange<Float> = -1f..1f, onChange: (Float) -> Unit) {
    Text("$label ${(value * 100).toInt()}")
    Slider(value, onChange, valueRange = range)
}

/** Drag se color chunein, double-tap se reset. */
@Composable
private fun Wheel(label: String, value: Offset, onChange: (Offset) -> Unit) {
    val latest by rememberUpdatedState(onChange)
    fun pick(p: Offset, size: IntSize) {
        val v = Offset(p.x / size.width * 2 - 1, p.y / size.height * 2 - 1)
        latest(if (v.getDistance() > 1f) v / v.getDistance() else v)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(120.dp)
            .pointerInput(Unit) { detectDragGestures { c, _ -> pick(c.position, size) } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { latest(Offset.Zero) }, onTap = { pick(it, size) }) }
        ) {
            drawCircle(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
            drawCircle(Color(0xFF1F1A17), radius = size.minDimension * .38f)
            drawCircle(Color.White, 7.dp.toPx(), center + Offset(value.x * size.width / 2, value.y * size.height / 2))
        }
        Text(label)
    }
}
