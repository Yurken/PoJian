package com.emerge.app.analysis

import com.emerge.app.ui.StatisticsPeriod
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PersonalReportInsightsTest {
    private fun baseReport() = CognitiveAnalyzer().analyze(
        emptyList(), StatisticsPeriod.MONTH, 1_792_123_200_000L, ZoneId.of("Asia/Shanghai")
    )

    @Test fun emptyReportProducesEmptyBriefWithoutInventedDiagnoses() {
        val brief = PersonalReportBrief.build(baseReport())
        assertTrue(brief.takeaways.isEmpty())
        assertTrue(brief.actions.isEmpty())
        assertTrue(brief.guidances.isEmpty())
        assertTrue(brief.blindSpots.isEmpty())
    }

    @Test fun briefExtractsConcentrationEntrySourceGuidanceAndBlindSpots() {
        val claim = ClaimObservation(
            1, 1_792_123_201_000L, "com.xingin.xhs", "就业", "所有毕业生都没有出路",
            emptyList(), "", false, Increment.NEW, null, subject = "毕业生", dimension = "前景", stance = "悲观"
        )
        val distribution = ExposureDistribution(20, 4, 16, mapOf("悲观" to 0.8, "乐观" to 0.2), mapOf("com.xingin.xhs" to 20))
        val view = ViewpointExposure(
            "k1", "就业", "毕业生", "前景", "悲观",
            distribution, 0.8, null, null, 1, true, claim, listOf(1),
            longitudinal = LongitudinalEvidenceAssessment(contacts = 6, days = 4, known = 4, repeated = 3)
        )
        val exposure = ExposureAssessment(0, 1, distribution, "就业", null, listOf(view), listOf(claim))
        val guidance = SemanticGuidance(
            isOverExtrapolation = true,
            factSpan = "某企业秋招缩减岗位",
            conclusionSpan = "所有毕业生都没有出路",
            scopeExtrapolation = "单个企业到全体毕业生",
            certaintyUpgrade = "绝对化结论",
            emotionAmplification = "无助化渲染",
            spanVerified = true
        )
        val blindSpot = SemanticBlindSpot("行业分布", "缺少制造业与新兴行业招聘数据对比", "2026 各行业 招聘 同比数据")
        val v2 = SemanticAnalysisV2(
            workId = "w1", topicName = "就业", isNewTopic = true,
            viewpoints = emptyList(), emotionalGuidance = guidance,
            blindSpots = listOf(blindSpot), dedupNewFactCount = 1, dedupTotalFactCount = 1,
            noveltyScore = 1.0, processingMs = 100
        )
        val report = baseReport().copy(
            claims = listOf(claim),
            periodExposure = exposure,
            semanticV2 = mapOf(1L to v2),
            emotionExposure = EmotionExposureSummary(
                knownWorks = 4, unknownWorks = 0,
                counts = listOf(EmotionCategoryCount(EmotionCategory.ANXIETY, 3, listOf(1, 2, 3))),
                works = listOf(EmotionWorkExposure("w1", listOf(1), emptyList(), listOf("就业"),
                    listOf(EmotionEvidence(1, EmotionCategory.ANXIETY, ImpactLevel.HIGH, "所有毕业生都没有出路", "秋招缩减"))))
            )
        )
        val entrySources = EntrySourceSummary(passiveFeed = 8, activeSearch = 2, socialFollow = 0, unknown = 0)
        val brief = PersonalReportBrief.build(report, entrySources)

        assertTrue(brief.takeaways.any { it.label == "立场集中" && it.tone == InsightTone.ALERT })
        assertTrue(brief.takeaways.any { it.label == "依据重复" })
        assertTrue(brief.takeaways.any { it.label == "获取方式" && it.summary.contains("80.0%") })
        assertTrue(brief.takeaways.any { it.label == "过度推断" })
        assertTrue(brief.actions.any { it.title.contains("对照视角") })
        assertTrue(brief.actions.any { it.title.contains("增加主动检索比例") })
        assertTrue(brief.actions.any { it.query == "2026 各行业 招聘 同比数据" })

        val pdf = ReportPdfDocument.from(report)
        assertTrue(pdf.sections.any { it.title == "核心发现" })
        assertTrue(pdf.sections.any { it.title == "情绪引导与过度推断" })
        assertTrue(pdf.sections.any { it.title == "信息覆盖盲区" })
        val rec = pdf.sections.single { it.title == "建议与核查" }
        assertTrue(rec.rows.isNotEmpty())
    }
}
