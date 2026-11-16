package com.emerge.app.analysis

import com.emerge.app.capture.EntrySource
import com.emerge.app.data.BrowseEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

class EntrySourceSummaryTest {
    private val window = ObservationWindow(1000L, 10_000L, ZoneId.of("Asia/Shanghai"))

    private fun event(at: Long, source: EntrySource, type: String = "accessibility") =
        BrowseEvent(packageName = "com.reader", timestamp = at, eventType = 1, visibleText = "text",
            sourceType = type, entrySource = source.name)

    @Test fun countsOnlyAccessibilityVisitsInsideTheWindow() {
        val summary = summarizeEntrySources(listOf(
            event(2000, EntrySource.PASSIVE_FEED),
            event(3000, EntrySource.PASSIVE_FEED),
            event(4000, EntrySource.ACTIVE_SEARCH),
            event(5000, EntrySource.SOCIAL_FOLLOW),
            event(6000, EntrySource.UNKNOWN),
            event(9000, EntrySource.PASSIVE_FEED, type = "screen_ocr"),
            event(20_000, EntrySource.PASSIVE_FEED)
        ), window)
        assertEquals(2, summary.passiveFeed)
        assertEquals(1, summary.activeSearch)
        assertEquals(1, summary.socialFollow)
        assertEquals(1, summary.unknown)
        assertEquals(4, summary.classified)
        assertEquals(0.5f, summary.passiveFraction!!, 0.0001f)
    }

    @Test fun legacyRowsStayUnknownAndNeverBecomePassive() {
        val legacy = BrowseEvent(packageName = "com.reader", timestamp = 2000, eventType = 1, visibleText = "text")
        val summary = summarizeEntrySources(listOf(legacy), window)
        assertEquals(EntrySource.UNKNOWN.name, legacy.entrySource)
        assertEquals(1, summary.unknown)
        assertEquals(0, summary.passiveFeed)
        assertNull(summary.passiveFraction)
    }

    @Test fun twoClassifiedVisitsDoNotProduceARatio() {
        val summary = summarizeEntrySources(listOf(
            event(2000, EntrySource.PASSIVE_FEED), event(3000, EntrySource.ACTIVE_SEARCH)
        ), window)
        assertEquals(2, summary.classified)
        assertNull(summary.passiveFraction)
    }

    @Test fun damagedSourceValueIsNotCountedAsKnown() {
        val damaged = event(2000, EntrySource.PASSIVE_FEED).copy(entrySource = "PASSIVE")
        val summary = summarizeEntrySources(listOf(damaged), window)
        assertEquals(1, summary.unknown)
        assertEquals(0, summary.passiveFeed)
    }
}
