package com.emerge.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.emerge.app.analysis.*
import com.emerge.app.data.BrowseEvent
import java.util.Locale

internal fun LazyListScope.swissReportSections(
    report: CognitiveReport,
    events: List<BrowseEvent>,
    brief: PersonalReportBrief? = null,
    entrySources: EntrySourceSummary? = null,
    appNames: Map<String, String> = emptyMap(),
    onSelect: (SwissArgumentSelection) -> Unit
) {
    val resolvedBrief = brief ?: PersonalReportBrief.build(report, entrySources)
    var sectionIndex = 1
    fun nextIndex() = sectionIndex++.toString().padStart(2, '0')

    // 核心结论摘要
    if (resolvedBrief.takeaways.isNotEmpty()) {
        val idx = nextIndex()
        item("brief-summary") {
            ReportSectionHeader(idx, "核心发现")
            Spacer(Modifier.height(8.dp))
            SwissCard {
                resolvedBrief.takeaways.forEachIndexed { i, item ->
                    if (i > 0) HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
                    val dotColor = when (item.tone) {
                        InsightTone.ALERT -> DesignTokens.Rose
                        InsightTone.CAUTION -> DesignTokens.Amber
                        InsightTone.POSITIVE -> DesignTokens.Emerald
                        InsightTone.NEUTRAL -> DesignTokens.Blue
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = dotColor
                            )
                            Text(
                                text = item.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink
                            )
                        }
                    }
                }
            }
        }
    }

    // 进入来源与应用分布
    val apps = report.workStatistics?.apps.orEmpty()
    val hasClassifiedSources = entrySources != null && entrySources.classified >= EntrySourceSummary.MIN_CLASSIFIED
    if (hasClassifiedSources || apps.isNotEmpty()) {
        val idx = nextIndex()
        item("source-structure") {
            ReportSectionHeader(idx, "信息来源构成")
            Spacer(Modifier.height(8.dp))
            SwissCard {
                if (hasClassifiedSources) {
                    val sources = entrySources!!
                    val classified = sources.classified.toFloat().coerceAtLeast(1f)
                    val segments = listOf(
                        Triple("推荐流", sources.passiveFeed, DesignTokens.Rose),
                        Triple("主动搜索", sources.activeSearch, DesignTokens.Emerald),
                        Triple("关注页", sources.socialFollow, DesignTokens.Blue)
                    ).filter { it.second > 0 }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(DesignTokens.Border)
                    ) {
                        segments.forEach { (_, count, color) ->
                            Box(
                                modifier = Modifier
                                    .weight(count / classified)
                                    .fillMaxHeight()
                                    .background(color)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        segments.forEach { (label, count, color) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(color))
                                Text(
                                    text = "$label ${ReportExporter.percent(count, entrySources.classified)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted
                                )
                            }
                        }
                    }
                }
                if (apps.isNotEmpty()) {
                    if (hasClassifiedSources) {
                        HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
                    }
                    val totalWorks = report.workStatistics?.total?.coerceAtLeast(1) ?: 1
                    apps.take(4).forEach { app ->
                        val name = appNames[app.packageName] ?: swissKnownApps[app.packageName] ?: platformName(app.packageName)
                        val ratio = (app.count.toFloat() / totalWorks).coerceIn(0f, 1f)
                        ReportProgressRow(
                            label = name,
                            trailing = "${app.count} 篇 · ${formatDuration(app.durationMillis)}",
                            fraction = ratio,
                            barColor = DesignTokens.Ink
                        )
                    }
                }
            }
        }
    }

    // 过度推断与情绪引导对照
    if (resolvedBrief.guidances.isNotEmpty()) {
        val idx = nextIndex()
        item("guidance-section") {
            ReportSectionHeader(idx, "情绪引导与过度推断", "${resolvedBrief.guidances.size} 处")
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                resolvedBrief.guidances.take(4).forEach { guidance ->
                    GuidanceEvidenceCard(guidance)
                }
            }
        }
    }

    // 信息覆盖盲区与行动建议
    if (resolvedBrief.blindSpots.isNotEmpty() || resolvedBrief.actions.isNotEmpty()) {
        val idx = nextIndex()
        item("actions-section") {
            ReportSectionHeader(idx, "破茧行动清单", "${resolvedBrief.actions.size} 项")
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (resolvedBrief.actions.isNotEmpty()) {
                    SwissCard {
                        resolvedBrief.actions.forEachIndexed { i, action ->
                            if (i > 0) HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${i + 1}. ${action.title}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Ink
                                )
                                Text(
                                    text = action.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted
                                )
                            }
                        }
                    }
                }
                if (resolvedBrief.blindSpots.isNotEmpty()) {
                    InformationSupplementPanel(resolvedBrief.blindSpots)
                }
            }
        }
    }

    // 内容情绪
    val summary = report.emotionExposure
    val emotionIdx = nextIndex()
    item("emotion-header") {
        ReportSectionHeader(
            emotionIdx,
            "内容情绪",
            "已分析 ${summary.knownWorks} · 未分析 ${summary.unknownWorks}"
        )
    }
    items(summary.counts, key = { "emotion-${it.category}" }) { count ->
        val ratio = if (summary.knownWorks > 0) (count.works.toFloat() / summary.knownWorks).coerceIn(0f, 1f) else 0f
        val barColor = emotionColor(count.category)
        SwissCard(onClick = {
            val evidence = summary.works.flatMap { it.emotions }.filter { it.category == count.category }.distinct()
            onSelect(SwissArgumentSelection(count.category.label, details = SwissViewpointDetails(count.works, count.eventIds,
                evidence.map { SwissEvidenceSource(it.evidence, listOf(it.eventId), label =
                    it.level.label + it.trigger?.let { trigger -> " · 诱因 · $trigger" }.orEmpty()) })))
        }, modifier = Modifier.testTag("report-emotion-${count.category.name}")) {
            ReportProgressRow(
                label = count.category.label,
                trailing = "${count.works} 篇 · ${ReportExporter.percent(count.works, summary.knownWorks)}",
                fraction = ratio,
                barColor = barColor
            )
        }
    }
    if (summary.unknownWorks > 0) item("emotion-unknown") {
        PojianTextButton({
            onSelect(SwissArgumentSelection("未分析", details = SwissViewpointDetails(summary.unknownWorks,
                summary.works.filter { it.emotions.isEmpty() }.flatMap { it.eventIds }, emptyList())))
        }, Modifier.testTag("report-emotion-unknown")) { Text("未分析 ${summary.unknownWorks} 篇") }
    }

    // 近7天观察
    val exposure = report.exposure
    if (exposure != null) {
        val expIdx = nextIndex()
        item("exposure-header") { ReportSectionHeader(expIdx, "近7天观察") }
        if (exposure.viewpoints.isEmpty()) item("exposure-empty") {
            SwissCard { Text("观察不足", color = Muted) }
        }
        items(exposure.viewpoints, key = { "exposure-${it.key}" }) { view ->
            val share = view.share.toFloat().coerceIn(0f, 1f)
            val theme = computeCocoonTheme(share * 100f)
            val accent = Color(theme.colorArgb)
            SwissCard(onClick = {
                val ids = view.supportingEventIds
                val parents = ids.mapNotNull { swissSourceEvent(it, events) }.distinctBy { it.id }
                onSelect(SwissArgumentSelection(view.topic + " · " + view.stance,
                    conditions = view.latest.conditions, details = SwissViewpointDetails(
                        BrowseWorkKey.resolve(parents).distinct().size, ids,
                        view.longitudinal.evidence.map { SwissEvidenceSource(it.quote, listOf(it.eventId), it.historyMatches) })))
            }, modifier = Modifier.testTag("report-exposure-${view.key}")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = view.topic,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(theme.backgroundArgb),
                        border = BorderStroke(1.dp, Color(theme.borderArgb))
                    ) {
                        Text(
                            text = String.format(Locale.CHINA, "%.1f%%", view.share * 100),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    }
                }
                Text(view.title, style = MaterialTheme.typography.bodyMedium, color = Ink)
                Text(
                    listOf(view.subject, view.dimension, view.stance).filter(String::isNotBlank).distinct().joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(DesignTokens.Border)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(share.coerceAtLeast(0.03f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .background(accent)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "${view.distribution.contacts} 次接触 · ${view.distribution.days} 天",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted
                    )
                    Text(
                        "依据重复 ${view.longitudinal.repeated}/${view.longitudinal.known}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted
                    )
                }
            }
        }
    }

    // 主题观点
    if (report.topicDigests.isNotEmpty()) {
        val topicIdx = nextIndex()
        item("topics-root-header") { ReportSectionHeader(topicIdx, "主题观点与依据") }
    }
    report.topicDigests.forEach { topic ->
        item("topic-${topic.key}") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = topic.topic + topic.subject.takeIf { it.isNotBlank() && it != topic.topic }?.let { " · $it" }.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = DesignTokens.Ink.copy(alpha = 0.06f)
                ) {
                    Text(
                        text = "${topic.workCount} 篇",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted
                    )
                }
            }
        }
        items(topic.viewpoints, key = { "topic-${topic.key}-view-${it.key}" }) { viewpoint ->
            SwissCard(onClick = {
                onSelect(SwissArgumentSelection(viewpoint.quote, viewpoint.conditions,
                    SwissViewpointDetails(viewpoint.workCount, viewpoint.observations.map { it.eventId }.distinct(),
                        viewpoint.evidence.map { SwissEvidenceSource(it.text, it.eventIds, it.historyMatches, it.type.label) })))
            }, modifier = Modifier.testTag("report-viewpoint-${viewpoint.key}")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val stanceTag = listOf(viewpoint.dimension, viewpoint.stance).filter(String::isNotBlank).joinToString(" · ")
                    if (stanceTag.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = DesignTokens.Blue.copy(alpha = 0.08f)
                        ) {
                            Text(
                                text = stanceTag,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = DesignTokens.Blue
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "${viewpoint.workCount} 篇 · ${viewpoint.evidence.size} 条依据",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted
                    )
                }
                Text(viewpoint.quote, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Ink)
                if (viewpoint.conditions.isNotBlank()) {
                    Text(viewpoint.conditions, style = MaterialTheme.typography.labelSmall, color = Muted)
                }
                viewpoint.evidence.firstOrNull()?.let { firstEvidence ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFFAFAFA),
                        border = BorderStroke(1.dp, DesignTokens.Border)
                    ) {
                        Text(
                            text = firstEvidence.text,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportSectionHeader(index: String, title: String, meta: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(5.dp),
            color = DesignTokens.Ink,
            contentColor = Color.White
        ) {
            Text(
                text = index,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelSmall
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
            modifier = Modifier.weight(1f)
        )
        if (!meta.isNullOrBlank()) {
            Text(meta, style = MaterialTheme.typography.labelSmall, color = Muted)
        }
    }
}

@Composable
private fun ReportProgressRow(label: String, trailing: String, fraction: Float, barColor: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = trailing,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = Muted
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(DesignTokens.Border.copy(alpha = 0.7f))
        ) {
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0.03f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(barColor)
                )
            }
        }
    }
}

private fun emotionColor(category: EmotionCategory): Color = when (category) {
    EmotionCategory.ANXIETY -> DesignTokens.Amber
    EmotionCategory.ANGER -> DesignTokens.Rose
    EmotionCategory.FEAR -> Color(0xFFEA580C)
    EmotionCategory.SADNESS -> DesignTokens.Blue
    EmotionCategory.JOY -> DesignTokens.Emerald
    EmotionCategory.NEUTRAL -> DesignTokens.MutedText
}
