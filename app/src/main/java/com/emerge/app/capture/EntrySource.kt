package com.emerge.app.capture

/** How the current page was reached. Derived only from visible structure, never from the user's input value. */
enum class EntrySource { PASSIVE_FEED, ACTIVE_SEARCH, SOCIAL_FOLLOW, UNKNOWN }

/** Visible signals collected while walking the current window; no query text is read or retained. */
data class EntrySignals(
    val selectedLabels: Set<String> = emptySet(),
    val searchInputVisible: Boolean = false,
    val searchFilterLabels: Set<String> = emptySet(),
    val recommendationList: Boolean = false,
    val workDetail: Boolean = false
)

/**
 * Deterministic surface rules. A detail page usually shows no navigation anchor, so the tracker
 * carries the surface seen immediately before it for a bounded window.
 */
object EntrySourceClassifier {
    const val INHERIT_WINDOW_MS = 45_000L
    private val followLabels = setOf("关注", "朋友", "好友", "动态", "关注的人")
    private val feedLabels = setOf("推荐", "发现", "热门", "热榜", "精选", "同城")
    private val searchFilters = setOf("综合", "最新", "最热", "用户", "图文", "视频", "商品", "问答", "直播")

    fun isSearchFilter(label: String): Boolean = label.trim() in searchFilters

    fun surface(signals: EntrySignals): EntrySource = when {
        signals.selectedLabels.any { it.trim() in followLabels } -> EntrySource.SOCIAL_FOLLOW
        signals.searchInputVisible && signals.searchFilterLabels.count { it.trim() in searchFilters } >= 2 ->
            EntrySource.ACTIVE_SEARCH
        signals.selectedLabels.any { it.trim() in feedLabels } || signals.recommendationList -> EntrySource.PASSIVE_FEED
        else -> EntrySource.UNKNOWN
    }
}

/** One tracker per accessibility service. Package switches never inherit another app's context. */
internal class EntrySourceTracker {
    private var packageName = ""
    private var hint = EntrySource.UNKNOWN
    private var hintAt = 0L

    fun observe(packageName: String, signals: EntrySignals, now: Long): EntrySource {
        if (packageName != this.packageName) {
            this.packageName = packageName
            hint = EntrySource.UNKNOWN
            hintAt = 0L
        }
        val surface = EntrySourceClassifier.surface(signals)
        if (surface != EntrySource.UNKNOWN) {
            hint = surface
            hintAt = now
            return surface
        }
        if (signals.workDetail && hint != EntrySource.UNKNOWN && now - hintAt in 0 until EntrySourceClassifier.INHERIT_WINDOW_MS) {
            return hint
        }
        return EntrySource.UNKNOWN
    }

    fun reset() {
        packageName = ""
        hint = EntrySource.UNKNOWN
        hintAt = 0L
    }
}
