package com.emerge.app.analysis

import com.emerge.app.capture.EntrySource
import com.emerge.app.data.BrowseEvent

/** Visits with a known entry surface in the selected window. Materials are not visits. */
data class EntrySourceSummary(
    val passiveFeed: Int = 0,
    val activeSearch: Int = 0,
    val socialFollow: Int = 0,
    val unknown: Int = 0
) {
    val classified: Int get() = passiveFeed + activeSearch + socialFollow
    /** No ratio from one or two visits: a small sample must stay visibly unavailable. */
    val passiveFraction: Float?
        get() = if (classified < MIN_CLASSIFIED) null else passiveFeed.toFloat() / classified

    companion object { const val MIN_CLASSIFIED = 3 }
}

fun summarizeEntrySources(events: List<BrowseEvent>, window: ObservationWindow): EntrySourceSummary {
    val counts = events.asSequence()
        .filter { it.sourceType == "accessibility" && window.contains(it) }
        .map { it.entrySourceValue }
        .groupingBy { it }
        .eachCount()
    return EntrySourceSummary(
        passiveFeed = counts[EntrySource.PASSIVE_FEED] ?: 0,
        activeSearch = counts[EntrySource.ACTIVE_SEARCH] ?: 0,
        socialFollow = counts[EntrySource.SOCIAL_FOLLOW] ?: 0,
        unknown = counts[EntrySource.UNKNOWN] ?: 0
    )
}

/** Legacy or damaged rows are unknown; they are never folded into a known surface. */
val BrowseEvent.entrySourceValue: EntrySource
    get() = runCatching { EntrySource.valueOf(entrySource) }.getOrDefault(EntrySource.UNKNOWN)
