@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.family.zafra

import android.content.Context
import android.graphics.Color
import android.opengl.GLES20
import androidx.compose.ui.geometry.Offset
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.SingleColorLut
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

data class Grade(
    val exposure: Float = 0f, val contrast: Float = 0f, val highlights: Float = 0f, val shadows: Float = 0f,
    val saturation: Float = 0f, val temperature: Float = 0f, val tint: Float = 0f, val glow: Float = 0f,
    val wheels: List<Offset> = List(4) { Offset.Zero }, // lift, gamma, gain, offset
    val lut: String? = null
)

val presets = listOf(
    "Golden Hour" to Grade(exposure = .1f, temperature = .5f, saturation = .15f, shadows = .1f, glow = .2f),
    "Kesar Warm" to Grade(temperature = .7f, tint = .15f, saturation = .2f, contrast = .15f),
    "Soft Pastel" to Grade(exposure = .15f, contrast = -.4f, saturation = -.2f, shadows = .3f, glow = .35f),
    "Vintage Film" to Grade(contrast = -.2f, saturation = -.35f, temperature = .25f, highlights = -.25f, shadows = .25f),
    "Clean Bright" to Grade(exposure = .25f, contrast = .2f, saturation = .08f, temperature = -.1f),
    "B&W" to Grade(saturation = -1f, contrast = .3f)
)

private const val VERTEX = """
attribute vec4 aPos;
varying vec2 vUv;
void main() { gl_Position = aPos; vUv = aPos.xy * 0.5 + 0.5; }
"""
private const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTex;
uniform vec2 uPx;
uniform float uExp, uCon, uHi, uSh, uSat, uTemp, uTint, uGlow;
uniform vec3 uLift, uGamma, uGain, uOffset;
varying vec2 vUv;
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
void main() {
  vec4 t = texture2D(uTex, vUv);
  vec3 c = t.rgb;
  if (uGlow > 0.0) {
    vec3 blur = vec3(0.0);
    for (int i = -2; i <= 2; i++)
      for (int j = -2; j <= 2; j++)
        blur += texture2D(uTex, vUv + vec2(i, j) * uPx * 3.0).rgb;
    c = mix(c, 1.0 - (1.0 - c) * (1.0 - blur / 25.0 * 0.6), uGlow);
  }
  c *= exp2(uExp);
  c += vec3(uTemp, 0.0, -uTemp) * 0.15 + vec3(0.05, -0.1, 0.05) * uTint;
  c = (c - 0.5) * (1.0 + uCon * 0.5) + 0.5;
  float l = dot(c, LUMA);
  c += uSh * 0.25 * (1.0 - smoothstep(0.0, 0.5, l)) + uHi * 0.25 * smoothstep(0.5, 1.0, l);
  c = c * (1.0 + uGain) + uLift * (1.0 - c) + uOffset;
  c = pow(max(c, 0.0), vec3(1.0) / (vec3(1.0) + uGamma));
  c = mix(vec3(dot(c, LUMA)), c, 1.0 + uSat);
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), t.a);
}
"""

private fun rgb(o: Offset, k: Float) =
    floatArrayOf(o.x * k, (-.5f * o.x + .866f * o.y) * k, (-.5f * o.x - .866f * o.y) * k)

class GradeEffect(private val grade: () -> Grade) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean) = GradeShader(useHdr, grade)
}

class GradeShader(useHdr: Boolean, private val grade: () -> Grade) : BaseGlShaderProgram(useHdr, 1) {
    private val program = GlProgram(VERTEX, FRAGMENT).apply {
        setBufferAttribute("aPos", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }
    private var pixel = floatArrayOf(0f, 0f)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        pixel = floatArrayOf(1f / inputWidth, 1f / inputHeight)
        return Size(inputWidth, inputHeight)
    }
    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val g = grade()
        program.use()
        program.setSamplerTexIdUniform("uTex", inputTexId, 0)
        program.setFloatsUniform("uPx", pixel)
        listOf("uExp" to g.exposure, "uCon" to g.contrast, "uHi" to g.highlights, "uSh" to g.shadows,
            "uSat" to g.saturation, "uTemp" to g.temperature, "uTint" to g.tint, "uGlow" to g.glow)
            .forEach { (name, value) -> program.setFloatUniform(name, value) }
        program.setFloatsUniform("uLift", rgb(g.wheels[0], .2f))
        program.setFloatsUniform("uGamma", rgb(g.wheels[1], .4f))
        program.setFloatsUniform("uGain", rgb(g.wheels[2], .3f))
        program.setFloatsUniform("uOffset", rgb(g.wheels[3], .15f))
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
    override fun release() { super.release(); program.delete() }
}

/** Standard .cube (domain 0..1); file mein red sabse tez badalta hai. */
fun loadCube(context: Context, name: String): SingleColorLut {
    var n = 0
    val colors = ArrayList<Int>()
    context.assets.open("luts/$name").bufferedReader().forEachLine { line ->
        val p = line.trim().split(Regex("\\s+"))
        if (p[0] == "LUT_3D_SIZE") n = p[1].toInt()
        else if (p.size == 3 && p[0].toFloatOrNull() != null) {
            val (r, g, b) = p.map { (it.toFloat().coerceIn(0f, 1f) * 255).roundToInt() }
            colors += Color.rgb(r, g, b)
        }
    }
    require(n > 1 && colors.size == n * n * n) { "Galat .cube file: $name" }
    return SingleColorLut.createFromCube(Array(n) { r -> Array(n) { g -> IntArray(n) { b -> colors[r + g * n + b * n * n] } } })
}

fun videoEffects(context: Context, grade: StateFlow<Grade>): List<androidx.media3.common.Effect> =
    listOfNotNull(GradeEffect { grade.value }, grade.value.lut?.let { loadCube(context, it) })
