package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import com.example.speech.AssistantVisualState
import kotlin.math.sin

/**
 * Lightweight native Canvas OLED aurora orb shared by the floating dock and immersive voice overlay.
 *
 * Shaders are cached and rebuilt ONLY when size or state changes — zero heap allocations inside
 * onDraw(), keeping low-end Android phones cool and smooth.
 */
class FloatingEnergyOrbView(context: Context) : View(context) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaintA = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaintB = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(56, 255, 255, 255)
    }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(105, 255, 255, 255)
    }

    private val shaderMatrixA = Matrix()
    private val shaderMatrixB = Matrix()

    private var haloShader: RadialGradient? = null
    private var glassShader: RadialGradient? = null
    private var innerGlowShader: RadialGradient? = null
    private var ringShaderA: SweepGradient? = null
    private var ringShaderB: SweepGradient? = null

    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedState: AssistantVisualState? = null

    private var visualState = AssistantVisualState.IDLE
    private var audioLevel = 0f
    private var smoothAudio = 0f
    private var phase = 0f
    private val density = resources.displayMetrics.density

    fun setVisualState(state: AssistantVisualState) {
        if (visualState != state) {
            visualState = state
            invalidate()
        }
    }

    fun setAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0f, 1f)
    }

    private fun paletteFor(state: AssistantVisualState): Triple<Int, Int, Int> = when (state) {
        AssistantVisualState.PREPARING -> Triple(Color.rgb(255, 216, 166), Color.rgb(255, 169, 77), Color.rgb(156, 122, 255))
        AssistantVisualState.ERROR -> Triple(Color.rgb(255, 178, 194), Color.rgb(255, 75, 110), Color.rgb(139, 32, 70))
        AssistantVisualState.PAUSED -> Triple(Color.rgb(200, 216, 245), Color.rgb(107, 141, 214), Color.rgb(40, 61, 112))
        AssistantVisualState.LISTENING -> Triple(Color.rgb(214, 252, 255), Color.rgb(44, 230, 255), Color.rgb(62, 123, 255))
        AssistantVisualState.THINKING -> Triple(Color.rgb(237, 224, 255), Color.rgb(162, 107, 255), Color.rgb(71, 109, 255))
        AssistantVisualState.EXECUTING -> Triple(Color.rgb(255, 229, 184), Color.rgb(255, 184, 77), Color.rgb(162, 107, 255))
        AssistantVisualState.SPEAKING -> Triple(Color.rgb(224, 250, 255), Color.rgb(63, 232, 255), Color.rgb(255, 108, 168))
        AssistantVisualState.IDLE -> Triple(Color.rgb(214, 243, 255), Color.rgb(57, 200, 255), Color.rgb(123, 97, 255))
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun ensureShaders(w: Int, h: Int) {
        if (w == cachedWidth && h == cachedHeight && cachedState == visualState && glassShader != null) {
            return
        }
        cachedWidth = w
        cachedHeight = h
        cachedState = visualState

        val cx = w / 2f
        val cy = h / 2f
        val unit = minOf(w, h).toFloat()
        val coreR = unit * 0.31f
        val (bright, mid, accent) = paletteFor(visualState)
        val active = visualState == AssistantVisualState.LISTENING ||
            visualState == AssistantVisualState.THINKING ||
            visualState == AssistantVisualState.EXECUTING ||
            visualState == AssistantVisualState.SPEAKING

        haloShader = RadialGradient(
            cx, cy, unit * 0.49f,
            intArrayOf(
                withAlpha(mid, if (active) 92 else 46),
                withAlpha(accent, if (active) 40 else 18),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )

        glassShader = RadialGradient(
            cx - coreR * 0.28f, cy - coreR * 0.32f, coreR * 1.45f,
            intArrayOf(Color.rgb(20, 28, 48), Color.rgb(7, 10, 18), Color.rgb(3, 4, 8)),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        innerGlowShader = RadialGradient(
            cx, cy + coreR * 0.08f, coreR * 0.78f,
            intArrayOf(
                withAlpha(bright, if (active) 168 else 112),
                withAlpha(mid, if (active) 108 else 62),
                withAlpha(accent, 42),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.40f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )

        ringShaderA = SweepGradient(
            cx, cy,
            intArrayOf(
                withAlpha(bright, 240),
                withAlpha(mid, 215),
                Color.TRANSPARENT,
                withAlpha(accent, 230),
                withAlpha(mid, 140),
                Color.TRANSPARENT,
                withAlpha(bright, 240)
            ),
            null
        )

        ringShaderB = SweepGradient(
            cx, cy,
            intArrayOf(
                Color.TRANSPARENT,
                withAlpha(accent, 180),
                withAlpha(bright, 215),
                Color.TRANSPARENT,
                withAlpha(mid, 180),
                Color.TRANSPARENT
            ),
            null
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        val unit = minOf(w, h).toFloat()
        if (unit <= 0f) return

        ensureShaders(w, h)

        val cx = w / 2f
        val cy = h / 2f
        val active = visualState == AssistantVisualState.LISTENING ||
            visualState == AssistantVisualState.THINKING ||
            visualState == AssistantVisualState.EXECUTING ||
            visualState == AssistantVisualState.SPEAKING

        smoothAudio += (audioLevel - smoothAudio) * 0.25f
        val breathe = 1f + sin(phase * if (visualState == AssistantVisualState.SPEAKING) 2.4f else 1.25f) *
            if (active) 0.032f else 0.015f
        val scale = breathe + if (visualState == AssistantVisualState.LISTENING || visualState == AssistantVisualState.SPEAKING) {
            smoothAudio * 0.08f
        } else 0f

        val coreR = unit * 0.305f * scale

        // 1. Soft ambient glow
        fillPaint.shader = haloShader
        canvas.drawCircle(cx, cy, unit * 0.49f * scale.coerceAtMost(1.03f), fillPaint)

        // 2. Primary rotating aurora ring
        shaderMatrixA.setRotate(phase * if (active) 62f else 22f, cx, cy)
        ringShaderA?.setLocalMatrix(shaderMatrixA)
        ringPaintA.shader = ringShaderA
        ringPaintA.strokeWidth = unit * if (active) 0.056f else 0.042f
        canvas.drawCircle(cx, cy, unit * 0.34f * scale, ringPaintA)

        // 3. Secondary counter-rotating ring
        shaderMatrixB.setRotate(-phase * if (active) 44f else 16f, cx, cy)
        ringShaderB?.setLocalMatrix(shaderMatrixB)
        ringPaintB.shader = ringShaderB
        ringPaintB.strokeWidth = unit * 0.020f
        canvas.drawCircle(cx, cy, unit * 0.382f * scale, ringPaintB)

        // 4. Obsidian glass core
        fillPaint.shader = glassShader
        canvas.drawCircle(cx, cy, coreR, fillPaint)

        // 5. Inner plasma bloom
        fillPaint.shader = innerGlowShader
        canvas.drawCircle(cx, cy + coreR * 0.08f, coreR * (0.72f + smoothAudio * 0.20f), fillPaint)
        fillPaint.shader = null

        // 6. Specular glass rim & top highlight
        rimPaint.strokeWidth = 1f * density
        canvas.drawCircle(cx, cy, coreR, rimPaint)
        canvas.drawCircle(cx - coreR * 0.34f, cy - coreR * 0.38f, coreR * 0.10f, specPaint)

        phase += when (visualState) {
            AssistantVisualState.SPEAKING -> 0.068f
            AssistantVisualState.THINKING -> 0.075f
            AssistantVisualState.LISTENING -> 0.050f
            AssistantVisualState.EXECUTING -> 0.058f
            AssistantVisualState.ERROR -> 0.065f
            else -> 0.018f
        }
        // Throttle idle redraws to ~24fps to save battery on low-end devices.
        postInvalidateDelayed(if (active) 25L else 42L)
    }
}
