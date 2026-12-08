package com.emerge.app.monitoring

import org.junit.Assert.*
import org.junit.Test

class MonitorOverlayLayoutTest {
    @Test fun collapsedNonSquareCocoonCarrierPreservesDimensionsAndClampsInNarrowViewport() {
        val normal = monitorOverlayLayout(360, 760, 56, 76, 296, 240, 0, 8, false)
        assertEquals(56, normal.width)
        assertEquals(76, normal.height)
        assertEquals(56, normal.carrierWidth)
        assertEquals(76, normal.carrierHeight)
        assertEquals(0, normal.carrierTop)
        assertEquals(0, normal.panelHeight)

        val narrow = monitorOverlayLayout(40, 60, 112, 140, 400, 240, 0, 8, false)
        assertEquals(40, narrow.carrierWidth)
        assertEquals(60, narrow.carrierHeight)
        assertEquals(40, narrow.width)
        assertEquals(60, narrow.height)
        assertEquals(0, narrow.top)
    }

    @Test fun panelOpensBelowWhenThereIsRoomWithoutMovingTheCarrier() {
        val layout = monitorOverlayLayout(360, 760, 56, 76, 296, 80, 300, 8, true)
        assertEquals(80, layout.top + layout.carrierTop)
        assertEquals(84, layout.panelTop)
        assertEquals(300, layout.panelHeight)
        assertEquals(384, layout.height)
    }

    @Test fun bottomCarrierOpensAboveAndReturnsToTheSamePosition() {
        val expanded = monitorOverlayLayout(360, 760, 56, 76, 296, 660, 400, 8, true)
        assertEquals(660, expanded.top + expanded.carrierTop)
        assertEquals(0, expanded.panelTop)
        assertEquals(400, expanded.panelHeight)
        val collapsed = monitorOverlayLayout(360, 760, 56, 76, 296, 660, 0, 8, false)
        assertEquals(collapsed.top, expanded.top + expanded.carrierTop)
    }

    @Test fun tallContentGetsAScrollViewportAndCannotCoverTheCarrier() {
        val layout = monitorOverlayLayout(320, 480, 72, 96, 420, 160, 2400, 8, true)
        assertEquals(320, layout.width)
        assertEquals(216, layout.panelHeight)
        assertEquals(104, layout.panelTop)
        assertEquals(160, layout.top)
        assertEquals(480, layout.top + layout.height)
    }

    @Test fun rotationAndOversizedTextKeepEveryRectangleInsideTheViewport() {
        for (width in listOf(40, 240, 360, 800)) for (height in listOf(48, 240, 800)) {
            for (anchor in listOf(-20, 0, 260, 2000)) for (carrierW in listOf(48, 72, 120)) {
                val carrierH = (carrierW * 4) / 3
                val layout = monitorOverlayLayout(width, height, carrierW, carrierH, 420, anchor, 1500, 8, true)
                assertTrue(layout.width in 1..width)
                assertTrue(layout.height in 1..height)
                assertTrue(layout.top >= 0)
                assertTrue(layout.top + layout.height <= height)
                assertTrue(layout.carrierTop >= 0)
                assertTrue(layout.carrierTop + layout.carrierHeight <= layout.height)
                assertTrue(layout.panelTop >= 0)
                assertTrue(layout.panelTop + layout.panelHeight <= layout.height)
                if (layout.panelHeight > 0) assertTrue(
                    layout.panelTop >= layout.carrierTop + layout.carrierHeight + 8 ||
                        layout.panelTop + layout.panelHeight + 8 <= layout.carrierTop)
            }
        }
    }

    @Test fun snapSideChoosesLeftOrRightAtViewportMidpoint() {
        assertEquals(OverlayDockSide.LEFT, monitorOverlaySnapSide(0, 1080))
        assertEquals(OverlayDockSide.LEFT, monitorOverlaySnapSide(539, 1080))
        assertEquals(OverlayDockSide.RIGHT, monitorOverlaySnapSide(540, 1080))
        assertEquals(OverlayDockSide.RIGHT, monitorOverlaySnapSide(1080, 1080))
    }

    @Test fun dualEdgeDockingClearsGestureBarsWhenActiveAndFlushesWhenTucked() {
        val screenWidth = 1440
        val gestureWidth = 96
        val edgeMargin = 104

        val rightCollapsedX = monitorOverlayDockedX(screenWidth, 224, edgeMargin, OverlayDockSide.RIGHT, tucked = false)
        val rightExpandedX = monitorOverlayDockedX(screenWidth, 1184, edgeMargin, OverlayDockSide.RIGHT, tucked = false)
        assertTrue(rightCollapsedX + 224 <= screenWidth - gestureWidth)
        assertEquals(rightCollapsedX + 224, rightExpandedX + 1184)
        assertEquals(1112, rightCollapsedX)
        assertEquals(152, rightExpandedX)

        val leftCollapsedX = monitorOverlayDockedX(screenWidth, 224, edgeMargin, OverlayDockSide.LEFT, tucked = false)
        val leftExpandedX = monitorOverlayDockedX(screenWidth, 1184, edgeMargin, OverlayDockSide.LEFT, tucked = false)
        assertTrue(leftCollapsedX >= gestureWidth)
        assertEquals(leftCollapsedX, leftExpandedX)
        assertEquals(104, leftCollapsedX)

        assertEquals(0, monitorOverlayDockedX(screenWidth, 96, edgeMargin, OverlayDockSide.LEFT, tucked = true))
        assertEquals(1344, monitorOverlayDockedX(screenWidth, 96, edgeMargin, OverlayDockSide.RIGHT, tucked = true))
    }

    @Test fun anchorRatioRoundTripsAcrossOrientationsAndFallsBackSafely() {
        val ratio = monitorOverlayAnchorRatio(anchorY = 300, viewportHeight = 800, carrierHeight = 80)
        assertEquals(300f / 720f, ratio, 0.0001f)
        val landscapeY = monitorOverlayAnchorYFromRatio(ratio, viewportHeight = 440, carrierHeight = 80, fallbackY = 100)
        assertEquals(150, landscapeY)

        assertEquals(120, monitorOverlayAnchorYFromRatio(-1f, viewportHeight = 500, carrierHeight = 80, fallbackY = 120))
        assertEquals(420, monitorOverlayAnchorYFromRatio(Float.NaN, viewportHeight = 500, carrierHeight = 80, fallbackY = 999))
    }

    @Test fun cocoonSilkMetricsReflectConcentrationAndNeutralUnknownState() {
        val neutral = cocoonSilkMetrics(null)
        assertEquals(2, neutral.strandCount)
        assertEquals(0.55f, neutral.wingOpenness, 0.0001f)
        assertEquals(cocoonSilkMetrics(Float.NaN), neutral)

        val diverse = cocoonSilkMetrics(0.15f)
        val concentrated = cocoonSilkMetrics(0.90f)
        assertTrue(diverse.strandCount < concentrated.strandCount)
        assertTrue(diverse.wingOpenness > concentrated.wingOpenness)
        assertTrue(diverse.shellTintFraction < concentrated.shellTintFraction)
    }

    @Test fun detailsAreLimitedUntilExplicitlyExpandedAndCollapseBackToThePreview() {
        val claim = "这是需要完整展示的原文。".repeat(60)
        val explanation = "这是核查结果的完整说明。".repeat(100)
        val finding = MonitorFinding("id", "key", "reader", 1, "fact", "insufficient", claim, explanation)
        val full = "${finding.label}\n$claim\n$explanation"
        val preview = monitorOverlayFindingText(finding, false)
        assertEquals(full.take(160) + "…", preview.text)
        assertTrue(preview.expandable)
        assertEquals(full, monitorOverlayFindingText(finding, true).text)
        assertTrue(monitorOverlayFindingText(finding, true).expandable)
        assertEquals(preview, monitorOverlayFindingText(finding, false))
    }

    @Test fun shortOrMissingDetailsDoNotOfferExpansion() {
        val finding = MonitorFinding("id", "key", "reader", 1, "fact", "insufficient", "当前原文", "")
        val text = monitorOverlayFindingText(finding, false)
        assertEquals("${finding.label}\n当前原文", text.text)
        assertFalse(text.expandable)
        assertEquals("", monitorOverlayFindingText(null, false).text)
        assertFalse(monitorOverlayFindingText(null, false).expandable)
    }

    @Test fun previewCountsUnicodeCharactersWithoutBreakingEmoji() {
        val finding = MonitorFinding("id", "key", "reader", 1, "fact", "insufficient", "😀".repeat(200), "")
        val full = monitorOverlayFindingText(finding, true).text
        val preview = monitorOverlayFindingText(finding, false).text
        assertEquals(full.substring(0, full.offsetByCodePoints(0, 160)) + "…", preview)
        assertEquals(161, preview.codePointCount(0, preview.length))
    }

    @Test fun verdictPalettesDistinguishContradictedSupportedAndConcentration() {
        val contradicted = findingCardPalette("contradicted", 50f)
        val supported = findingCardPalette("supported", 50f)
        val neutral = findingCardPalette("opinion", 50f)
        val concentrated = findingCardPalette("concentration", 85f)
        assertNotEquals(contradicted.accentColor, supported.accentColor)
        assertNotEquals(contradicted.backgroundColor, neutral.backgroundColor)
        assertNotEquals(concentrated.backgroundColor, neutral.backgroundColor)
        assertEquals(neutral, findingCardPalette("concentration", Float.NaN))
        assertNull(concentrationThemeOrDefault(Float.NaN))
        assertNotNull(concentrationThemeOrDefault(0.75f))
    }

    @Test fun rightEdgeMarginClearsSystemGestureBarForCollapsedAndExpandedOverlays() {
        val screenWidth = 1440
        val gestureWidth = 96
        val edgeMargin = 104
        val collapsedX = monitorOverlayRightX(screenWidth, 224, edgeMargin)
        val expandedX = monitorOverlayRightX(screenWidth, 1184, edgeMargin)
        assertTrue(collapsedX + 224 <= screenWidth - gestureWidth)
        assertEquals(collapsedX + 224, expandedX + 1184)
        assertEquals(1112, collapsedX)
        assertEquals(152, expandedX)
    }

    @Test fun narrowViewportCentersOverlayWithoutNegativeOrOverflowingX() {
        assertEquals(10, monitorOverlayRightX(100, 80, 104))
        assertEquals(0, monitorOverlayRightX(80, 120, 104))
    }

    @Test fun argbHelpersPreserveChannelsAndClampInputs() {
        assertEquals(0x6E123456, withArgbAlpha(0xFF123456.toInt(), 110))
        assertEquals(0x00123456, withArgbAlpha(0xFF123456.toInt(), -5))
        assertEquals(0xFF123456.toInt(), withArgbAlpha(0x00123456, 300))

        assertEquals(0xFF102030.toInt(), tintArgb(0xFF102030.toInt(), 0xFFFFFF, 0f))
        assertEquals(0x80FFFFFF.toInt(), tintArgb(0x80102030.toInt(), 0xFFFFFF, 1f))
        assertEquals(0xFF808080.toInt(), tintArgb(0xFF000000.toInt(), 0xFFFFFF, 0.5f))
        assertEquals(0xFF102030.toInt(), tintArgb(0xFF102030.toInt(), 0xFFFFFF, Float.NaN))
    }
}
