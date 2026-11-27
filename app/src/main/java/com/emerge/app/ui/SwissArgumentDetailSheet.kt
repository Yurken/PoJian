package com.emerge.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.emerge.app.analysis.CognitiveReport
import com.emerge.app.analysis.EventSemantics
import com.emerge.app.data.BrowseEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class SwissArgumentSelection(val title: String, val conditions: String = "",
    val details: SwissViewpointDetails)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwissArgumentDetailSheet(selection: SwissArgumentSelection, events: List<BrowseEvent>,
    semantics: List<EventSemantics>, report: CognitiveReport?, appNames: Map<String, String>, onDismiss: () -> Unit) {
    var sourceId by remember(selection) { mutableStateOf<Long?>(null) }
    val listState = rememberLazyListState()
    val byId = remember(events) { events.associateBy { it.id } }
    val sources = remember(selection, events) {
        selection.details.sourceIds.mapNotNull { swissSourceEvent(it, events) }.distinctBy { it.id }
    }
    val evidence = remember(selection, events) {
        selection.details.evidence.mapNotNull { fragment ->
            val owners = fragment.eventIds.filter { byId[it]?.visibleText?.contains(fragment.text) == true }
            if (owners.isEmpty()) null else fragment.copy(eventIds = owners, historyMatches = fragment.historyMatches.filter { match ->
                byId[match.eventId]?.let { prior -> prior.visibleText.contains(match.quote) &&
                    owners.any { id -> prior.timestamp < byId.getValue(id).timestamp } } == true
            })
        }
    }
    val source = sourceId?.let { swissSourceEvent(it, events) }
    val secureResults = remember(selection, events, semantics) {
        selection.details.sourceIds.mapNotNull { id -> byId[id]?.let { event ->
            semantics.filter { it.eventId == id }.maxByOrNull { it.analyzedAt }?.takeIf { it.validFor(event) }?.semanticV2
        } }.distinct()
    }
    if (source != null) {
        SwissWorkDetailSheet(source, events, semantics, report, appNames,
            onDismiss = { sourceId = null }, onRelated = { sourceId = it.id })
        return
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = PageBackground,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().testTag("swiss-argument-detail"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = selection.title,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Ink
                        )
                        PojianIconButton(onDismiss, Modifier.testTag("argument-detail-close")) { Icon(Icons.Outlined.Close, "关闭") }
                    }
                    if (selection.conditions.isNotBlank()) {
                        Text(selection.conditions, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = DesignTokens.Ink.copy(alpha = 0.06f)
                    ) {
                        Text(
                            text = "${selection.details.workCount} 篇",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = Muted
                        )
                    }
                }
            }
            item("evidence-header") {
                Text(
                    text = "核心依据与历史对照",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink
                )
            }
            secureResults.forEachIndexed { index, result ->
                if (result.emotionalGuidance.isOverExtrapolation) item("guidance-$index") {
                    GuidanceEvidenceCard(result.emotionalGuidance)
                }
                result.facts.mapNotNull { it.matchedSourceNote }.distinct().forEachIndexed { noteIndex, note ->
                    item("source-note-$index-$noteIndex") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFFFFBEB),
                            border = BorderStroke(1.dp, Color(0xFFFDE68A))
                        ) {
                            Text(
                                text = note,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                color = Color(0xFFB45309),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
            if (evidence.isEmpty()) item("no-evidence") { Text("暂无依据", color = Muted) }
            evidence.forEachIndexed { index, fragment ->
                item("evidence-$index") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, DesignTokens.Border)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (fragment.label.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = Color(0xFFF4F4F5)
                                ) {
                                    Text(
                                        text = fragment.label,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted
                                    )
                                }
                            }
                            Text(fragment.text, style = MaterialTheme.typography.bodyMedium, color = Ink)
                        }
                    }
                }
                items(fragment.eventIds, key = { "evidence-$index-source-$it" }) { id ->
                    PojianTextButton({ sourceId = id }, Modifier.testTag("argument-evidence-$index-source-$id")) { Text("原文 #$id") }
                }
                items(fragment.historyMatches.distinct(), key = { "evidence-$index-history-${it.eventId}-${it.quote}" }) { match ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFFAFAFA),
                        border = BorderStroke(1.dp, DesignTokens.Border)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(match.quote, style = MaterialTheme.typography.bodySmall, color = Muted)
                            PojianTextButton({ sourceId = match.eventId }, Modifier.testTag("argument-history-${match.eventId}")) { Text("历史记录 #${match.eventId}") }
                        }
                    }
                }
            }
            item("sources-header") {
                Text(
                    text = "原文",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink
                )
            }
            items(sources, key = { "source-${it.id}" }) { event ->
                SwissCard(onClick = { sourceId = event.id }, modifier = Modifier.testTag("argument-source-${event.id}")) {
                    Text(appNames[event.packageName] ?: swissKnownApps[event.packageName] ?: event.packageName,
                        style = MaterialTheme.typography.labelMedium, color = Muted)
                    Text(event.visibleText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                        maxLines = 3, style = MaterialTheme.typography.bodyMedium)
                    Text(DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochMilli(event.timestamp)), style = MaterialTheme.typography.labelSmall, color = Muted)
                    WorkSourceButton(event, onUnavailable = { sourceId = event.id })
                }
            }
        }
    }
}
