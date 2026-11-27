package com.emerge.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.emerge.app.audioanalysis.EndpointPolicy
import com.emerge.app.audioanalysis.RemoteServiceProbe
import com.emerge.app.audioanalysis.ServiceProbeResult
import com.emerge.app.audioanalysis.TextServiceConfig
import com.emerge.app.monitoring.SecureChannelConfig
import com.emerge.app.monitoring.SecureChannelTelemetry
import com.emerge.app.monitoring.SecureSemanticClient
import com.emerge.app.monitoring.SecurityAttestationException
import kotlinx.coroutines.CancellationException

@Composable
internal fun ServiceConnectionTest(config: TextServiceConfig) {
    val context = LocalContext.current
    val security by SecureChannelTelemetry.state.collectAsState()
    val secure = SecureChannelConfig.applies(config)
    val telemetryCurrent = security.serviceIdentity == SecureChannelConfig.identity(config)
    var attempt by remember(config.endpoint, config.token) { mutableIntStateOf(0) }
    var result by remember(config.endpoint, config.token) { mutableStateOf<ServiceProbeResult?>(null) }
    val testing = attempt > 0 && result == null
    // Leaving settings or changing credentials cancels the request and discards its result.
    LaunchedEffect(config.endpoint, config.token, attempt) {
        if (attempt > 0) result = connectionTestEndpointError(config.endpoint)?.let { ServiceProbeResult(it) }
            ?: if (secure) try {
                SecureSemanticClient(context).probe(config)
                ServiceProbeResult("连接与验签通过")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                ServiceProbeResult(if (error is SecurityAttestationException) error.message.orEmpty() else "安全服务连接失败")
            } else RemoteServiceProbe.check(config, allowLocalHttp = false)
    }
    PojianTextButton(enabled = !testing, modifier = Modifier.testTag("service-connection-test"), onClick = {
        result = null
        attempt++
    }) { Text(if (testing) "测试中…" else "连接测试") }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("secure-channel-status"),
        shape = DesignTokens.InnerShape,
        color = Color(0xFFFAFAFA),
        border = BorderStroke(1.dp, DesignTokens.Border)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ConnectionStatus("信道协议", if (secure) "X25519 + AES-256-GCM" else "HTTPS", monospace = true)
            if (secure) {
                HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
                ConnectionStatus(
                    "程序度量",
                    security.measurement.takeIf { telemetryCurrent }.orEmpty().take(16).ifEmpty { "尚未验签" },
                    monospace = security.measurement.isNotEmpty() && telemetryCurrent
                )
                HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
                ConnectionBadgeStatus(
                    "验签状态",
                    if (telemetryCurrent && security.verified) "已通过白名单验签" else "未通过",
                    positive = telemetryCurrent && security.verified
                )
                HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
                ConnectionStatus(
                    "状态链",
                    if (telemetryCurrent) "v${security.version} ${security.stateHash.take(12)}" else "尚未同步",
                    monospace = telemetryCurrent
                )
            }
            HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.6f))
            ConnectionStatus("端侧脱敏", "${security.piiCount} 项", monospace = true)
            security.blocked?.takeIf { telemetryCurrent }?.let { message ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFFEF2F2),
                    border = BorderStroke(1.dp, Color(0xFFFECACA)),
                    modifier = Modifier.fillMaxWidth().testTag("security-blocked-banner")
                ) {
                    Text(
                        text = message,
                        color = Color(0xFF991B1B),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Assertive },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
    result?.let { response ->
        val isOk = response.capabilities != null || (secure && telemetryCurrent && security.verified)
        Surface(
            modifier = Modifier.fillMaxWidth().testTag("service-connection-result")
                .semantics { liveRegion = LiveRegionMode.Polite },
            shape = DesignTokens.InnerShape,
            color = if (isOk) Color(0xFFF0FDF4) else Color(0xFFFEF2F2),
            border = BorderStroke(1.dp, if (isOk) Color(0xFFBBF7D0) else Color(0xFFFECACA))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = response.message,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (isOk) Color(0xFF047857) else Color(0xFF991B1B)
                )
                response.capabilities?.let { capabilities ->
                    HorizontalDivider(color = Color(0xFFBBF7D0))
                    ConnectionBadgeStatus("监测接口", if (capabilities.monitor) "支持" else "不支持", positive = capabilities.monitor)
                    ConnectionBadgeStatus("文字模型", if (capabilities.text) "已配置" else "未配置", positive = capabilities.text)
                    ConnectionBadgeStatus("画面模型", if (capabilities.vision) "已配置" else "未配置", positive = capabilities.vision)
                    ConnectionBadgeStatus("事实检索", if (capabilities.retrieval) "已配置" else "未配置", positive = capabilities.retrieval)
                }
            }
        }
    }
}

/** This user-facing connection check only accepts HTTPS, including in debug builds. */
internal fun connectionTestEndpointError(endpoint: String): String? {
    val scheme = runCatching { java.net.URI(endpoint.trim()).scheme }.getOrNull()
    if (!scheme.equals("https", ignoreCase = true)) return "仅支持 HTTPS"
    return runCatching { EndpointPolicy.validate(endpoint, allowLocalHttp = false) }
        .exceptionOrNull()?.let { "服务地址格式不正确" }
}

@Composable
private fun ConnectionStatus(label: String, value: String, monospace: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = Muted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.Medium,
            color = Ink
        )
    }
}

@Composable
private fun ConnectionBadgeStatus(label: String, value: String, positive: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = Muted
        )
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (positive) DesignTokens.Emerald.copy(alpha = 0.12f) else DesignTokens.Border.copy(alpha = 0.5f),
            contentColor = if (positive) Color(0xFF047857) else Muted
        ) {
            Text(
                text = value,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
