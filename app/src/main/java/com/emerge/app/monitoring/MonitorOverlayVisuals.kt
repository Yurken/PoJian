package com.emerge.app.monitoring

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.emerge.app.ui.CocoonTheme
import com.emerge.app.ui.computeCocoonTheme
import kotlin.math.roundToInt

internal data class FindingCardPalette(
    val accentColor: Int,
    val backgroundColor: Int,
    val borderColor: Int
)

internal data class CocoonSilkMetrics(
    val strandCount: Int,
    val wingOpenness: Float,
    val shellTintFraction: Float
)

internal fun cocoonSilkMetrics(share: Float?): CocoonSilkMetrics {
    val clean = share?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        ?: return CocoonSilkMetrics(
            strandCount = 2,
            wingOpenness = 0.55f,
            shellTintFraction = 0.04f
        )
    return CocoonSilkMetrics(
        strandCount = (2 + (clean * 7f).roundToInt()).coerceIn(2, 9),
        wingOpenness = (1f - clean * 0.72f).coerceIn(0.28f, 1f),
        shellTintFraction = (0.04f + clean * 0.14f).coerceIn(0.04f, 0.18f)
    )
}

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

/**
 * Renders the non-spherical PoJian silk-cocoon carrier and its edge-tucked cocoon ear.
 * Strands wrap more densely and the emerging wing tucks inward as viewpoint concentration rises.
 */
internal class MonitorCocoonDrawable(private val density: Float) : Drawable() {
    private val shadowMargin = 3f * density
    private val amberWingColor = 0xFFF59E0B.toInt()

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val outerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val strandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wingShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val earFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val earBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val earTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val earGaugePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val earDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val cocoonPath = Path()
    private val shadowOuterPath = Path()
    private val shadowInnerPath = Path()
    private val earPath = Path()
    private val earArcPath = Path()
    private val wingPath = Path()
    private val silkPath = Path()
    private val plateRect = RectF()
    private val bodyRect = RectF()
    private val earRect = RectF()
    private val scanMatrix = Matrix()
    private val outlineRect = android.graphics.Rect()

    private var cachedWidth = -1
    private var cachedHeight = -1
    private var cachedAccent = 0
    private var cachedTintFraction = -1f
    private var cachedScanHeight = -1f
    private var cachedScanAccent = 0
    private var fillShader: LinearGradient? = null
    private var innerRimShader: LinearGradient? = null
    private var scanShader: LinearGradient? = null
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
    var dockSide: OverlayDockSide = OverlayDockSide.RIGHT
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }
    var tuckProgress: Float = 0f
        set(value) {
            val clean = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
            if (field != clean) {
                field = clean
                invalidateSelf()
            }
        }
    var scanPhase: Float = 0f
        set(value) {
            val clean = if (value.isFinite()) (value % 1f + 1f) % 1f else 0f
            if (field != clean) {
                field = clean
                invalidateSelf()
            }
        }

    fun update(
        share: Float?,
        accentColor: Int,
        busy: Boolean,
        expanded: Boolean = this.expanded,
        dockSide: OverlayDockSide = this.dockSide
    ) {
        val cleanShare = share?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        if (this.share != cleanShare || this.accentColor != accentColor ||
            this.busy != busy || this.expanded != expanded || this.dockSide != dockSide
        ) {
            this.share = cleanShare
            if (cleanShare == null) this.displayShare = null
            else if (this.displayShare == null) this.displayShare = cleanShare
            this.accentColor = accentColor
            this.busy = busy
            this.expanded = expanded
            this.dockSide = dockSide
            invalidateSelf()
        }
    }

    private fun buildChrysalisPath(target: Path, left: Float, top: Float, right: Float, bottom: Float) {
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        val cx = (left + right) / 2f
        val shoulderY = top + h * 0.24f
        val bellyY = top + h * 0.56f

        target.reset()
        target.moveTo(cx, top)
        target.cubicTo(
            left + w * 0.78f, top + h * 0.02f,
            right, shoulderY - h * 0.06f,
            right - w * 0.02f, bellyY * 0.65f + shoulderY * 0.35f
        )
        target.cubicTo(
            right + w * 0.01f, bellyY + h * 0.16f,
            left + w * 0.80f, bottom - h * 0.02f,
            cx, bottom
        )
        target.cubicTo(
            left + w * 0.20f, bottom - h * 0.02f,
            left - w * 0.01f, bellyY + h * 0.16f,
            left + w * 0.02f, bellyY * 0.65f + shoulderY * 0.35f
        )
        target.cubicTo(
            left, shoulderY - h * 0.06f,
            left + w * 0.22f, top + h * 0.02f,
            cx, top
        )
        target.close()
    }

    private fun buildEmergingWingPath(
        target: Path,
        body: RectF,
        side: OverlayDockSide,
        openness: Float
    ) {
        val w = body.width()
        val h = body.height()
        // Wing always emerges toward the screen interior (left shoulder when docked RIGHT, right shoulder when LEFT).
        val dir = if (side == OverlayDockSide.RIGHT) -1f else 1f
        val rootX = if (side == OverlayDockSide.RIGHT) body.left + w * 0.34f else body.right - w * 0.34f
        val rootY = body.top + h * 0.24f
        val reachX = w * (0.20f + 0.16f * openness) * dir
        val reachY = h * (0.14f + 0.09f * openness)
        val tipX = rootX + reachX
        val tipY = (rootY - reachY).coerceAtLeast(body.top - shadowMargin * 0.45f)

        target.reset()
        target.moveTo(rootX, rootY)
        target.cubicTo(
            rootX + reachX * 0.35f, rootY - reachY * 0.95f,
            tipX - reachX * 0.12f, tipY + reachY * 0.18f,
            tipX, tipY
        )
        target.cubicTo(
            tipX - reachX * 0.08f, rootY - reachY * 0.22f,
            rootX + reachX * 0.42f, rootY + h * 0.05f,
            rootX - dir * w * 0.04f, rootY + h * 0.04f
        )
        target.close()
    }

    private fun buildTuckedEarPath(target: Path, left: Float, top: Float, right: Float, bottom: Float, side: OverlayDockSide) {
        val w = (right - left).coerceAtLeast(1f)
        val h = (bottom - top).coerceAtLeast(1f)
        target.reset()
        if (side == OverlayDockSide.RIGHT) {
            target.moveTo(right, top)
            target.cubicTo(
                left + w * 0.28f, top + h * 0.04f,
                left, top + h * 0.24f,
                left, top + h * 0.48f
            )
            target.cubicTo(
                left, top + h * 0.76f,
                left + w * 0.30f, bottom - h * 0.04f,
                right, bottom
            )
            target.close()
        } else {
            target.moveTo(left, top)
            target.cubicTo(
                right - w * 0.28f, top + h * 0.04f,
                right, top + h * 0.24f,
                right, top + h * 0.48f
            )
            target.cubicTo(
                right, top + h * 0.76f,
                right - w * 0.30f, bottom - h * 0.04f,
                left, bottom
            )
            target.close()
        }
    }

    private fun ensureBodyShaders(width: Int, height: Int, body: RectF, accent: Int, tintFraction: Float) {
        if (width != cachedWidth || height != cachedHeight || cachedAccent != accent || cachedTintFraction != tintFraction) {
            cachedWidth = width
            cachedHeight = height
            cachedAccent = accent
            cachedTintFraction = tintFraction
            val bottomColor = tintArgb(0xF5F1F5F9.toInt(), accent, tintFraction)
            fillShader = LinearGradient(
                0f, body.top,
                0f, body.bottom,
                0xFAFFFFFF.toInt(),
                bottomColor,
                Shader.TileMode.CLAMP
            )
            innerRimShader = LinearGradient(
                0f, body.top,
                0f, body.bottom,
                0xE6FFFFFF.toInt(),
                0x00FFFFFF,
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun ensureScanShader(bodyHeight: Float, accent: Int) {
        if (cachedScanHeight == bodyHeight && cachedScanAccent == accent && scanShader != null) return
        cachedScanHeight = bodyHeight
        cachedScanAccent = accent
        val bandColor = withArgbAlpha(accent, 96)
        scanShader = LinearGradient(
            0f, 0f,
            0f, bodyHeight.coerceAtLeast(1f),
            intArrayOf(0x00000000, bandColor, 0x00000000),
            floatArrayOf(0.25f, 0.50f, 0.75f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val activeAlpha = ((1f - tuckProgress) * masterAlpha).roundToInt().coerceIn(0, 255)
        val tuckedAlpha = (tuckProgress * 0.86f * masterAlpha).roundToInt().coerceIn(0, 255)

        val currentShare = displayShare ?: share
        val metrics = cocoonSilkMetrics(currentShare)

        if (activeAlpha > 2) {
            drawActiveCocoon(canvas, b, currentShare, metrics, activeAlpha)
        }
        if (tuckedAlpha > 2) {
            drawTuckedEar(canvas, b, currentShare, tuckedAlpha)
        }
    }

    private fun drawActiveCocoon(
        canvas: Canvas,
        b: android.graphics.Rect,
        currentShare: Float?,
        metrics: CocoonSilkMetrics,
        alpha: Int
    ) {
        val marginX = shadowMargin
        val marginY = shadowMargin
        val left = b.left + marginX
        val top = b.top + marginY
        val right = b.right - marginX
        val bottom = b.bottom - marginY
        if (right <= left + 2f || bottom <= top + 2f) return

        bodyRect.set(left, top, right, bottom)
        ensureBodyShaders(b.width(), b.height(), bodyRect, accentColor, metrics.shellTintFraction)

        // Two-stage soft ambient shadow avoids setShadowLayer software fallback.
        val shadowExpandOuter = 2.2f * density
        val shadowExpandInner = 1.0f * density
        buildChrysalisPath(
            shadowOuterPath,
            left - shadowExpandOuter,
            top - shadowExpandOuter * 0.4f + 1.5f * density,
            right + shadowExpandOuter,
            bottom + shadowExpandOuter + 1.5f * density
        )
        shadowPaint.color = withArgbAlpha(0x09090B, (14 * alpha / 255).coerceIn(0, 255))
        canvas.drawPath(shadowOuterPath, shadowPaint)

        buildChrysalisPath(
            shadowInnerPath,
            left - shadowExpandInner,
            top - shadowExpandInner * 0.3f + 1.0f * density,
            right + shadowExpandInner,
            bottom + shadowExpandInner + 1.0f * density
        )
        shadowPaint.color = withArgbAlpha(0x09090B, (24 * alpha / 255).coerceIn(0, 255))
        canvas.drawPath(shadowInnerPath, shadowPaint)

        buildChrysalisPath(cocoonPath, left, top, right, bottom)

        // Frosted ceramic cocoon shell.
        fillPaint.shader = fillShader
        fillPaint.alpha = alpha
        canvas.drawPath(cocoonPath, fillPaint)

        // Clipped silk filaments & scanning shimmer.
        canvas.save()
        canvas.clipPath(cocoonPath)
        drawSilkStrands(canvas, bodyRect, currentShare, metrics.strandCount, alpha)
        if (busy) {
            ensureScanShader(bodyRect.height(), accentColor)
            scanShader?.let { shader ->
                val travel = bodyRect.height() * (1f - 2f * scanPhase)
                scanMatrix.setTranslate(0f, bodyRect.top + travel)
                shader.setLocalMatrix(scanMatrix)
                scanPaint.shader = shader
                scanPaint.alpha = alpha
                canvas.drawRect(bodyRect, scanPaint)
            }
        }
        canvas.restore()

        // Inner top specular rim and outer precision hairline.
        innerRimPaint.shader = innerRimShader
        innerRimPaint.alpha = alpha
        canvas.drawPath(cocoonPath, innerRimPaint)

        outerBorderPaint.color = withArgbAlpha(
            if (expanded) accentColor else tintArgb(0x09090B, accentColor, if (currentShare != null) 0.25f else 0f),
            ((if (expanded) 160 else 44) * alpha / 255).coerceIn(0, 255)
        )
        canvas.drawPath(cocoonPath, outerBorderPaint)

        // Frosted legibility cradle behind the percentage text in lower-mid cocoon.
        val plateW = bodyRect.width() * 0.76f
        val plateH = bodyRect.height() * 0.34f
        val plateCx = bodyRect.centerX()
        val plateCy = bodyRect.top + bodyRect.height() * 0.62f
        plateRect.set(plateCx - plateW / 2f, plateCy - plateH / 2f, plateCx + plateW / 2f, plateCy + plateH / 2f)
        platePaint.color = withArgbAlpha(0xFFFFFF, (218 * alpha / 255).coerceIn(0, 255))
        canvas.drawRoundRect(plateRect, plateH / 2f, plateH / 2f, platePaint)

        // PoJian signature emerging wing at upper inner shoulder.
        buildEmergingWingPath(wingPath, bodyRect, dockSide, metrics.wingOpenness)
        val wingColor = if (currentShare == null) {
            tintArgb(amberWingColor, 0x94A3B8, 0.45f)
        } else {
            tintArgb(amberWingColor, accentColor, (currentShare * 0.72f).coerceIn(0f, 0.72f))
        }
        wingShadowPaint.color = withArgbAlpha(wingColor, (44 * alpha / 255).coerceIn(0, 255))
        canvas.save()
        canvas.translate(0f, 1f * density)
        canvas.drawPath(wingPath, wingShadowPaint)
        canvas.restore()

        wingPaint.color = withArgbAlpha(wingColor, alpha)
        canvas.drawPath(wingPath, wingPaint)
    }

    private fun drawSilkStrands(
        canvas: Canvas,
        body: RectF,
        currentShare: Float?,
        strandCount: Int,
        alpha: Int
    ) {
        val w = body.width()
        val h = body.height()
        val baseAccent = if (currentShare == null) 0xFF94A3B8.toInt() else accentColor
        for (i in 0 until strandCount) {
            val t = if (strandCount <= 1) 0.5f else i.toFloat() / (strandCount - 1).toFloat()
            val yStart = body.top + h * (0.14f + t * 0.56f)
            val yEnd = body.top + h * (0.34f + t * 0.54f)
            val leftToRight = i % 2 == 0
            val x0 = if (leftToRight) body.left - w * 0.08f else body.right + w * 0.08f
            val x1 = if (leftToRight) body.right + w * 0.08f else body.left - w * 0.08f
            val ctrlX1 = body.left + w * (if (leftToRight) 0.34f else 0.66f)
            val ctrlX2 = body.left + w * (if (leftToRight) 0.68f else 0.32f)
            val curveDip = h * (0.09f + (i % 3) * 0.03f)

            silkPath.reset()
            silkPath.moveTo(x0, yStart)
            silkPath.cubicTo(ctrlX1, yStart + curveDip, ctrlX2, yEnd - curveDip, x1, yEnd)

            val isFront = i % 2 == 1
            val strandColor = if (isFront) baseAccent else tintArgb(0x64748B, baseAccent, 0.35f)
            val strandAlpha = if (isFront) (125 * alpha / 255) else (58 * alpha / 255)
            strandPaint.color = withArgbAlpha(strandColor, strandAlpha.coerceIn(0, 255))
            strandPaint.strokeWidth = (if (isFront) 1.55f else 1.05f) * density
            canvas.drawPath(silkPath, strandPaint)
        }
    }

    private fun drawTuckedEar(
        canvas: Canvas,
        b: android.graphics.Rect,
        currentShare: Float?,
        alpha: Int
    ) {
        val earW = minOf(b.width().toFloat() - shadowMargin, 22f * density).coerceAtLeast(10f * density)
        val earH = (b.height().toFloat() - shadowMargin * 2f).coerceAtLeast(24f * density)
        val top = b.exactCenterY() - earH / 2f
        val bottom = top + earH
        val left = if (dockSide == OverlayDockSide.RIGHT) b.right - earW else b.left.toFloat()
        val right = left + earW

        earRect.set(left, top, right, bottom)
        buildTuckedEarPath(earPath, left, top, right, bottom, dockSide)

        val earTint = if (currentShare == null) 0xF0FFFFFF.toInt() else tintArgb(0xF2FFFFFF.toInt(), accentColor, 0.12f)
        earFillPaint.color = withArgbAlpha(earTint, alpha)
        canvas.drawPath(earPath, earFillPaint)

        earBorderPaint.color = withArgbAlpha(
            tintArgb(0x09090B, accentColor, if (currentShare != null) 0.3f else 0f),
            (64 * alpha / 255).coerceIn(0, 255)
        )
        canvas.drawPath(earPath, earBorderPaint)

        // Curved concentration filament inside the tucked cocoon ear.
        val inset = 4.5f * density
        val arcTop = top + earH * 0.22f
        val arcBottom = bottom - earH * 0.18f
        val arcOuterX = if (dockSide == OverlayDockSide.RIGHT) left + inset else right - inset
        val arcInnerX = if (dockSide == OverlayDockSide.RIGHT) left + earW * 0.56f else right - earW * 0.56f

        earArcPath.reset()
        earArcPath.moveTo(arcInnerX, arcTop)
        earArcPath.quadTo(arcOuterX - (if (dockSide == OverlayDockSide.RIGHT) 2f else -2f) * density, (arcTop + arcBottom) / 2f, arcInnerX, arcBottom)

        earTrackPaint.color = withArgbAlpha(0x09090B, (28 * alpha / 255).coerceIn(0, 255))
        canvas.drawPath(earArcPath, earTrackPaint)

        if (currentShare != null) {
            val fillSpan = currentShare.coerceIn(0.08f, 1f)
            val gaugeBottom = arcTop + (arcBottom - arcTop) * fillSpan
            val ctrlX = arcOuterX - (if (dockSide == OverlayDockSide.RIGHT) 1.5f else -1.5f) * density
            earArcPath.reset()
            earArcPath.moveTo(arcInnerX, arcTop)
            earArcPath.quadTo(ctrlX, (arcTop + gaugeBottom) / 2f, arcInnerX, gaugeBottom)
            earGaugePaint.color = withArgbAlpha(accentColor, alpha)
            canvas.drawPath(earArcPath, earGaugePaint)
        }

        // Peeking PoJian amber wing nib at the upper curve.
        val nibX = if (dockSide == OverlayDockSide.RIGHT) left + earW * 0.45f else right - earW * 0.45f
        val nibY = top + earH * 0.14f
        val nibColor = if (currentShare == null) amberWingColor else tintArgb(amberWingColor, accentColor, 0.35f)
        earDotPaint.color = withArgbAlpha(nibColor, alpha)
        canvas.drawCircle(nibX, nibY, 2.2f * density, earDotPaint)
    }

    override fun getOutline(outline: Outline) {
        if (!bounds.isEmpty) {
            if (tuckProgress > 0.65f) {
                val earW = minOf(bounds.width().toFloat() - shadowMargin, 22f * density).roundToInt().coerceAtLeast(1)
                val left = if (dockSide == OverlayDockSide.RIGHT) bounds.right - earW else bounds.left
                outlineRect.set(left, bounds.top, left + earW, bounds.bottom)
                outline.setRoundRect(outlineRect, (earW / 2f))
            } else {
                val inset = shadowMargin.roundToInt()
                outlineRect.set(
                    (bounds.left + inset).coerceAtMost(bounds.right - 1),
                    (bounds.top + inset).coerceAtMost(bounds.bottom - 1),
                    (bounds.right - inset).coerceAtLeast(bounds.left + 1),
                    (bounds.bottom - inset).coerceAtLeast(bounds.top + 1)
                )
                outline.setRoundRect(outlineRect, outlineRect.width() / 2f)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        masterAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        wingPaint.colorFilter = colorFilter
        earFillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
