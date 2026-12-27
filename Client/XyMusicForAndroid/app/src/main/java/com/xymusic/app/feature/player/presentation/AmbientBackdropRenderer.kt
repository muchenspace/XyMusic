package com.xymusic.app.feature.player.presentation

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.domain.artwork.toLmsRoot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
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
    var orb1Radius: Size = Size(1f, 1f)
    var orb2X: Float = 0f
    var orb2Y: Float = 0f
    var orb2Radius: Size = Size(1f, 1f)
    var orbAlpha: Float = 0.84f
    var secondaryGain: Float = 0f
    var accentGain: Float = 0f
    var flowEnabled: Boolean = false
    var timeSeconds: Float = 0f
    var baseStartColor: Color = Color.Black
    var baseEndColor: Color = Color.Black
    var primaryColor: Color = Color.Black
    var accentColor: Color = Color.Black
    var startColor: Color = Color.Black
    var centerColor: Color = Color.Black
    var endColor: Color = Color.Black
    var highlightColor: Color = Color.Black

    private var endpointsValid: Boolean = false

    fun updateFlowDimensions(width: Float, height: Float, angleDeg: Float) {
        if (this.width != width || this.height != height || this.angleDeg != angleDeg) {
            this.width = width
            this.height = height
            this.angleDeg = angleDeg
            endpointsValid = false
        }
    }

    fun updateLinearEndpoints(width: Float, height: Float, angleDeg: Float) {
        if (endpointsValid && this.width == width && this.height == height && this.angleDeg == angleDeg) return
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
        endpointsValid = true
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
    private val paint = Paint(Paint.DITHER_FLAG)
    private val softwareRenderer by lazy(LazyThreadSafetyMode.NONE) { ShaderMatrixAmbientBackdropRenderer() }

    // Keep one RuntimeShader and bound-uniform cache per distinct surface size (player, main,
    // mini bar, dialog) so alternating draws never thrash uResolution or color uniforms.
    private val slots = object : LinkedHashMap<SurfaceKey, ShaderSlot>(MAX_SURFACE_SLOTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SurfaceKey, ShaderSlot>?): Boolean =
            size > MAX_SURFACE_SLOTS
    }

    override fun draw(drawScope: DrawScope, state: AmbientBackdropDrawState) {
        if (state.width <= 0f || state.height <= 0f) return
        drawScope.drawIntoCanvas { canvas ->
            val nativeCanvas = canvas.nativeCanvas
            if (!nativeCanvas.isHardwareAccelerated) {
                softwareRenderer.draw(drawScope, state)
                return@drawIntoCanvas
            }
            val key = SurfaceKey(
                widthBits = state.width.toRawBits(),
                heightBits = state.height.toRawBits(),
                flowEnabled = state.flowEnabled,
            )
            val slot = slots.getOrPut(key) { ShaderSlot(state.flowEnabled) }
            if (state.flowEnabled) {
                slot.bindFlowUniforms(state)
            } else {
                slot.bindStaticUniforms(state)
            }
            // Re-binding snapshots the current uniforms onto HWUI's recording canvas.
            paint.shader = slot.shader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
        }
    }

    private data class SurfaceKey(val widthBits: Int, val heightBits: Int, val flowEnabled: Boolean)

    private class ShaderSlot(flowEnabled: Boolean) {
        val shader = RuntimeShader(if (flowEnabled) AMBIENT_FLOW_AGSL else AMBIENT_BACKDROP_AGSL)
        private val bound = AmbientBackdropDrawState().apply {
            width = Float.NaN
            height = Float.NaN
            angleDeg = Float.NaN
            secondaryGain = Float.NaN
            accentGain = Float.NaN
            orb1Radius = Size.Unspecified
            orb2Radius = Size.Unspecified
            orbAlpha = Float.NaN
            baseStartColor = Color.Unspecified
            baseEndColor = Color.Unspecified
            startColor = Color.Unspecified
            centerColor = Color.Unspecified
            endColor = Color.Unspecified
            primaryColor = Color.Unspecified
            accentColor = Color.Unspecified
            highlightColor = Color.Unspecified
        }

        fun bindFlowUniforms(state: AmbientBackdropDrawState) {
            if (bound.width != state.width || bound.height != state.height) {
                shader.setFloatUniform("uResolution", state.width, state.height)
                bound.width = state.width
                bound.height = state.height
            }
            if (bound.angleDeg != state.angleDeg) {
                shader.setFloatUniform("uAngle", (state.angleDeg * (PI / 180.0)).toFloat())
                bound.angleDeg = state.angleDeg
            }
            if (bound.baseStartColor != state.baseStartColor) {
                setFlowColor("uBaseStart", state.baseStartColor)
                bound.baseStartColor = state.baseStartColor
            }
            if (bound.baseEndColor != state.baseEndColor) {
                setFlowColor("uBaseEnd", state.baseEndColor)
                bound.baseEndColor = state.baseEndColor
            }
            if (bound.primaryColor != state.primaryColor) {
                setFlowColor("uPrimary", state.primaryColor)
                bound.primaryColor = state.primaryColor
            }
            if (bound.accentColor != state.accentColor) {
                setFlowColor("uAccent", state.accentColor)
                bound.accentColor = state.accentColor
            }
            if (bound.highlightColor != state.highlightColor) {
                setFlowColor("uHighlight", state.highlightColor)
                bound.highlightColor = state.highlightColor
            }
            if (bound.secondaryGain != state.secondaryGain || bound.accentGain != state.accentGain) {
                shader.setFloatUniform("uGains", state.secondaryGain, state.accentGain)
                bound.secondaryGain = state.secondaryGain
                bound.accentGain = state.accentGain
            }
            val phases = computeAmbientFlowPhases(state.timeSeconds)
            shader.setFloatUniform("uPhases", phases.p1, phases.p2, phases.p3, phases.p4)
        }

        fun bindStaticUniforms(state: AmbientBackdropDrawState) {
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
            if (bound.primaryColor != state.primaryColor) {
                setColor("uPrimaryColor", state.primaryColor)
                bound.primaryColor = state.primaryColor
            }
            if (bound.highlightColor != state.highlightColor) {
                setColor("uHighlightColor", state.highlightColor)
                bound.highlightColor = state.highlightColor
            }
            if (bound.orb1Radius != state.orb1Radius || bound.orb2Radius != state.orb2Radius) {
                shader.setFloatUniform("uOrb1Radius", state.orb1Radius.width, state.orb1Radius.height)
                shader.setFloatUniform("uOrb2Radius", state.orb2Radius.width, state.orb2Radius.height)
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

        private fun setFlowColor(name: String, color: Color) {
            val (l, m, s) = Rgb(color.toArgb() and 0xffffff).toLmsRoot()
            shader.setFloatUniform(name, l.toFloat(), m.toFloat(), s.toFloat())
        }
    }

    private companion object {
        const val MAX_SURFACE_SLOTS = 4
    }
}

/**
 * Pure GPU vector shader renderer for API 26-32 and software canvases: directional base gradient
 * plus 4 layered isotropic moving orbs with zero Bitmaps, zero setPixels, and zero per-frame allocations.
 */
internal class ShaderMatrixAmbientBackdropRenderer : AmbientBackdropRenderer {
    private val paint = Paint(Paint.DITHER_FLAG)
    private val linearStops = floatArrayOf(0f, 0.46f, 1f)
    private val ambientStops = floatArrayOf(0f, 0.48f, 1f)
    private val flowOrbStops = floatArrayOf(0f, 0.35f, 0.7f, 1f)
    private val linearColors = IntArray(3)
    private val flowBaseColors = IntArray(2)
    private val ambientColors = IntArray(ambientStops.size)
    private val flowColors = IntArray(flowOrbStops.size)
    private val linearMatrix = Matrix()
    private val basis = FloatArray(9).apply { this[Matrix.MPERSP_2] = 1f }
    private val orb1Matrix = Matrix()
    private val orb2Matrix = Matrix()
    private val flowMatrix = Matrix()

    private var cachedLinear: LinearGradient? = null
    private var cachedOrb1: RadialGradient? = null
    private var cachedOrb2: RadialGradient? = null
    private var cachedFlowBase: LinearGradient? = null
    private var cachedFlowPrimary: RadialGradient? = null
    private var cachedFlowAccent: RadialGradient? = null
    private var cachedFlowHighlight: RadialGradient? = null

    private var lastStartArgb = 0
    private var lastCenterArgb = 0
    private var lastEndArgb = 0
    private var lastPrimaryArgb = 0
    private var lastHighlightArgb = 0
    private var lastFlowBaseStartArgb = 0
    private var lastFlowBaseEndArgb = 0
    private var lastFlowPrimaryArgb = 0
    private var lastFlowAccentArgb = 0
    private var lastFlowHighlightArgb = 0
    private var lastOrbAlpha = Float.NaN

    internal var shaderBuildCount = 0
        private set

    override fun draw(drawScope: DrawScope, state: AmbientBackdropDrawState) {
        if (state.width <= 0f || state.height <= 0f) return
        if (state.flowEnabled) {
            drawFlow(drawScope, state)
        } else {
            drawStatic(drawScope, state)
        }
    }

    private fun drawFlow(drawScope: DrawScope, state: AmbientBackdropDrawState) {
        val baseStartArgb = state.baseStartColor.toArgb()
        val baseEndArgb = state.baseEndColor.toArgb()
        val primaryArgb = state.primaryColor.toArgb()
        val accentArgb = state.accentColor.toArgb()
        val highlightArgb = state.highlightColor.toArgb()

        val baseShader = cachedFlowBase?.takeIf {
            lastFlowBaseStartArgb == baseStartArgb && lastFlowBaseEndArgb == baseEndArgb
        } ?: buildFlowBaseShader(baseStartArgb, baseEndArgb).also {
            cachedFlowBase = it
            lastFlowBaseStartArgb = baseStartArgb
            lastFlowBaseEndArgb = baseEndArgb
        }
        val primaryShader = cachedFlowPrimary?.takeIf { lastFlowPrimaryArgb == primaryArgb }
            ?: buildFlowOrbShader(state.primaryColor, 0.96f, 0.66f, 0.22f).also {
                cachedFlowPrimary = it
                lastFlowPrimaryArgb = primaryArgb
            }
        val accentShader = cachedFlowAccent?.takeIf { lastFlowAccentArgb == accentArgb }
            ?: buildFlowOrbShader(state.accentColor, 0.94f, 0.62f, 0.20f).also {
                cachedFlowAccent = it
                lastFlowAccentArgb = accentArgb
            }
        val highlightShader = cachedFlowHighlight?.takeIf { lastFlowHighlightArgb == highlightArgb }
            ?: buildFlowOrbShader(state.highlightColor, 0.86f, 0.56f, 0.16f).also {
                cachedFlowHighlight = it
                lastFlowHighlightArgb = highlightArgb
            }

        val scale = max(state.width, state.height)
        val centerX = state.width * 0.5f
        val centerY = state.height * 0.5f
        val angleRad = (state.angleDeg * (PI / 180.0)).toFloat()
        val ca = cos(angleRad)
        val sa = sin(angleRad)
        val orbs = computeAmbientFlowOrbs(state.timeSeconds)

        basis[Matrix.MSCALE_X] = state.width * ca
        basis[Matrix.MSKEW_X] = -state.height * sa
        basis[Matrix.MTRANS_X] = centerX - 0.5f * (state.width * ca - state.height * sa)
        basis[Matrix.MSKEW_Y] = state.width * sa
        basis[Matrix.MSCALE_Y] = state.height * ca
        basis[Matrix.MTRANS_Y] = centerY - 0.5f * (state.width * sa + state.height * ca)
        linearMatrix.setValues(basis)
        baseShader.setLocalMatrix(linearMatrix)

        drawScope.drawIntoCanvas { canvas ->
            val nativeCanvas = canvas.nativeCanvas
            paint.alpha = 255
            paint.shader = baseShader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)

            placeFlowOrb(highlightShader, centerX, centerY, scale, ca, sa, orbs.orb3X, orbs.orb3Y, orbs.orb3Radius)
            paint.alpha = (state.accentGain * 255f).roundToInt()
            paint.shader = highlightShader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)

            placeFlowOrb(primaryShader, centerX, centerY, scale, ca, sa, orbs.orb0X, orbs.orb0Y, orbs.orb0Radius)
            paint.alpha = 255
            paint.shader = primaryShader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)

            placeFlowOrb(accentShader, centerX, centerY, scale, ca, sa, orbs.orb1X, orbs.orb1Y, orbs.orb1Radius)
            paint.alpha = (state.secondaryGain * 255f).roundToInt()
            paint.shader = accentShader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)

            placeFlowOrb(highlightShader, centerX, centerY, scale, ca, sa, orbs.orb2X, orbs.orb2Y, orbs.orb2Radius)
            paint.alpha = (state.accentGain * 255f).roundToInt()
            paint.shader = highlightShader
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
        }
    }

    private fun placeFlowOrb(
        shader: RadialGradient,
        centerX: Float,
        centerY: Float,
        scale: Float,
        ca: Float,
        sa: Float,
        orbX: Float,
        orbY: Float,
        radiusFraction: Float,
    ) {
        val worldX = ca * orbX + sa * orbY
        val worldY = -sa * orbX + ca * orbY
        val radius = scale * radiusFraction
        flowMatrix.setScale(radius, radius)
        flowMatrix.postTranslate(centerX + worldX * scale, centerY + worldY * scale)
        shader.setLocalMatrix(flowMatrix)
    }

    private fun drawStatic(drawScope: DrawScope, state: AmbientBackdropDrawState) {
        val startArgb = state.startColor.toArgb()
        val centerArgb = state.centerColor.toArgb()
        val endArgb = state.endColor.toArgb()
        val linear = resolveLinearShader(startArgb, centerArgb, endArgb)
        val styleChanged = lastOrbAlpha != state.orbAlpha
        val primaryArgb = state.primaryColor.toArgb()
        val highlightArgb = state.highlightColor.toArgb()
        val orb1 = cachedOrb1?.takeUnless { styleChanged || lastPrimaryArgb != primaryArgb }
            ?: buildOrbShader(state, state.primaryColor, accent = false).also {
                cachedOrb1 = it
                lastPrimaryArgb = primaryArgb
            }
        val orb2 = cachedOrb2?.takeUnless { styleChanged || lastHighlightArgb != highlightArgb }
            ?: buildOrbShader(state, state.highlightColor, accent = true).also {
                cachedOrb2 = it
                lastHighlightArgb = highlightArgb
            }
        lastOrbAlpha = state.orbAlpha

        // The page and panels alternate sizes. Map unit gradients into each draw's coordinates.
        val dx = state.endX - state.startX
        val dy = state.endY - state.startY
        basis[Matrix.MSCALE_X] = dx
        basis[Matrix.MSKEW_X] = -dy
        basis[Matrix.MTRANS_X] = state.startX
        basis[Matrix.MSKEW_Y] = dy
        basis[Matrix.MSCALE_Y] = dx
        basis[Matrix.MTRANS_Y] = state.startY
        linearMatrix.setValues(basis)
        linear.setLocalMatrix(linearMatrix)
        orb1.place(orb1Matrix, state.orb1X, state.orb1Y, state.orb1Radius)
        orb2.place(orb2Matrix, state.orb2X, state.orb2Y, state.orb2Radius)

        drawScope.drawIntoCanvas { canvas ->
            val nativeCanvas = canvas.nativeCanvas
            paint.alpha = 255
            paint.shader = linear
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
            paint.shader = orb1
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
            paint.shader = orb2
            nativeCanvas.drawRect(0f, 0f, state.width, state.height, paint)
        }
    }

    private fun RadialGradient.place(matrix: Matrix, x: Float, y: Float, radius: Size) {
        matrix.setScale(radius.width, radius.height)
        matrix.postTranslate(x, y)
        setLocalMatrix(matrix)
    }

    private fun resolveLinearShader(startArgb: Int, centerArgb: Int, endArgb: Int): LinearGradient {
        val current = cachedLinear
        val unchanged =
            current != null &&
                lastStartArgb == startArgb &&
                lastCenterArgb == centerArgb &&
                lastEndArgb == endArgb
        if (unchanged) return current
        linearColors[0] = startArgb
        linearColors[1] = centerArgb
        linearColors[2] = endArgb
        val rebuilt = LinearGradient(0f, 0f, 1f, 0f, linearColors, linearStops, Shader.TileMode.CLAMP)
        cachedLinear = rebuilt
        lastStartArgb = startArgb
        lastCenterArgb = centerArgb
        lastEndArgb = endArgb
        shaderBuildCount += 1
        return rebuilt
    }

    private fun buildFlowBaseShader(startArgb: Int, endArgb: Int): LinearGradient {
        flowBaseColors[0] = startArgb
        flowBaseColors[1] = endArgb
        shaderBuildCount += 1
        return LinearGradient(0f, 0f, 1f, 0.4f, flowBaseColors, null, Shader.TileMode.CLAMP)
    }

    private fun buildOrbShader(state: AmbientBackdropDrawState, color: Color, accent: Boolean): RadialGradient {
        val alpha = color.alpha * state.orbAlpha
        ambientColors[0] = color.copy(alpha = alpha).toArgb()
        ambientColors[1] = color.copy(alpha = alpha * if (accent) 0.32f else 0.36f).toArgb()
        ambientColors[2] = color.copy(alpha = 0f).toArgb()
        shaderBuildCount += 1
        return RadialGradient(0f, 0f, 1f, ambientColors, ambientStops, Shader.TileMode.CLAMP)
    }

    private fun buildFlowOrbShader(color: Color, coreAlpha: Float, midAlpha: Float, tailAlpha: Float): RadialGradient {
        flowColors[0] = color.copy(alpha = coreAlpha).toArgb()
        flowColors[1] = color.copy(alpha = midAlpha).toArgb()
        flowColors[2] = color.copy(alpha = tailAlpha).toArgb()
        flowColors[3] = color.copy(alpha = 0f).toArgb()
        shaderBuildCount += 1
        return RadialGradient(0f, 0f, 1f, flowColors, flowOrbStops, Shader.TileMode.CLAMP)
    }
}

private const val AMBIENT_FLOW_AGSL = """
uniform float2 uResolution;
uniform float4 uPhases;
uniform float uAngle;
uniform float3 uBaseStart;
uniform float3 uBaseEnd;
uniform float3 uPrimary;
uniform float3 uAccent;
uniform float3 uHighlight;
uniform float2 uGains;

float3 linearToSrgb(float3 c) {
    float3 clamped = clamp(c, 0.0, 1.0);
    float3 low = clamped * 12.92;
    float3 high = 1.055 * pow(max(clamped, float3(0.0001)), float3(1.0 / 2.4)) - 0.055;
    return mix(low, high, step(float3(0.0031308), clamped));
}

float hashDither(float2 coord) {
    return fract(sin(dot(coord, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
}

half4 main(float2 fragCoord) {
    float scale = max(max(uResolution.x, uResolution.y), 1.0);
    float2 p = (fragCoord - 0.5 * uResolution) / scale;
    float ca = cos(uAngle);
    float sa = sin(uAngle);
    float2 q = float2(ca * p.x - sa * p.y, sa * p.x + ca * p.y);

    // Full-bleed 3-stage curl-warp aurora silk matching Windows WebGL shader.
    float2 u = q * 1.7;
    float2 v = float2(
        u.x + 0.42 * sin(2.1 * u.y + uPhases.x) + 0.24 * cos(1.7 * u.x - uPhases.y),
        u.y + 0.42 * cos(1.9 * u.x - uPhases.z) + 0.24 * sin(2.2 * u.y + uPhases.w)
    );
    float2 w = float2(
        v.x + 0.28 * sin(2.8 * v.y - uPhases.y + 0.6) + 0.14 * cos(3.4 * v.x + uPhases.z),
        v.y + 0.28 * cos(2.6 * v.x + uPhases.w - 0.5) + 0.14 * sin(3.2 * v.y - uPhases.x)
    );

    float flowA = 0.5 + 0.5 * sin(1.85 * w.x + 1.25 * w.y + uPhases.z);
    float flowB = 0.5 + 0.5 * cos(1.55 * w.y - 1.75 * w.x - uPhases.y);
    float flowC = 0.5 + 0.5 * sin(2.35 * w.x - 2.05 * w.y + uPhases.x + 1.2);
    float baseMix = 0.5 + 0.5 * sin(1.3 * q.x + 1.1 * q.y + uPhases.w);

    float ribbon = 0.5 + 0.5 * sin(2.1 * w.y + 1.4 * w.x - uPhases.w + 0.8 * sin(2.6 * v.x + uPhases.y));
    float crest = 0.5 + 0.5 * cos(2.6 * w.x - 1.9 * w.y + uPhases.x - 0.7);
    float3 lin = mix(uBaseStart, uBaseEnd, baseMix);
    lin = mix(lin, uPrimary, smoothstep(0.12, 0.88, flowA * 0.75 + ribbon * 0.25));
    lin = mix(lin, uAccent, smoothstep(0.18, 0.88, flowB) * uGains.x);
    lin = mix(lin, uHighlight, smoothstep(0.16, 0.84, ribbon * 0.7 + flowC * 0.3) * uGains.y);
    float3 lms = lin * lin * lin;
    lin = float3(
      dot(lms, float3(4.0767416621, -3.3077115913, 0.2309699292)),
      dot(lms, float3(-1.2684380046, 2.6097574011, -0.3413193965)),
      dot(lms, float3(-0.0041960863, -0.7034186147, 1.7076147010))
    ) * (0.9 + 0.1 * crest * crest);

    float3 srgb = linearToSrgb(lin) + hashDither(fragCoord) / 255.0;
    return half4(half3(clamp(srgb, 0.0, 1.0)), 1.0);
}
"""

private const val AMBIENT_BACKDROP_AGSL = """
uniform float2 uStartPt;
uniform float2 uEndPt;
uniform float4 uStartColor;
uniform float4 uCenterColor;
uniform float4 uEndColor;
uniform float4 uPrimaryColor;
uniform float4 uHighlightColor;
uniform float2 uOrb1Center;
uniform float2 uOrb1Radius;
uniform float2 uOrb2Center;
uniform float2 uOrb2Radius;
uniform float uOrbAlpha;

half4 blendOver(half4 dst, half3 srcRgb, half srcAlpha) {
    half3 outRgb = srcRgb * srcAlpha + dst.rgb * (1.0 - srcAlpha);
    return half4(outRgb, 1.0);
}

half radialStop(float2 delta, float2 radius, float midAlpha) {
    float t = min(length(delta / radius), 1.0);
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
    half orb1Alpha = half(uOrbAlpha * uPrimaryColor.a) * radialStop(fragCoord - uOrb1Center, uOrb1Radius, 0.36);
    color = blendOver(color, half3(uPrimaryColor.rgb), orb1Alpha);
    half orb2Alpha = half(uOrbAlpha * uHighlightColor.a) * radialStop(fragCoord - uOrb2Center, uOrb2Radius, 0.32);
    color = blendOver(color, half3(uHighlightColor.rgb), orb2Alpha);
    return color;
}
"""
