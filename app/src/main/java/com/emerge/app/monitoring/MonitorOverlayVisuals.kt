package com.emerge.app.monitoring

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import com.emerge.app.ui.CocoonTheme
import com.emerge.app.ui.computeCocoonTheme
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class FindingCardPalette(
    val accentColor: Int,
    val backgroundColor: Int,
    val borderColor: Int
)

internal fun withArgbAlpha(argb: Int, alpha: Int): Int =
    (alpha.coerceIn(0, 255) shl 24) or (argb and 0x00FFFFFF)

internal fun tintArgb(argb: Int, towardRgb: Int, fraction: Float): Int {
    val t = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val a = (argb ushr 24) and 0xFF
    val r1 = (argb ushr 16) and 0xFF
    val g1 = (argb ushr 8) and 0xFF
    val b1 = argb and 0xFF
    val r2 = (towardRgb ushr 16) and 0xFF
    val g2 = (towardRgb ushr 8) and 0xFF
    val b2 = towardRgb and 0xFF
    val r = (r1 + (r2 - r1) * t).roundToInt().coerceIn(0, 255)
    val g = (g1 + (g2 - g1) * t).roundToInt().coerceIn(0, 255)
    val b = (b1 + (b2 - b1) * t).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun findingCardPalette(verdict: String?, concentrationPercent: Float?): FindingCardPalette = when (verdict) {
    "contradicted" -> FindingCardPalette(
        accentColor = 0xFFDC2626.toInt(),
        backgroundColor = 0xFFFEF2F2.toInt(),
        borderColor = 0xFFFECACA.toInt()
    )
    "conflicting", "emotional_exposure" -> FindingCardPalette(
        accentColor = 0xFFD97706.toInt(),
        backgroundColor = 0xFFFFFBEB.toInt(),
        borderColor = 0xFFFDE68A.toInt()
    )
    "supported" -> FindingCardPalette(
        accentColor = 0xFF059669.toInt(),
        backgroundColor = 0xFFECFDF5.toInt(),
        borderColor = 0xFFA7F3D0.toInt()
    )
    "concentration" -> {
        val theme = concentrationPercent?.takeIf { it.isFinite() }?.let { computeCocoonTheme(it) }
        if (theme != null) {
            FindingCardPalette(theme.colorArgb, theme.backgroundArgb, theme.borderArgb)
        } else {
            FindingCardPalette(
                accentColor = 0xFF3F3F46.toInt(),
                backgroundColor = 0xFFF4F4F5.toInt(),
                borderColor = 0xFFE4E4E7.toInt()
            )
        }
    }
    else -> FindingCardPalette(
        accentColor = 0xFF3F3F46.toInt(),
        backgroundColor = 0xFFF4F4F5.toInt(),
        borderColor = 0xFFE4E4E7.toInt()
    )
}

internal fun concentrationThemeOrDefault(share: Float?): CocoonTheme? =
    share?.takeIf { it.isFinite() }?.let { computeCocoonTheme((it * 100f).coerceIn(0f, 100f)) }

/** Renders a frosted ceramic Swiss ring gauge with ambient shadow, specular bevel, and comet scan. */
internal class MonitorBubbleDrawable(private val density: Float) : Drawable() {
    private val shadowMargin = 3f * density
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val outerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x1F09090B
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        strokeCap = Paint.Cap.ROUND
        color = 0x1C09090B
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        color = 0x1409090B
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE6FFFFFF.toInt()
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val ringBounds = RectF()
    private val shaderMatrix = Matrix()

    private var cachedWidth = -1
    private var cachedHeight = -1
    private var cachedAccent = 0
    private var cachedSweep = Float.NaN
    private var cachedScanAccent = 0
    private var arcShader: SweepGradient? = null
    private var scanShader: SweepGradient? = null
    private var masterAlpha = 255

    var share: Float? = null
        private set
    var displayShare: Float? = null
        set(value) {
            val clean = value?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
            if (field != clean) {
                field = clean
                invalidateSelf()
            }
        }
    var accentColor: Int = Color.rgb(161, 161, 170)
        private set
    var busy: Boolean = false
        private set
    var expanded: Boolean = false
        private set
    var scanAngle: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    fun update(share: Float?, accentColor: Int, busy: Boolean, expanded: Boolean = this.expanded) {
        val cleanShare = share?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        if (this.share != cleanShare || this.accentColor != accentColor ||
            this.busy != busy || this.expanded != expanded) {
            this.share = cleanShare
            if (cleanShare == null) this.displayShare = null
            else if (this.displayShare == null) this.displayShare = cleanShare
            this.accentColor = accentColor
            this.busy = busy
            this.expanded = expanded
            invalidateSelf()
        }
    }

    private fun ensureGeometryShaders(width: Int, height: Int, cx: Float, cy: Float, discRadius: Float) {
        if (width == cachedWidth && height == cachedHeight) return
        cachedWidth = width
        cachedHeight = height
        val outerShadowRadius = (discRadius + shadowMargin).coerceAtLeast(1f)
        val shadowStart = ((discRadius - density) / outerShadowRadius).coerceIn(0.4f, 0.9f)
        shadowPaint.shader = RadialGradient(
            cx,
            cy + 1.2f * density,
            outerShadowRadius,
            intArrayOf(0x3009090B, 0x1409090B, 0x0009090B),
            floatArrayOf(shadowStart, ((shadowStart + 1f) / 2f), 1f),
            Shader.TileMode.CLAMP
        )
        bgPaint.shader = LinearGradient(
            0f, cy - discRadius,
            0f, cy + discRadius,
            0xF7FFFFFF.toInt(),
            0xF2F3F4F6.toInt(),
            Shader.TileMode.CLAMP
        )
        innerRimPaint.shader = LinearGradient(
            0f, cy - discRadius,
            0f, cy + discRadius,
            0xE6FFFFFF.toInt(),
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        cachedSweep = Float.NaN
        cachedScanAccent = 0
    }

    private fun ensureArcShader(cx: Float, cy: Float, accent: Int, sweep: Float) {
        if (cachedAccent == accent && cachedSweep == sweep && arcShader != null) return
        cachedAccent = accent
        cachedSweep = sweep
        val lighter = tintArgb(accent, 0xFFFFFF, 0.28f)
        val endStop = ((sweep / 360f) + 0.02f).coerceIn(0.08f, 0.97f)
        arcShader = SweepGradient(
            cx,
            cy,
            intArrayOf(lighter, accent, lighter),
            floatArrayOf(0f, endStop, 1f)
        )
    }

    private fun ensureScanShader(cx: Float, cy: Float, accent: Int) {
        if (cachedScanAccent == accent && scanShader != null) return
        cachedScanAccent = accent
        val head = withArgbAlpha(accent, 210)
        scanShader = SweepGradient(
            cx,
            cy,
            intArrayOf(0x00000000, head, head, 0x00000000),
            floatArrayOf(0f, 0.31f, 0.35f, 0.39f)
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val halfMin = minOf(b.width(), b.height()) / 2f
        val discRadius = (halfMin - shadowMargin).coerceAtLeast(0f)
        if (discRadius <= 0f) return

        ensureGeometryShaders(b.width(), b.height(), cx, cy, discRadius)

        // Ambient shadow behind ceramic disc.
        canvas.drawCircle(cx, cy + 1.2f * density, discRadius + shadowMargin, shadowPaint)

        // Frosted ceramic disc, inner top specular bevel, and hairline border.
        canvas.drawCircle(cx, cy, discRadius, bgPaint)
        canvas.drawCircle(cx, cy, (discRadius - innerRimPaint.strokeWidth).coerceAtLeast(0f), innerRimPaint)
        outerBorderPaint.color = withArgbAlpha(
            if (expanded) accentColor else 0x09090B,
            ((if (expanded) 110 else 31) * masterAlpha / 255).coerceIn(0, 255)
        )
        canvas.drawCircle(cx, cy, (discRadius - outerBorderPaint.strokeWidth / 2f).coerceAtLeast(0f), outerBorderPaint)

        // Cardinal precision ticks just inside the outer bevel.
        val tickOuter = (discRadius - 2f * density).coerceAtLeast(0f)
        val tickInner = (tickOuter - 2.4f * density).coerceAtLeast(0f)
        if (tickOuter > tickInner) {
            canvas.drawLine(cx, cy - tickOuter, cx, cy - tickInner, tickPaint)
            canvas.drawLine(cx + tickInner, cy, cx + tickOuter, cy, tickPaint)
            canvas.drawLine(cx, cy + tickInner, cx, cy + tickOuter, tickPaint)
            canvas.drawLine(cx - tickOuter, cy, cx - tickInner, cy, tickPaint)
        }

        val ringInset = shadowMargin + 5.5f * density
        val ringRadius = (halfMin - ringInset).coerceAtLeast(0f)
        ringBounds.set(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius)
        if (ringBounds.width() > 0f && ringBounds.height() > 0f) {
            canvas.drawArc(ringBounds, 0f, 360f, false, trackPaint)
            val fraction = displayShare ?: share
            if (fraction != null) {
                val sweep = (fraction * 360f).coerceAtLeast(if (fraction == 0f) 4f else 0f)
                glowPaint.color = withArgbAlpha(accentColor, (42 * masterAlpha / 255).coerceIn(0, 255))
                canvas.drawArc(ringBounds, -90f, sweep, false, glowPaint)

                ensureArcShader(cx, cy, accentColor, sweep)
                arcShader?.let { shader ->
                    shaderMatrix.setRotate(-96f, cx, cy)
                    shader.setLocalMatrix(shaderMatrix)
                    arcPaint.shader = shader
                }
                canvas.drawArc(ringBounds, -90f, sweep, false, arcPaint)

                if (sweep >= 8f) {
                    val endRad = Math.toRadians((-90f + sweep).toDouble())
                    val tipX = cx + (ringRadius * cos(endRad)).toFloat()
                    val tipY = cy + (ringRadius * sin(endRad)).toFloat()
                    canvas.drawCircle(tipX, tipY, 1.3f * density, tipPaint)
                }
            }
            if (busy) {
                ensureScanShader(cx, cy, accentColor)
                scanShader?.let { shader ->
                    shaderMatrix.setRotate(scanAngle - 90f - 4f, cx, cy)
                    shader.setLocalMatrix(shaderMatrix)
                    scanPaint.shader = shader
                }
                canvas.drawArc(ringBounds, scanAngle - 90f, 110f, false, scanPaint)
            }
        }
    }

    override fun getOutline(outline: Outline) {
        if (!bounds.isEmpty) {
            val size = minOf(bounds.width(), bounds.height())
            val inset = shadowMargin.roundToInt()
            val discSize = (size - inset * 2).coerceAtLeast(1)
            val left = bounds.left + ((bounds.width() - discSize) / 2f).roundToInt()
            val top = bounds.top + ((bounds.height() - discSize) / 2f).roundToInt()
            outline.setOval(left, top, left + discSize, top + discSize)
        }
    }

    override fun setAlpha(alpha: Int) {
        masterAlpha = alpha.coerceIn(0, 255)
        shadowPaint.alpha = masterAlpha
        bgPaint.alpha = masterAlpha
        innerRimPaint.alpha = masterAlpha
        outerBorderPaint.alpha = masterAlpha
        tickPaint.alpha = (28 * masterAlpha / 255).coerceIn(0, 255)
        trackPaint.alpha = (20 * masterAlpha / 255).coerceIn(0, 255)
        glowPaint.alpha = masterAlpha
        arcPaint.alpha = masterAlpha
        tipPaint.alpha = (230 * masterAlpha / 255).coerceIn(0, 255)
        scanPaint.alpha = masterAlpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        arcPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
