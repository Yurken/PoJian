package com.emerge.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class EntrySourceClassifierTest {
    private fun signals(selected: Set<String> = emptySet(), input: Boolean = false,
        filters: Set<String> = emptySet(), list: Boolean = false, detail: Boolean = false) =
        EntrySignals(selected, input, filters, list, detail)

    @Test fun selectedFeedTabIsPassiveFeed() {
        assertEquals(EntrySource.PASSIVE_FEED, EntrySourceClassifier.surface(signals(selected = setOf("推荐"))))
    }

    @Test fun selectedFollowTabIsSocialFollow() {
        assertEquals(EntrySource.SOCIAL_FOLLOW, EntrySourceClassifier.surface(signals(selected = setOf("关注"))))
    }

    @Test fun searchInputWithTwoFilterTabsIsActiveSearch() {
        assertEquals(EntrySource.ACTIVE_SEARCH,
            EntrySourceClassifier.surface(signals(input = true, filters = setOf("综合", "最新"))))
    }

    @Test fun oneFilterTabAloneIsNotASearchPage() {
        assertEquals(EntrySource.UNKNOWN,
            EntrySourceClassifier.surface(signals(input = true, filters = setOf("综合"))))
    }

    @Test fun recommendationListIsPassiveFeedWithoutSelectedTab() {
        assertEquals(EntrySource.PASSIVE_FEED, EntrySourceClassifier.surface(signals(list = true)))
    }

    @Test fun detailPageInheritsSearchWithinWindowOnly() {
        val tracker = EntrySourceTracker()
        assertEquals(EntrySource.ACTIVE_SEARCH, tracker.observe("com.x", signals(input = true, filters = setOf("综合", "最新")), 1000L))
        assertEquals(EntrySource.ACTIVE_SEARCH, tracker.observe("com.x", signals(detail = true), 40_000L))
        assertEquals(EntrySource.UNKNOWN, tracker.observe("com.x", signals(detail = true), 47_000L))
    }

    @Test fun detailPageInheritsFeedButExplicitSearchWins() {
        val tracker = EntrySourceTracker()
        assertEquals(EntrySource.PASSIVE_FEED, tracker.observe("com.x", signals(list = true), 1000L))
        assertEquals(EntrySource.PASSIVE_FEED, tracker.observe("com.x", signals(detail = true), 10_000L))
        assertEquals(EntrySource.ACTIVE_SEARCH,
            tracker.observe("com.x", signals(input = true, filters = setOf("综合", "最新")), 20_000L))
    }

    @Test fun feedTabClearsSearchInheritance() {
        val tracker = EntrySourceTracker()
        tracker.observe("com.x", signals(input = true, filters = setOf("综合", "最新")), 1000L)
        assertEquals(EntrySource.PASSIVE_FEED, tracker.observe("com.x", signals(selected = setOf("推荐")), 5000L))
        assertEquals(EntrySource.PASSIVE_FEED, tracker.observe("com.x", signals(detail = true), 6000L))
    }

    @Test fun packageSwitchDoesNotInheritAnotherApplication() {
        val tracker = EntrySourceTracker()
        tracker.observe("com.x", signals(input = true, filters = setOf("综合", "最新")), 1000L)
        assertEquals(EntrySource.UNKNOWN, tracker.observe("com.y", signals(detail = true), 2000L))
    }

    @Test fun isolatedDetailPageStaysUnknown() {
        assertEquals(EntrySource.UNKNOWN, EntrySourceClassifier.surface(signals(detail = true)))
    }
}
