package com.emerge.app.analysis

import java.util.Locale

internal enum class InsightTone { NEUTRAL, POSITIVE, CAUTION, ALERT }

internal data class PersonalInsightItem(
    val label: String,
    val summary: String,
    val tone: InsightTone = InsightTone.NEUTRAL
)

internal data class PersonalActionItem(
    val title: String,
    val detail: String,
    val query: String? = null
)

internal data class PersonalReportBrief(
    val takeaways: List<PersonalInsightItem>,
    val actions: List<PersonalActionItem>,
    val guidances: List<SemanticGuidance>,
    val blindSpots: List<SemanticBlindSpot>
) {
    companion object {
        fun build(report: CognitiveReport, entrySources: EntrySourceSummary? = null): PersonalReportBrief {
            val takeaways = mutableListOf<PersonalInsightItem>()
            val actions = mutableListOf<PersonalActionItem>()
            val guidances = report.semanticV2.values
                .map { it.emotionalGuidance }
                .filter { it.isOverExtrapolation && it.spanVerified }
                .distinctBy { it.factSpan to it.conclusionSpan }
            val blindSpots = report.semanticV2.values
                .flatMap { it.blindSpots }
                .distinctBy { it.dimension to it.sanitizedQuery }
                .take(4)

            val primary = report.periodExposure?.primary ?: report.periodExposure?.viewpoints?.firstOrNull()
            val distribution = primary?.distribution
            if (primary != null && distribution != null && distribution.classified > 0 && primary.share.isFinite()) {
                val pct = formatPercent(primary.share)
                val tone = when {
                    primary.share >= 0.75 -> InsightTone.ALERT
                    primary.share >= 0.55 -> InsightTone.CAUTION
                    else -> InsightTone.POSITIVE
                }
                val stanceText = listOf(primary.subject, primary.stance).filter(String::isNotBlank).joinToString(" · ")
                val scope = if (stanceText.isNotBlank()) "「${primary.topic}」$stanceText" else "「${primary.topic}」"
                takeaways += PersonalInsightItem(
                    label = if (primary.share >= 0.70) "立场集中" else "立场分布",
                    summary = "$scope 占比 $pct（${distribution.classified}/${distribution.contacts} 次接触）",
                    tone = tone
                )
                if (primary.share >= 0.65) {
                    actions += PersonalActionItem(
                        title = "补充「${primary.topic}」对照视角",
                        detail = "当前周期内 ${primary.stance.ifBlank { "同一立场" }} 占比达 $pct，建议检索不同样本与反例。"
                    )
                }
                val repeated = primary.longitudinal
                if (repeated.known >= 2 && repeated.repeated > 0) {
                    val repeatPct = formatPercent(repeated.repeatedShare)
                    if (repeated.repeatedShare >= 0.5) {
                        takeaways += PersonalInsightItem(
                            label = "依据重复",
                            summary = "「${primary.topic}」中 ${repeated.repeated}/${repeated.known} 篇（$repeatPct）重复引用已有依据",
                            tone = InsightTone.CAUTION
                        )
                        actions += PersonalActionItem(
                            title = "回查「${primary.topic}」原始出处",
                            detail = "${repeated.repeated}/${repeated.known} 篇作品复用既有依据，优先核对一手材料而非重复转述。"
                        )
                    }
                }
            }

            val facts = report.reportNewFactMetric()
            if (facts.total > 0 && facts.known > 0) {
                takeaways += PersonalInsightItem(
                    label = "信息增量",
                    summary = "新增事实 ${facts.display} · 独立来源 ${report.independentSources().display}",
                    tone = InsightTone.POSITIVE
                )
            }

            val passiveFraction = entrySources?.passiveFraction
            if (entrySources != null && passiveFraction != null) {
                val feedShare = passiveFraction.toDouble()
                val parts = buildList {
                    if (entrySources.passiveFeed > 0) add("推荐流 ${entrySources.passiveFeed} 次")
                    if (entrySources.activeSearch > 0) add("主动搜索 ${entrySources.activeSearch} 次")
                    if (entrySources.socialFollow > 0) add("关注页 ${entrySources.socialFollow} 次")
                }
                takeaways += PersonalInsightItem(
                    label = "获取方式",
                    summary = "推荐流占比 ${formatPercent(feedShare)}（${parts.joinToString(" · ")}）",
                    tone = if (feedShare >= 0.75) InsightTone.CAUTION else InsightTone.NEUTRAL
                )
                if (feedShare >= 0.75 && entrySources.passiveFeed >= 3) {
                    actions += PersonalActionItem(
                        title = "增加主动检索比例",
                        detail = "本周期 ${formatPercent(feedShare)} 的浏览来自被动推荐流，针对核心议题主动检索更易获取异质信息。"
                    )
                }
            }

            if (guidances.isNotEmpty()) {
                val mechanisms = guidances.flatMap {
                    listOf(it.scopeExtrapolation, it.certaintyUpgrade, it.emotionAmplification)
                }.filter(String::isNotBlank).distinct().take(3)
                takeaways += PersonalInsightItem(
                    label = "过度推断",
                    summary = "检出 ${guidances.size} 处情绪化外推" +
                        mechanisms.takeIf { it.isNotEmpty() }?.let { "（${it.joinToString(" / ")}）" }.orEmpty(),
                    tone = InsightTone.ALERT
                )
                val first = guidances.first()
                actions += PersonalActionItem(
                    title = "核对过度推断结论边界",
                    detail = "原文事实「${first.factSpan.take(40)}」被外推为「${first.conclusionSpan.take(40)}」，需核对适用范围与前提条件。"
                )
            }

            val topEmotion = report.emotionExposure.counts.maxByOrNull { it.works }
            if (topEmotion != null && report.emotionExposure.knownWorks > 0) {
                val ratio = topEmotion.works.toDouble() / report.emotionExposure.knownWorks
                takeaways += PersonalInsightItem(
                    label = "高频情绪",
                    summary = "${topEmotion.category.label}占比 ${formatPercent(ratio)}（${topEmotion.works}/${report.emotionExposure.knownWorks} 篇）",
                    tone = if (ratio >= 0.5) InsightTone.CAUTION else InsightTone.NEUTRAL
                )
                if (ratio >= 0.4 && topEmotion.works >= 2) {
                    val triggers = report.emotionExposure.works
                        .flatMap { it.emotions }
                        .filter { it.category == topEmotion.category }
                        .mapNotNull { it.trigger?.takeIf(String::isNotBlank) }
                        .distinct()
                        .take(2)
                    actions += PersonalActionItem(
                        title = "留意「${topEmotion.category.label}」集中触发",
                        detail = if (triggers.isNotEmpty()) "常见诱因：${triggers.joinToString("、")}；阅读时注意区分事实陈述与情绪渲染。"
                        else "本周期 ${topEmotion.works} 篇内容带有${topEmotion.category.label}倾向，建议对照中性事实来源。"
                    )
                }
            }

            blindSpots.forEach { spot ->
                actions += PersonalActionItem(
                    title = "补齐盲区：${spot.dimension}",
                    detail = spot.gapTip,
                    query = spot.sanitizedQuery.takeIf(String::isNotBlank)
                )
            }

            return PersonalReportBrief(
                takeaways = takeaways.take(5),
                actions = actions.take(6),
                guidances = guidances,
                blindSpots = blindSpots
            )
        }

        private fun formatPercent(value: Double): String =
            String.format(Locale.CHINA, "%.1f%%", value.coerceIn(0.0, 1.0) * 100.0)
    }
}
