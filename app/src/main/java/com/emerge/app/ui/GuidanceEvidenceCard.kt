package com.emerge.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.emerge.app.analysis.SemanticGuidance

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuidanceEvidenceCard(guidance: SemanticGuidance) {
    if (!guidance.isOverExtrapolation || !guidance.spanVerified) return
    val tags = listOf(guidance.scopeExtrapolation, guidance.certaintyUpgrade, guidance.emotionAmplification)
        .filter(String::isNotBlank)
        .distinct()
    Column(Modifier.fillMaxWidth().testTag("guidance-evidence"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color(0xFFFAFAFA),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, DesignTokens.Border)
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "原文引用事实",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Muted
                )
                Text(guidance.factSpan, style = MaterialTheme.typography.bodyMedium, color = Ink)
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color(0xFFFEF2F2),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFFFECACA))
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "过度推断结论",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = DesignTokens.Rose
                )
                Text(guidance.conclusionSpan, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF7F1D1D))
                if (tags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tags.forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, Color(0xFFFECACA))
                            ) {
                                Text(
                                    text = tag,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF991B1B)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
