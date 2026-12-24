package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FamilyRestroom
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.UsageHistoryPoint
import com.example.data.network.LocalNetworkHelper
import com.example.ui.components.LtrMonoText
import com.example.ui.components.SignalArcHero
import com.example.ui.components.StatusPill
import com.example.ui.components.UsageHistoryChart
import com.example.ui.theme.DangerCoral
import com.example.ui.theme.DangerCoralContainer
import com.example.ui.theme.OrangeBright
import com.example.ui.theme.OrangePrimary
import com.example.ui.theme.SignalTeal
import com.example.ui.theme.SignalTealContainer
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.SuccessGreenContainer
import com.example.ui.viewmodel.RouterUiState

@Composable
fun DashboardScreen(
    uiState: RouterUiState,
    onRefreshClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onLogoutClick: () -> Unit,
    onRebootClick: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenBlocked: () -> Unit,
    onOpenFeatures: () -> Unit = {},
    onOpenSettingsTab: () -> Unit = {},
    usageHistory: List<UsageHistoryPoint> = emptyList(),
    onCopyMacStructureClick: ((String) -> Unit) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val snapshot = uiState.snapshot
    val status = snapshot.status
    val traffic = snapshot.traffic
    val clipboardManager = LocalClipboardManager.current
    var showDiagnostics by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        // Header row
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dashboard_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (status.isConnected) SuccessGreen else DangerCoral)
                        )
                        LtrMonoText(
                            text = uiState.hostInput,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12
                        )
                        Text(
                            text = "• ${uiState.autoRefreshCountdownSec}ث",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefreshClick,
                        enabled = !uiState.isRefreshing,
                        modifier = Modifier.testTag("dashboard_refresh_button")
                    ) {
                        if (uiState.isRefreshing) {
                            CircularProgressIndicator(
                                color = OrangePrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.action_refresh),
                                tint = OrangePrimary
                            )
                        }
                    }
                    IconButton(
                        onClick = onSettingsClick,
                        modifier = Modifier.testTag("settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.action_settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onLogoutClick,
                        modifier = Modifier.testTag("logout_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = stringResource(R.string.action_logout),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // VPN warning banner
        if (uiState.isVpnActive) {
            item {
                Surface(
                    color = OrangePrimary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, OrangePrimary.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth().testTag("vpn_warning_banner")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = OrangeBright)
                        Text(
                            text = "تم رصد VPN مفعّل. يحاول التطبيق الربط المباشر بشبكة الواي فاي، وإذا فشل الاتصال بالراوتر فأوقف VPN مؤقتًا.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // Refresh error banner (non-fatal)
        if (!uiState.refreshError.isNullOrBlank()) {
            item {
                Surface(
                    color = DangerCoralContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, DangerCoral.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = DangerCoral)
                        Text(
                            text = uiState.refreshError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // Hero Signal & Network Card
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, OrangePrimary.copy(alpha = 0.28f)),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    OrangePrimary.copy(alpha = 0.14f),
                                    Color.Transparent
                                )
                            )
                        )
                        .padding(20.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.section_connection_status),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            StatusPill(
                                text = if (status.isConnected) stringResource(R.string.status_connected)
                                else stringResource(R.string.status_disconnected),
                                containerColor = if (status.isConnected) SuccessGreenContainer else DangerCoralContainer,
                                contentColor = if (status.isConnected) SuccessGreen else DangerCoral,
                                icon = Icons.Rounded.SignalCellularAlt
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        SignalArcHero(status = status, sizeDp = 168.dp)

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = status.operatorName,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!status.wanIp.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            LtrMonoText(
                                text = "WAN: ${status.wanIp}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12
                            )
                        }

                        // Radio signal details row (when available from /api/device/signal)
                        val metrics = buildList {
                            status.rsrp?.let { add("RSRP" to it) }
                            status.sinr?.let { add("SINR" to it) }
                            status.rsrq?.let { add("RSRQ" to it) }
                            status.band?.let { add("Band" to it) }
                        }
                        if (metrics.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                metrics.take(3).forEach { (label, value) ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp)
                                        ) {
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            LtrMonoText(
                                                text = value,
                                                color = OrangeBright,
                                                fontSize = 12
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Connected & Blocked summary tiles
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                QuickStatCard(
                    title = stringResource(R.string.label_connected_devices),
                    value = snapshot.connectedDevices.size.toString(),
                    actionLabel = stringResource(R.string.action_view_devices),
                    icon = Icons.Rounded.Devices,
                    accent = SignalTeal,
                    containerAccent = SignalTealContainer,
                    onClick = onOpenDevices,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("card_connected_devices_count")
                )
                QuickStatCard(
                    title = stringResource(R.string.label_blocked_devices),
                    value = snapshot.blockedDevices.size.toString(),
                    actionLabel = stringResource(R.string.action_view_blocked),
                    icon = Icons.Rounded.Block,
                    accent = DangerCoral,
                    containerAccent = DangerCoralContainer,
                    onClick = onOpenBlocked,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("card_blocked_devices_count")
                )
            }
        }

        // Quick jump buttons to Parental Controls / Settings & Features
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onOpenSettingsTab,
                    border = BorderStroke(1.dp, OrangePrimary.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FamilyRestroom, contentDescription = null, tint = OrangeBright, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("التحكم الأسري", color = OrangeBright)
                }
                OutlinedButton(
                    onClick = onOpenFeatures,
                    border = BorderStroke(1.dp, SignalTeal.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, tint = SignalTeal, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("المزايا والجدولة", color = SignalTeal)
                }
            }
        }

        // Current Session traffic card (from /api/monitoring/traffic-statistics)
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DataUsage,
                            contentDescription = null,
                            tint = OrangePrimary,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = stringResource(
                                if (traffic.hasSessionStats) R.string.section_traffic_session
                                else R.string.section_traffic
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    if (!traffic.hasSessionStats) {
                        Text(
                            text = stringResource(R.string.traffic_unavailable),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val sessionTotalBytes = traffic.currentDownloadBytes + traffic.currentUploadBytes
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TrafficMetricBox(
                                label = stringResource(R.string.label_download),
                                value = LocalNetworkHelper.formatBytes(traffic.currentDownloadBytes),
                                icon = Icons.Rounded.ArrowDownward,
                                tint = SignalTeal,
                                modifier = Modifier.weight(1f)
                            )
                            TrafficMetricBox(
                                label = stringResource(R.string.label_upload),
                                value = LocalNetworkHelper.formatBytes(traffic.currentUploadBytes),
                                icon = Icons.Rounded.ArrowUpward,
                                tint = OrangeBright,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Column {
                                    Text(
                                        text = stringResource(R.string.label_total),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrMonoText(
                                        text = LocalNetworkHelper.formatBytes(sessionTotalBytes),
                                        fontSize = 15
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = stringResource(R.string.label_session_time),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Schedule,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = LocalNetworkHelper.formatDurationArabic(traffic.currentConnectSeconds),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Monthly traffic card (from /api/monitoring/month-statistics)
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("card_monthly_traffic")
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DataUsage,
                            contentDescription = null,
                            tint = OrangeBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.section_traffic_monthly),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (!traffic.hasMonthlyStats) {
                        Text(
                            text = "تعذّر جلب الاستهلاك الشهري من الراوتر حاليًا (month-statistics). أُعيدت المحاولة بتوكن طازج — راجع ملاحظات التشخيص بالأسفل للتفاصيل.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val monthTotalBytes = traffic.monthDownloadBytes + traffic.monthUploadBytes
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TrafficMetricBox(
                                label = stringResource(R.string.label_download),
                                value = LocalNetworkHelper.formatBytes(traffic.monthDownloadBytes),
                                icon = Icons.Rounded.ArrowDownward,
                                tint = SignalTeal,
                                modifier = Modifier.weight(1f)
                            )
                            TrafficMetricBox(
                                label = stringResource(R.string.label_upload),
                                value = LocalNetworkHelper.formatBytes(traffic.monthUploadBytes),
                                icon = Icons.Rounded.ArrowUpward,
                                tint = OrangeBright,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Column {
                                    Text(
                                        text = stringResource(R.string.label_total),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrMonoText(
                                        text = LocalNetworkHelper.formatBytes(monthTotalBytes),
                                        fontSize = 15
                                    )
                                }
                                if (traffic.monthDurationSeconds > 0L) {
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = "مدة الشهر",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = LocalNetworkHelper.formatDurationArabic(traffic.monthDurationSeconds),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        if (usageHistory.size >= 2) {
                            Spacer(modifier = Modifier.height(10.dp))
                            UsageHistoryChart(points = usageHistory)
                        }
                    }
                }
            }
        }

        // Separate Cumulative Total card (since last router counter reset)
        if (traffic.hasCumulativeStats) {
            item {
                val cumulativeTotalBytes = traffic.totalDownloadBytes + traffic.totalUploadBytes
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DataUsage,
                                contentDescription = null,
                                tint = SignalTeal,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.section_traffic_cumulative),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TrafficMetricBox(
                                label = stringResource(R.string.label_download),
                                value = LocalNetworkHelper.formatBytes(traffic.totalDownloadBytes),
                                icon = Icons.Rounded.ArrowDownward,
                                tint = SignalTeal,
                                modifier = Modifier.weight(1f)
                            )
                            TrafficMetricBox(
                                label = stringResource(R.string.label_upload),
                                value = LocalNetworkHelper.formatBytes(traffic.totalUploadBytes),
                                icon = Icons.Rounded.ArrowUpward,
                                tint = OrangeBright,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.label_total),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LtrMonoText(
                                    text = LocalNetworkHelper.formatBytes(cumulativeTotalBytes),
                                    fontSize = 15
                                )
                            }
                        }
                    }
                }
            }
        }

        // Monthly Data Plan / Quota card
        item {
            val quotaSummary = remember(uiState.dataPlan, traffic) {
                LocalNetworkHelper.computeQuotaSummary(uiState.dataPlan, traffic)
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(18.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DataUsage,
                                contentDescription = null,
                                tint = OrangeBright,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.section_quota),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        TextButton(
                            onClick = onSettingsClick,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("configure_plan_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_configure_plan),
                                color = OrangeBright
                            )
                        }
                    }

                    if (quotaSummary == null) {
                        Text(
                            text = stringResource(R.string.quota_not_configured_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "${stringResource(R.string.label_cycle_range)}: ${quotaSummary.cycleStartLabel} → ${quotaSummary.nextRenewalLabel} • ${LocalNetworkHelper.formatBytes(quotaSummary.quotaBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!quotaSummary.hasCycleData) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.quota_cycle_unavailable_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OrangeBright,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        } else if (!quotaSummary.isCycleMatchedToRenewalDay) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.quota_router_month_note),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = OrangeBright
                                    )
                                    if (!quotaSummary.routerMonthStartLabel.isNullOrBlank()) {
                                        Text(
                                            text = "بداية شهر الراوتر: ${quotaSummary.routerMonthStartLabel}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    Text(
                                        text = stringResource(R.string.section_traffic_monthly),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrMonoText(
                                        text = LocalNetworkHelper.formatBytes(quotaSummary.consumedBytes),
                                        color = OrangeBright,
                                        fontSize = 13
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = stringResource(R.string.label_remaining),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = stringResource(R.string.duration_unavailable),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            val clampedProgress = (quotaSummary.usedPercent / 100.0).toFloat().coerceIn(0f, 1f)
                            val barColor = when {
                                quotaSummary.usedPercent >= 100.0 -> DangerCoral
                                quotaSummary.usedPercent >= 85.0 -> OrangeBright
                                else -> SignalTeal
                            }
                            LinearProgressIndicator(
                                progress = { clampedProgress },
                                color = barColor,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(5.dp))
                            )
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    Text(
                                        text = stringResource(R.string.label_consumed),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrMonoText(
                                        text = "${LocalNetworkHelper.formatBytes(quotaSummary.consumedBytes)} (${String.format(java.util.Locale.US, "%.1f%%", quotaSummary.usedPercent)})",
                                        color = barColor,
                                        fontSize = 13
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    val isOver = quotaSummary.overageBytes > 0L
                                    Text(
                                        text = stringResource(
                                            if (isOver) R.string.label_overage else R.string.label_remaining
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    LtrMonoText(
                                        text = LocalNetworkHelper.formatBytes(
                                            if (isOver) quotaSummary.overageBytes else quotaSummary.remainingBytes
                                        ),
                                        color = if (isOver) DangerCoral else SuccessGreen,
                                        fontSize = 13
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Reboot router control card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, DangerCoral.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(18.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(DangerCoralContainer)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = null,
                                tint = DangerCoral,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.action_reboot_router),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.reboot_card_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onRebootClick,
                        enabled = !uiState.isRebooting && !uiState.isPerformingAction,
                        border = BorderStroke(1.dp, DangerCoral.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = DangerCoralContainer.copy(alpha = 0.45f),
                            contentColor = DangerCoral
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("reboot_router_button")
                    ) {
                        if (uiState.isRebooting) {
                            CircularProgressIndicator(
                                color = DangerCoral,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_rebooting))
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_reboot_router))
                        }
                    }
                }
            }
        }

        // Expandable diagnostics (shows active endpoints & fallback notes transparently)
        item {
            val diag = snapshot.diagnostics
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDiagnostics = !showDiagnostics }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("diagnostics_toggle")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.diagnostics_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (showDiagnostics) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = showDiagnostics) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Spacer(modifier = Modifier.height(4.dp))
                            DiagnosticRow("المصادقة", diag.loginMode)
                            DiagnosticRow("الأجهزة", diag.hostInfoEndpoint, isMono = true)
                            DiagnosticRow("فلترة MAC", diag.macFilterEndpoint, isMono = true)
                            DiagnosticRow("الحالة", diag.statusEndpoint, isMono = true)
                            DiagnosticRow("الاستهلاك", diag.trafficEndpoint, isMono = true)
                            diag.localDeviceIp?.let {
                                DiagnosticRow("IP جهازي", it, isMono = true)
                            }
                            if (diag.notes.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                diag.notes.forEach { note ->
                                    Text(
                                        text = "• $note",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = OrangeBright
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    onCopyMacStructureClick { structure ->
                                        clipboardManager.setText(AnnotatedString(structure))
                                    }
                                },
                                enabled = !uiState.isLoadingMacStructure,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, OrangePrimary.copy(alpha = 0.55f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = OrangeBright
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("copy_mac_structure_button")
                            ) {
                                if (uiState.isLoadingMacStructure) {
                                    CircularProgressIndicator(
                                        color = OrangeBright,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.action_loading_mac_structure))
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.action_copy_mac_structure))
                                }
                            }
                            val structureText = uiState.macFilterStructureText
                            if (!structureText.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = structureText,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState())
                                                .padding(12.dp)
                                                .testTag("mac_structure_preview")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickStatCard(
    title: String,
    value: String,
    actionLabel: String,
    icon: ImageVector,
    accent: Color,
    containerAccent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(containerAccent)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = OrangeBright
            )
        }
    }
}

@Composable
private fun TrafficMetricBox(
    label: String,
    value: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            LtrMonoText(
                text = value,
                fontSize = 15,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
    isMono: Boolean = false
) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(8.dp))
        if (isMono) {
            LtrMonoText(
                text = value,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 11
            )
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
