package com.rahatai.plus

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class OrbState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

/**
 * Apple Siri-inspired liquid plasma sphere blended with a sleek Cyber-Tech R+ core.
 * Reacts live to voice volume (rmsLevel) and morphs fluidly across IDLE, LISTENING, THINKING, SPEAKING.
 */
class GlowingOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var orbState: OrbState = OrbState.IDLE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Normalized live microphone RMS level 0.0f .. 1.0f */
    var rmsLevel: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private var smoothRms = 0f
    private var phase = 0f
    private var animator: ValueAnimator? = null

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sphereBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glassHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val clipPath = Path()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimationLoop()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun startAnimationLoop() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                // Smoothly interpolate live voice reactivity
                val target = if (orbState == OrbState.LISTENING || orbState == OrbState.SPEAKING) rmsLevel else 0f
                smoothRms += (target - smoothRms) * 0.22f
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy)
        if (maxR <= 6f) return

        val speed = when (orbState) {
            OrbState.IDLE -> 1.0f
            OrbState.LISTENING -> 2.1f + smoothRms * 1.4f
            OrbState.THINKING -> 3.0f
            OrbState.SPEAKING -> 2.3f
        }

        val t = Math.toRadians((phase * speed).toDouble())
        val breathe = (0.5 + 0.5 * sin(t * 2.0)).toFloat()
        val voiceBoost = smoothRms * 0.14f

        // Siri Palette shifted smoothly by state
        val (c1, c2, c3, c4) = when (orbState) {
            OrbState.IDLE -> Quad(
                Color.parseColor("#00F0FF"), // Neon Cyan
                Color.parseColor("#3B82F6"), // Electric Blue
                Color.parseColor("#8B5CF6"), // Siri Violet
                Color.parseColor("#EC4899")  // Siri Magenta
            )
            OrbState.LISTENING -> Quad(
                Color.parseColor("#00F5D4"), // Mint Cyan
                Color.parseColor("#00BBF9"), // Bright Sky
                Color.parseColor("#10B981"), // Emerald Pulse
                Color.parseColor("#9B5DE5")  // Vivid Purple
            )
            OrbState.THINKING -> Quad(
                Color.parseColor("#A855F7"), // Deep Violet
                Color.parseColor("#EC4899"), // Hot Pink
                Color.parseColor("#00F0FF"), // Cyber Cyan
                Color.parseColor("#F59E0B")  // Energy Gold
            )
            OrbState.SPEAKING -> Quad(
                Color.parseColor("#38BDF8"), // Siri Sky
                Color.parseColor("#F43F5E"), // Siri Rose
                Color.parseColor("#8B5CF6"), // Violet
                Color.parseColor("#00F0FF")  // Cyan
            )
        }

        val sphereR = maxR * (0.64f + 0.04f * breathe + voiceBoost * 0.55f)

        // 1. Outer Ambient Siri Glow Halo
        val haloR = maxR * (0.90f + 0.08f * breathe + voiceBoost * 0.45f)
        val haloAlpha = (if (orbState == OrbState.IDLE) 115 else 185) + (45 * breathe).toInt()
        auraPaint.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(
                withAlpha(c1, haloAlpha.coerceIn(0, 255)),
                withAlpha(c3, (haloAlpha * 0.55f).toInt().coerceIn(0, 255)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.42f, 0.72f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloR, auraPaint)

        // 2. Clipped Glass Sphere with Swirling Siri Liquid Plasma Blobs
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, sphereR, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Deep Midnight Core
        sphereBgPaint.shader = RadialGradient(
            cx, cy, sphereR,
            intArrayOf(Color.parseColor("#0B1638"), Color.parseColor("#040814")),
            floatArrayOf(0.0f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, sphereR, sphereBgPaint)

        // Additive-feel overlapping translucent plasma orbs (Siri signature liquid look)
        val orbit = sphereR * (0.34f + 0.14f * breathe + voiceBoost)
        drawPlasmaBlob(canvas, cx + (cos(t) * orbit).toFloat(), cy + (sin(t * 1.3) * orbit).toFloat(), sphereR * 0.78f, c1, 185)
        drawPlasmaBlob(canvas, cx + (cos(t * 1.5 + 2.1) * orbit).toFloat(), cy + (sin(t * 1.1 + 1.4) * orbit).toFloat(), sphereR * 0.74f, c3, 180)
        drawPlasmaBlob(canvas, cx + (cos(-t * 1.2 + 4.2) * orbit).toFloat(), cy + (sin(-t * 1.6 + 2.5) * orbit).toFloat(), sphereR * 0.68f, c4, 165)
        drawPlasmaBlob(canvas, cx + (sin(t * 1.8) * orbit * 0.8f).toFloat(), cy + (cos(t * 0.9) * orbit * 0.8f).toFloat(), sphereR * 0.66f, c2, 160)

        // Subtle Siri Top Specular Glass Reflection
        glassHighlightPaint.shader = RadialGradient(
            cx - sphereR * 0.25f, cy - sphereR * 0.35f, sphereR * 0.75f,
            intArrayOf(Color.argb(120, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0.0f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx - sphereR * 0.2f, cy - sphereR * 0.3f, sphereR * 0.65f, glassHighlightPaint)
        canvas.restore()

        // 3. Thin Futuristic Glass Rim + Whisper-Thin Rotating Cyber Arc
        ringPaint.strokeWidth = maxR * 0.032f
        ringPaint.color = withAlpha(Color.WHITE, 140)
        canvas.drawCircle(cx, cy, sphereR, ringPaint)

        // 4. Crisp Floating Glowing "R+" Emblem
        textPaint.textSize = sphereR * 0.74f
        textPaint.setShadowLayer(10f, 0f, 0f, Color.argb(230, 0, 240, 255))
        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText("R+", cx, textY, textPaint)
    }

    private fun drawPlasmaBlob(canvas: Canvas, bx: Float, by: Float, radius: Float, color: Int, alpha: Int) {
        blobPaint.shader = RadialGradient(
            bx, by, radius,
            intArrayOf(withAlpha(color, alpha), withAlpha(color, alpha / 3), Color.TRANSPARENT),
            floatArrayOf(0.0f, 0.55f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(bx, by, radius, blobPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)
}
