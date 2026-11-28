package com.emerge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.emerge.app.analysis.*
import com.emerge.app.data.BrowseEvent
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private data class PreparedDialogReport(val report: CognitiveReport, val progress: ReportAnalysisProgress)

@Composable
internal fun SwissReportDialog(events: List<BrowseEvent>, semantics: List<EventSemantics>, now: Long, onDismiss: () -> Unit,
    purpose: String = "", onPurposeChange: (String) -> Unit = {}, analysisStatuses: Map<Long, String> = emptyMap(),
    appNames: Map<String, String> = emptyMap()) {
    var level by rememberSaveable { mutableIntStateOf(1) }
    // Returning from the document picker refreshes the app clock; the opened report keeps its window.
    val anchorNow = rememberSaveable { now }
    val periods = listOf(StatisticsPeriod.HOUR, StatisticsPeriod.DAY, StatisticsPeriod.MONTH)
    val selectedPeriod = periods[level]
    val zone = ZoneId.systemDefault()
    val entrySources = remember(events, selectedPeriod, anchorNow, zone) {
        summarizeEntrySources(events, ObservationWindow.forPeriod(selectedPeriod, anchorNow, zone))
    }
    val request = SwissReportRequest(events, semantics, selectedPeriod, anchorNow, purpose, analysisStatuses)
    val contentRequest = request.copy(analysisStatuses = emptyMap())
    // The dialog has three periods and one anchored snapshot. Reuse only results from that snapshot.
    val reports = remember(events, semantics, anchorNow, purpose) {
        mutableMapOf<StatisticsPeriod, PreparedDialogReport>()
    }
    var retry by remember { mutableIntStateOf(0) }
    var loadError by remember(contentRequest) { mutableStateOf(false) }
    val result by produceState<Pair<SwissReportRequest, PreparedDialogReport>?>(null, contentRequest, retry) {
        value = reports[contentRequest.period]?.let { contentRequest to it }
        loadError = false
        try {
            if (value == null) {
                val report = withContext(Dispatchers.Default) {
                    val task = currentCoroutineContext()
                    val content = buildSwissReport(contentRequest) { task.ensureActive() }
                    PreparedDialogReport(content, ReportAnalysisProgress(contentRequest.events, content))
                }
                reports[contentRequest.period] = report
                value = contentRequest to report
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { loadError = true }
    }
    val prepared = result?.takeIf { it.first == contentRequest }?.second
    val report = remember(prepared, analysisStatuses) {
        prepared?.let { it.progress.applyTo(it.report, analysisStatuses) }
    }
    val brief = remember(report, entrySources) {
        report?.let { PersonalReportBrief.build(it, entrySources) }
    }
    var selection by remember(request) { mutableStateOf<SwissArgumentSelection?>(null) }
    var previewReport by remember(request) { mutableStateOf<CognitiveReport?>(null) }
    val context = LocalContext.current
    val exportModel: SwissReportExportViewModel = viewModel()
    val exportState = exportModel.session
    SideEffect { exportModel.updateRequest(request) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        exportModel.updateRequest(request)
        exportModel.export(uri, context.applicationContext.contentResolver, context.applicationContext.packageManager)
    }
    fun export(pdf: Boolean) {
        val snapshot = report ?: return
        exportModel.updateRequest(request)
        if (!exportState.prepare(request, snapshot, pdf)) return
        val date = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(snapshot.generatedAt))
        save.launch("破茧-${listOf("小时报告", "每日报告", "月度报告")[level]}-$date.${if (pdf) "pdf" else "json"}")
    }
    val dismiss = { exportModel.close(); onDismiss() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(.94f).widthIn(max = 720.dp).fillMaxHeight(.9f).testTag("swiss-report-dialog"),
            shape = RoundedCornerShape(20.dp),
            color = PageBackground,
            border = BorderStroke(1.dp, DesignTokens.Border),
            tonalElevation = 0.dp
        ) {
            Column(Modifier.fillMaxSize()) {
                // Header
                Surface(color = Color.White) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "浏览报告",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink,
                                modifier = Modifier.weight(1f)
                            )
                            report?.period?.let { periodLabel ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = DesignTokens.Ink.copy(alpha = 0.06f)
                                ) {
                                    Text(
                                        text = periodLabel,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = Muted
                                    )
                                }
                            }
                            PojianIconButton(dismiss) { Icon(Icons.Outlined.Close, "关闭") }
                        }
                        PojianSegmentedTabs(
                            listOf("小时报告", "每日报告", "月度报告"),
                            level,
                            { level = it },
                            modifier = Modifier.testTag("report-levels")
                        )
                        PojianTextField(
                            value = purpose,
                            onValueChange = { onPurposeChange(it.take(120)) },
                            label = { Text("浏览目的") },
                            modifier = Modifier.fillMaxWidth().testTag("purpose-input"),
                            maxLines = 2
                        )
                    }
                }
                HorizontalDivider(color = DesignTokens.Border)

                // Scrollable Body
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("swiss-report-content"),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    when {
                        loadError -> item("error") {
                            SwissCard {
                                Text("报告生成失败", color = DesignTokens.Rose, fontWeight = FontWeight.Medium)
                                PojianTextButton({ retry++ }) { Text("重试") }
                            }
                        }
                        report == null -> item("loading") {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        else -> {
                            item("kpi-grid") {
                                ReportKpiGrid(report)
                            }
                            if (report.rawRecords == 0) {
                                item("empty") {
                                    SwissCard { Text("暂无记录", color = Muted) }
                                }
                            } else {
                                swissReportSections(
                                    report = report,
                                    events = events,
                                    brief = brief,
                                    entrySources = entrySources,
                                    appNames = appNames
                                ) { selection = it }
                            }
                        }
                    }
                }

                // Footer Export Bar
                HorizontalDivider(color = DesignTokens.Border)
                Surface(color = Color.White) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        exportState.status?.let { statusText ->
                            Text(statusText, style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PojianButton(
                                onClick = { report?.let { previewReport = it } },
                                modifier = Modifier.weight(1f).testTag("report-preview-pdf"),
                                enabled = report != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) { Text("预览 PDF", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            PojianSecondaryButton(
                                onClick = { export(true) },
                                modifier = Modifier.weight(1f),
                                enabled = report != null && !exportState.exporting && exportState.pending == null,
                                border = BorderStroke(1.dp, DesignTokens.Border),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) { Text("保存 PDF", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            PojianSecondaryButton(
                                onClick = { export(false) },
                                modifier = Modifier.weight(1f),
                                enabled = report != null && !exportState.exporting && exportState.pending == null,
                                border = BorderStroke(1.dp, DesignTokens.Border),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) { Text("导出 JSON", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
    }
    if (report != null) selection?.let { selected ->
        SwissArgumentDetailSheet(selected, events, semantics, report, appNames, onDismiss = { selection = null })
    }
    previewReport?.let { snapshot ->
        ReportFilePreview(ReportPreviewSource.Generated(snapshot)) { previewReport = null }
    }
}

@Composable
private fun ReportKpiGrid(report: CognitiveReport) {
    val primaryExposure = report.periodExposure?.primary ?: report.periodExposure?.viewpoints?.firstOrNull()
    val share = primaryExposure?.takeIf { it.distribution.classified > 0 }?.share?.toFloat()?.takeIf { it.isFinite() }
    val shareTheme = share?.let { computeCocoonTheme(it * 100f) }
    val shareText = share?.let { String.format(Locale.CHINA, "%.0f%%", it * 100f) } ?: "—"
    val worksText = report.workStatistics?.let { "${it.total} 篇" } ?: "${report.rawRecords} 条"
    val factsText = report.reportNewFactMetric().display
    val durationText = swissReportDuration(report)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReportKpiTile(
                label = "浏览作品",
                value = worksText,
                sub = report.workStatistics?.let { "${it.visitCount} 次观看" },
                modifier = Modifier.weight(1f)
            )
            ReportKpiTile(
                label = "观点集中度",
                value = shareText,
                sub = shareTheme?.statusText,
                accentColor = shareTheme?.let { Color(it.colorArgb) },
                tintColor = shareTheme?.let { Color(it.backgroundArgb) },
                borderColor = shareTheme?.let { Color(it.borderArgb) },
                modifier = Modifier.weight(1f)
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReportKpiTile(
                label = "新增事实",
                value = factsText,
                sub = "核心观点 ${report.groups.size} 组",
                accentColor = if (factsText != "—" && factsText != "待分析") Color(0xFF047857) else null,
                modifier = Modifier.weight(1f)
            )
            ReportKpiTile(
                label = "浏览时长",
                value = durationText,
                sub = if (report.unknownDurationRecords > 0) "${report.unknownDurationRecords} 条时长未知" else null,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ReportKpiTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    accentColor: Color? = null,
    tintColor: Color? = null,
    borderColor: Color? = null
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = tintColor ?: Color.White,
        border = BorderStroke(1.dp, borderColor ?: DesignTokens.Border)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1)
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = accentColor ?: Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!sub.isNullOrBlank()) {
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor?.copy(alpha = 0.85f) ?: Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
