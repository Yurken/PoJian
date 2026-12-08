package com.emerge.app.monitoring

import kotlin.math.roundToInt

internal enum class OverlayDockSide {
    LEFT,
    RIGHT
}

internal data class MonitorOverlayLayout(
    val width: Int,
    val height: Int,
    val top: Int,
    val carrierWidth: Int,
    val carrierHeight: Int,
    val carrierTop: Int,
    val panelTop: Int,
    val panelHeight: Int
)

/** Pixel geometry in the system's usable window frame; the carrier keeps its own vertical anchor. */
internal fun monitorOverlayLayout(
    viewportWidth: Int,
    viewportHeight: Int,
    carrierWidth: Int,
    carrierHeight: Int,
    panelWidth: Int,
    anchorY: Int,
    panelContentHeight: Int,
    gap: Int,
    expanded: Boolean
): MonitorOverlayLayout {
    val availableWidth = viewportWidth.coerceAtLeast(1)
    val availableHeight = viewportHeight.coerceAtLeast(1)
    val cWidth = carrierWidth.coerceIn(1, availableWidth)
    val cHeight = carrierHeight.coerceIn(1, availableHeight)
    val anchor = anchorY.coerceIn(0, availableHeight - cHeight)
    if (!expanded) return MonitorOverlayLayout(cWidth, cHeight, anchor, cWidth, cHeight, 0, 0, 0)
    val spacing = gap.coerceAtLeast(0)
    val below = (availableHeight - anchor - cHeight - spacing).coerceAtLeast(0)
    val above = (anchor - spacing).coerceAtLeast(0)
    val opensAbove = panelContentHeight > below && above > below
    val panelHeight = panelContentHeight.coerceIn(0, if (opensAbove) above else below)
    val offset = if (panelHeight > 0) panelHeight + spacing else 0
    return MonitorOverlayLayout(
        width = panelWidth.coerceIn(cWidth, availableWidth),
        height = cHeight + offset,
        top = if (opensAbove) anchor - offset else anchor,
        carrierWidth = cWidth,
        carrierHeight = cHeight,
        carrierTop = if (opensAbove) offset else 0,
        panelTop = if (opensAbove || panelHeight == 0) 0 else cHeight + spacing,
        panelHeight = panelHeight
    )
}

internal fun monitorOverlaySnapSide(centerX: Int, screenWidth: Int): OverlayDockSide =
    if (centerX < screenWidth / 2) OverlayDockSide.LEFT else OverlayDockSide.RIGHT

internal fun monitorOverlayDockedX(
    screenWidth: Int,
    overlayWidth: Int,
    edgeMargin: Int,
    side: OverlayDockSide,
    tucked: Boolean
): Int {
    val maxX = (screenWidth - overlayWidth).coerceAtLeast(0)
    if (tucked) return if (side == OverlayDockSide.LEFT) 0 else maxX
    if (maxX <= edgeMargin) return maxX / 2
    return when (side) {
        OverlayDockSide.LEFT -> edgeMargin.coerceIn(0, maxX)
        OverlayDockSide.RIGHT -> (screenWidth - overlayWidth - edgeMargin).coerceIn(0, maxX)
    }
}

internal fun monitorOverlayRightX(screenWidth: Int, overlayWidth: Int, edgeMargin: Int): Int =
    monitorOverlayDockedX(screenWidth, overlayWidth, edgeMargin, OverlayDockSide.RIGHT, tucked = false)

internal fun monitorOverlayAnchorRatio(anchorY: Int, viewportHeight: Int, carrierHeight: Int): Float {
    val range = (viewportHeight - carrierHeight).coerceAtLeast(1)
    return (anchorY.toFloat() / range.toFloat()).coerceIn(0f, 1f)
}

internal fun monitorOverlayAnchorYFromRatio(
    ratio: Float,
    viewportHeight: Int,
    carrierHeight: Int,
    fallbackY: Int
): Int {
    val maxY = (viewportHeight - carrierHeight).coerceAtLeast(0)
    if (!ratio.isFinite() || ratio < 0f) return fallbackY.coerceIn(0, maxY)
    return (ratio.coerceIn(0f, 1f) * maxY).roundToInt().coerceIn(0, maxY)
}

internal data class MonitorOverlayText(val text: String, val expandable: Boolean)

internal fun monitorOverlayFindingText(finding: MonitorFinding?, expanded: Boolean): MonitorOverlayText {
    if (finding == null) return MonitorOverlayText("", false)
    val full = buildString {
        append(finding.label)
        append('\n')
        append(finding.claim)
        if (finding.explanation.isNotBlank()) {
            append('\n')
            append(finding.explanation)
        }
    }
    val expandable = full.codePointCount(0, full.length) > 160
    val text = if (expandable && !expanded) full.substring(0, full.offsetByCodePoints(0, 160)) + "…" else full
    return MonitorOverlayText(text, expandable)
}
