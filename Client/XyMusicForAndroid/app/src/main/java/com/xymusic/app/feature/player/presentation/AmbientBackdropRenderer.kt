package com.xymusic.app.feature.player.presentation

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal class AmbientBackdropDrawState {
    var width: Float = 0f
    var height: Float = 0f
    var angleDeg: Float = 0f
    var startX: Float = 0f
    var startY: Float = 0f
    var endX: Float = 0f
    var endY: Float = 0f
    var orb1X: Float = 0f
    var orb1Y: Float = 0f
    var orb1Radius: Float = 1f
    var orb2X: Float = 0f
    var orb2Y: Float = 0f
    var orb2Radius: Float = 1f
    var orbAlpha: Float = 0.84f
    var startColor: Color = Color.Black
    var centerColor: Color = Color.Black
    var endColor: Color = Color.Black
    var highlightColor: Color = Color.Black

    fun updateLinearEndpoints(width: Float, height: Float, angleDeg: Float) {
        if (this.width == width && this.height == height && this.angleDeg == angleDeg) return
        this.width = width
        this.height = height
        this.angleDeg = angleDeg
        val rad = angleDeg * (PI / 180.0)
        val dirX = sin(rad).toFloat()
        val dirY = (-cos(rad)).toFloat()
        val halfSpan = 0.5f * (abs(dirX) * width + abs(dirY) * height)
        val centerX = width * 0.5f
        val centerY = height * 0.5f
        startX = centerX - dirX * halfSpan
        startY = centerY - dirY * halfSpan
        endX = centerX + dirX * halfSpan
        endY = centerY + dirY * halfSpan
    }
}

internal interface AmbientBackdropRenderer {
    fun draw(drawScope: DrawScope, state: AmbientBackdropDrawState)
}

internal fun createAmbientBackdropRenderer(): AmbientBackdropRenderer =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        AgslAmbientBackdropRenderer()
    } else {
        ShaderMatrixAmbientBackdropRenderer()
    }

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class AgslAmbientBackdropRenderer : AmbientBackdropRenderer {
    private val shader = RuntimeShader(AMBIENT_BACKDROP_AGSL)
    private val paint = Paint(Paint.DITHER_FLAG)
    private val softwareRenderer by lazy(LazyThreadSafetyMode.NONE) { ShaderMatrixAmbientBackdropRenderer() }
    private val bound = AmbientBackdropDrawState().apply {
        width = Float.NaN
        orb1Radius = Float.NaN
        orb2Radius = Float.NaN
        orbAlpha = Float.NaN
        startColor = Color.Unspecified
        centerColor = Color.Unspecified
        endColor = Color.Unspecified
        highlightColor = Color.Unspecified
    }

    override fun draw(drawScope: DrawScope, state: AmbientBackdropDrawState) {
        if (state.width <= 0f || state.height <= 0f) return
        drawScope.drawIntoCanvas { canvas ->
            val nativeCanvas = canvas.nativeCanvas
            if (!nativeCanvas.isHardwareAccelerated) {
                softwareRenderer.draw(drawScope, state)
                return@drawIntoCanvas
            }
            bindUniforms(state)
            // Re-binding the shader snapshots the updated uniforms onto the recording canvas.
            paint.shader = shader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
        }
    }

    private fun bindUniforms(state: AmbientBackdropDrawState) {
        // During steady playback only the two centers move. Avoid re-uploading the
        // gradient, colors and radii on each draw, including on high refresh panels.
        if (bound.width != state.width || bound.height != state.height || bound.angleDeg != state.angleDeg) {
            shader.setFloatUniform("uStartPt", state.startX, state.startY)
            shader.setFloatUniform("uEndPt", state.endX, state.endY)
            bound.width = state.width
            bound.height = state.height
            bound.angleDeg = state.angleDeg
        }
        if (bound.startColor != state.startColor) {
            setColor("uStartColor", state.startColor)
            bound.startColor = state.startColor
        }
        if (bound.centerColor != state.centerColor) {
            setColor("uCenterColor", state.centerColor)
            bound.centerColor = state.centerColor
        }
        if (bound.endColor != state.endColor) {
            setColor("uEndColor", state.endColor)
            bound.endColor = state.endColor
        }
        if (bound.highlightColor != state.highlightColor) {
            setColor("uHighlightColor", state.highlightColor)
            bound.highlightColor = state.highlightColor
        }
        if (bound.orb1Radius != state.orb1Radius || bound.orb2Radius != state.orb2Radius) {
            shader.setFloatUniform("uOrb1Radius", state.orb1Radius.coerceAtLeast(1f))
            shader.setFloatUniform("uOrb2Radius", state.orb2Radius.coerceAtLeast(1f))
            bound.orb1Radius = state.orb1Radius
            bound.orb2Radius = state.orb2Radius
        }
        if (bound.orbAlpha != state.orbAlpha) {
            shader.setFloatUniform("uOrbAlpha", state.orbAlpha)
            bound.orbAlpha = state.orbAlpha
        }
        shader.setFloatUniform("uOrb1Center", state.orb1X, state.orb1Y)
        shader.setFloatUniform("uOrb2Center", state.orb2X, state.orb2Y)
    }

    private fun setColor(name: String, color: Color) {
        shader.setFloatUniform(name, color.red, color.green, color.blue, color.alpha)
    }
}

internal class ShaderMatrixAmbientBackdropRenderer : AmbientBackdropRenderer {
    private val paint = Paint(Paint.DITHER_FLAG)
    private val linearStops = floatArrayOf(0f, 0.46f, 1f)
    private val orbStops = floatArrayOf(0f, 0.48f, 1f)
    private val linearColors = IntArray(3)
    private val orb1Colors = IntArray(3)
    private val orb2Colors = IntArray(3)
    private val orb1Matrix = Matrix()
    private val orb2Matrix = Matrix()

    private var cachedLinear: LinearGradient? = null
    private var cachedOrb1: RadialGradient? = null
    private var cachedOrb2: RadialGradient? = null

    private var lastWidth = Float.NaN
    private var lastHeight = Float.NaN
    private var lastAngleDeg = Float.NaN
    private var lastStartArgb = 0
    private var lastCenterArgb = 0
    private var lastEndArgb = 0
    private var lastHighlightArgb = 0
    private var lastOrb1Radius = Float.NaN
    private var lastOrb2Radius = Float.NaN
    private var lastOrbAlpha = Float.NaN

    internal var shaderBuildCount = 0
        private set

    override fun draw(drawScope: DrawScope, state: AmbientBackdropDrawState) {
        if (state.width <= 0f || state.height <= 0f) return
        val startArgb = state.startColor.toArgb()
        val centerArgb = state.centerColor.toArgb()
        val endArgb = state.endColor.toArgb()
        val highlightArgb = state.highlightColor.toArgb()
        val orb1Radius = state.orb1Radius.coerceAtLeast(1f)
        val orb2Radius = state.orb2Radius.coerceAtLeast(1f)

        val linear = resolveLinearShader(state, startArgb, centerArgb, endArgb)
        val orb1 = resolveOrb1Shader(state.startColor, startArgb, orb1Radius, state.orbAlpha)
        val orb2 = resolveOrb2Shader(state.highlightColor, highlightArgb, orb2Radius, state.orbAlpha)

        orb1Matrix.setTranslate(state.orb1X, state.orb1Y)
        orb1.setLocalMatrix(orb1Matrix)
        orb2Matrix.setTranslate(state.orb2X, state.orb2Y)
        orb2.setLocalMatrix(orb2Matrix)

        drawScope.drawIntoCanvas { canvas ->
            val nativeCanvas = canvas.nativeCanvas
            paint.shader = linear
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
            paint.shader = orb1
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
            paint.shader = orb2
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
        }
    }

    private fun resolveLinearShader(
        state: AmbientBackdropDrawState,
        startArgb: Int,
        centerArgb: Int,
        endArgb: Int,
    ): LinearGradient {
        val current = cachedLinear
        val unchanged =
            current != null &&
                lastWidth == state.width &&
                lastHeight == state.height &&
                lastAngleDeg == state.angleDeg &&
                lastStartArgb == startArgb &&
                lastCenterArgb == centerArgb &&
                lastEndArgb == endArgb
        if (unchanged) return current
        linearColors[0] = startArgb
        linearColors[1] = centerArgb
        linearColors[2] = endArgb
        val rebuilt =
            LinearGradient(
                state.startX,
                state.startY,
                state.endX,
                state.endY,
                linearColors,
                linearStops,
                Shader.TileMode.CLAMP,
            )
        cachedLinear = rebuilt
        lastWidth = state.width
        lastHeight = state.height
        lastAngleDeg = state.angleDeg
        lastCenterArgb = centerArgb
        lastEndArgb = endArgb
        shaderBuildCount += 1
        return rebuilt
    }

    private fun resolveOrb1Shader(startColor: Color, startArgb: Int, radius: Float, orbAlpha: Float): RadialGradient {
        val current = cachedOrb1
        if (current != null && lastStartArgb == startArgb && lastOrb1Radius == radius && lastOrbAlpha == orbAlpha) {
            return current
        }
        orb1Colors[0] = startColor.copy(alpha = orbAlpha).toArgb()
        orb1Colors[1] = startColor.copy(alpha = orbAlpha * 0.36f).toArgb()
        orb1Colors[2] = startColor.copy(alpha = 0f).toArgb()
        val rebuilt = RadialGradient(0f, 0f, radius, orb1Colors, orbStops, Shader.TileMode.CLAMP)
        cachedOrb1 = rebuilt
        lastStartArgb = startArgb
        lastOrb1Radius = radius
        shaderBuildCount += 1
        return rebuilt
    }

    private fun resolveOrb2Shader(
        highlightColor: Color,
        highlightArgb: Int,
        radius: Float,
        orbAlpha: Float,
    ): RadialGradient {
        val current = cachedOrb2
        val unchanged =
            current != null &&
                lastHighlightArgb == highlightArgb &&
                lastOrb2Radius == radius &&
                lastOrbAlpha == orbAlpha
        if (unchanged) return current
        orb2Colors[0] = highlightColor.copy(alpha = orbAlpha * 0.90f).toArgb()
        orb2Colors[1] = highlightColor.copy(alpha = orbAlpha * 0.32f).toArgb()
        orb2Colors[2] = highlightColor.copy(alpha = 0f).toArgb()
        val rebuilt = RadialGradient(0f, 0f, radius, orb2Colors, orbStops, Shader.TileMode.CLAMP)
        cachedOrb2 = rebuilt
        lastHighlightArgb = highlightArgb
        lastOrb2Radius = radius
        lastOrbAlpha = orbAlpha
        shaderBuildCount += 1
        return rebuilt
    }
}

private const val AMBIENT_BACKDROP_AGSL = """
uniform float2 uStartPt;
uniform float2 uEndPt;
uniform float4 uStartColor;
uniform float4 uCenterColor;
uniform float4 uEndColor;
uniform float4 uHighlightColor;
uniform float2 uOrb1Center;
uniform float uOrb1Radius;
uniform float2 uOrb2Center;
uniform float uOrb2Radius;
uniform float uOrbAlpha;

half4 blendOver(half4 dst, half3 srcRgb, half srcAlpha) {
    half3 outRgb = srcRgb * srcAlpha + dst.rgb * (1.0 - srcAlpha);
    return half4(outRgb, 1.0);
}

half radialStop(float dist, float radius, float midAlpha) {
    float t = clamp(dist / max(radius, 0.001), 0.0, 1.0);
    if (t < 0.48) {
        return half(mix(1.0, midAlpha, t / 0.48));
    }
    return half(mix(midAlpha, 0.0, (t - 0.48) / 0.52));
}

half4 main(float2 fragCoord) {
    float2 axis = uEndPt - uStartPt;
    float lenSq = max(dot(axis, axis), 0.001);
    float t = clamp(dot(fragCoord - uStartPt, axis) / lenSq, 0.0, 1.0);
    half3 baseRgb;
    if (t < 0.46) {
        baseRgb = mix(half3(uStartColor.rgb), half3(uCenterColor.rgb), half(t / 0.46));
    } else {
        baseRgb = mix(half3(uCenterColor.rgb), half3(uEndColor.rgb), half((t - 0.46) / 0.54));
    }
    half4 color = half4(baseRgb, 1.0);
    half orb1Alpha = half(uOrbAlpha) * radialStop(distance(fragCoord, uOrb1Center), uOrb1Radius, 0.36);
    color = blendOver(color, half3(uStartColor.rgb), orb1Alpha);
    half orb2Alpha = half(uOrbAlpha * 0.90) * radialStop(distance(fragCoord, uOrb2Center), uOrb2Radius, 0.32);
    color = blendOver(color, half3(uHighlightColor.rgb), orb2Alpha);
    return color;
}
"""
