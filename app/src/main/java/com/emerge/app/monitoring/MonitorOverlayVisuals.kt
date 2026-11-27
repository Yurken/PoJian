package com.emerge.app.monitoring

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import com.emerge.app.ui.CocoonTheme
import com.emerge.app.ui.computeCocoonTheme
import kotlin.math.roundToInt

internal data class FindingCardPalette(
    val accentColor: Int,
    val backgroundColor: Int,
    val borderColor: Int
)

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

/** Renders a Swiss ring gauge matching CocoonVisual, with an optional busy scanning arc. */
internal class MonitorBubbleDrawable(private val density: Float) : Drawable() {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val outerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.rgb(212, 212, 216)
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(235, 236, 239)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(161, 161, 170)
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(9, 9, 11)
    }
    private val ringBounds = RectF()

    var share: Float? = null
        private set
    var accentColor: Int = Color.rgb(161, 161, 170)
        private set
    var busy: Boolean = false
        private set
    var scanAngle: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    fun update(share: Float?, accentColor: Int, busy: Boolean) {
        val cleanShare = share?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        if (this.share != cleanShare || this.accentColor != accentColor || this.busy != busy) {
            this.share = cleanShare
            this.accentColor = accentColor
            this.busy = busy
            invalidateSelf()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val radius = minOf(b.width(), b.height()) / 2f
        if (radius <= 0f) return

        // Base crisp white disc + subtle contrast border so the bubble stands out on any feed.
        canvas.drawCircle(cx, cy, (radius - outerBorderPaint.strokeWidth / 2f).coerceAtLeast(0f), bgPaint)
        canvas.drawCircle(cx, cy, (radius - outerBorderPaint.strokeWidth / 2f).coerceAtLeast(0f), outerBorderPaint)

        val inset = 4.5f * density
        ringBounds.set(cx - radius + inset, cy - radius + inset, cx + radius - inset, cy + radius - inset)
        if (ringBounds.width() > 0f && ringBounds.height() > 0f) {
            canvas.drawArc(ringBounds, 0f, 360f, false, trackPaint)
            val fraction = share
            if (fraction != null) {
                arcPaint.color = accentColor
                val sweep = (fraction * 360f).coerceAtLeast(if (fraction == 0f) 4f else 0f)
                canvas.drawArc(ringBounds, -90f, sweep, false, arcPaint)
            }
            if (busy) {
                scanPaint.color = Color.argb(
                    180,
                    Color.red(accentColor),
                    Color.green(accentColor),
                    Color.blue(accentColor)
                )
                canvas.drawArc(ringBounds, scanAngle - 90f, 80f, false, scanPaint)
            }
        }
    }

    override fun getOutline(outline: Outline) {
        if (!bounds.isEmpty) {
            val size = minOf(bounds.width(), bounds.height())
            val left = bounds.left + ((bounds.width() - size) / 2f).roundToInt()
            val top = bounds.top + ((bounds.height() - size) / 2f).roundToInt()
            outline.setOval(left, top, left + size, top + size)
        }
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        outerBorderPaint.alpha = alpha
        trackPaint.alpha = alpha
        arcPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
