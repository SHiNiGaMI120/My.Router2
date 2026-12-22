package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.BlockedDevice
import com.example.data.model.ConnectedDevice
import com.example.data.model.NetworkStatus
import com.example.data.model.WifiBand
import com.example.data.network.LocalNetworkHelper
import com.example.ui.theme.DangerCoral
import com.example.ui.theme.DangerCoralContainer
import com.example.ui.theme.OrangeBright
import com.example.ui.theme.OrangePrimary
import com.example.ui.theme.SignalTeal
import com.example.ui.theme.SignalTealContainer
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.SuccessGreenContainer
import com.example.ui.theme.TechMonoStyle
import com.example.ui.theme.WarningAmber
import com.example.ui.viewmodel.FeedbackBanner
import com.example.ui.viewmodel.PendingConfirmAction

@Composable
fun LtrMonoText(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontSize: Int = 13,
    maxLines: Int = 1,
    modifier: Modifier = Modifier
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(
            text = text,
            style = TechMonoStyle.copy(fontSize = fontSize.sp),
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
        )
    }
}

@Composable
fun SignalArcHero(
    status: NetworkStatus,
    modifier: Modifier = Modifier,
    sizeDp: Dp = 156.dp
) {
    val targetFraction = if (status.isConnected && status.maxSignalBars > 0) {
        (status.signalBars.toFloat() / status.maxSignalBars.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
        label = "signal_arc_progress"
    )

    val arcAccent = when {
        !status.isConnected -> MaterialTheme.colorScheme.outline
        status.signalBars >= 4 -> SuccessGreen
        status.signalBars >= 2 -> OrangePrimary
        else -> DangerCoral
    }

    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val startGlow = if (status.isConnected) OrangePrimary else trackColor

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(sizeDp)
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokeWidth = 13.dp.toPx()
            val inset = strokeWidth / 2f + 4.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)

            // Soft radial ambient glow behind connected gauge
            if (status.isConnected) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(arcAccent.copy(alpha = 0.22f), Color.Transparent),
                        center = center,
                        radius = size.minDimension * 0.5f
                    )
                )
            }

            // Track arc (240° sweep)
            drawArc(
                color = trackColor,
                startAngle = 150f,
                sweepAngle = 240f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )

            // Active signal arc
            if (animatedFraction > 0.01f) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(startGlow, arcAccent, startGlow)
                    ),
                    startAngle = 150f,
                    sweepAngle = 240f * animatedFraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = if (status.isConnected) status.networkTypeLabel else "OFF",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp
                    ),
                    color = if (status.isConnected) OrangeBright else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (status.isConnected) {
                    "${status.signalBars} / ${status.maxSignalBars}"
                } else {
                    stringResource(R.string.status_disconnected)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            SignalBarsRow(
                bars = if (status.isConnected) status.signalBars else 0,
                maxBars = status.maxSignalBars,
                activeColor = arcAccent
            )
        }
    }
}

@Composable
fun SignalBarsRow(
    bars: Int,
    maxBars: Int = 5,
    activeColor: Color = OrangePrimary,
    modifier: Modifier = Modifier
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = modifier
        ) {
            for (i in 1..maxBars) {
                val barHeight = (6 + i * 3).dp
                val filled = i <= bars
                Box(
                    modifier = Modifier
                        .width(5.dp)
                        .height(barHeight)
                        .clip(RoundedCornerShape(3.dp))
                        .background(
                            if (filled) activeColor
                            else MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                )
            }
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(50),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }
}

@Composable
fun DeviceCard(
    device: ConnectedDevice,
    isBusy: Boolean,
    onBlockClick: () -> Unit,
    onUnblockClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val deviceIcon = when {
        device.isCurrentDevice -> Icons.Rounded.PhoneAndroid
        device.band == WifiBand.ETHERNET -> Icons.Rounded.SettingsEthernet
        device.displayName.lowercase().let { it.contains("pc") || it.contains("desktop") || it.contains("mac") || it.contains("laptop") } ->
            Icons.Rounded.Computer
        else -> Icons.Rounded.Devices
    }

    val bandContainerColor = when (device.band) {
        WifiBand.BAND_5_GHZ -> SignalTealContainer
        WifiBand.BAND_24_GHZ -> MaterialTheme.colorScheme.primaryContainer
        WifiBand.ETHERNET -> SuccessGreenContainer
        WifiBand.UNKNOWN -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val bandTextColor = when (device.band) {
        WifiBand.BAND_5_GHZ -> SignalTeal
        WifiBand.BAND_24_GHZ -> OrangeBright
        WifiBand.ETHERNET -> SuccessGreen
        WifiBand.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = if (device.isCurrentDevice) 1.5.dp else 1.dp,
            color = if (device.isCurrentDevice) OrangePrimary.copy(alpha = 0.7f)
            else if (device.isBlocked) DangerCoral.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("device_card_${device.macAddress.replace(":", "_")}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (device.isCurrentDevice) MaterialTheme.colorScheme.primaryContainer
                            else if (device.isBlocked) DangerCoralContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                ) {
                    Icon(
                        imageVector = deviceIcon,
                        contentDescription = null,
                        tint = if (device.isCurrentDevice) OrangePrimary
                        else if (device.isBlocked) DangerCoral
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = device.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (device.isCurrentDevice) {
                            StatusPill(
                                text = stringResource(R.string.badge_my_device),
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = OrangeBright,
                                icon = Icons.Rounded.Shield
                            )
                        }
                        if (device.isBlocked) {
                            StatusPill(
                                text = stringResource(R.string.badge_blocked),
                                containerColor = DangerCoralContainer,
                                contentColor = DangerCoral
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = device.band.labelAr,
                            containerColor = bandContainerColor,
                            contentColor = bandTextColor,
                            icon = if (device.band == WifiBand.ETHERNET) Icons.Rounded.SettingsEthernet else Icons.Rounded.Wifi
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = device.associatedTimeSeconds?.let {
                                    LocalNetworkHelper.formatDurationArabic(it)
                                } ?: stringResource(R.string.duration_unavailable),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Technical identifiers cleanly formatted in LTR monospace
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = stringResource(R.string.label_ip),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LtrMonoText(
                            text = device.ipAddress.ifBlank { "—" },
                            fontSize = 13
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = stringResource(R.string.label_mac),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LtrMonoText(
                            text = device.macAddress.ifBlank { "—" },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Per-device traffic consumption (real router values only, never fabricated)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DataUsage,
                            contentDescription = null,
                            tint = if (device.hasTrafficData) OrangeBright else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.label_device_traffic),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!device.hasTrafficData) {
                        Text(
                            text = stringResource(R.string.device_traffic_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val trafficSummary = buildList {
                            val total = device.totalTrafficBytes
                                ?: if (device.downloadBytes != null || device.uploadBytes != null) {
                                    (device.downloadBytes ?: 0L) + (device.uploadBytes ?: 0L)
                                } else null
                            total?.let { add(LocalNetworkHelper.formatBytes(it)) }
                            if (device.downloadBytes != null) {
                                add("↓ ${LocalNetworkHelper.formatBytes(device.downloadBytes)}")
                            }
                            if (device.uploadBytes != null) {
                                add("↑ ${LocalNetworkHelper.formatBytes(device.uploadBytes)}")
                            }
                            if (total == null && device.downloadBytes == null && device.uploadBytes == null) {
                                device.downloadRateBps?.let { add("↓ ${LocalNetworkHelper.formatRateBps(it)}") }
                                device.uploadRateBps?.let { add("↑ ${LocalNetworkHelper.formatRateBps(it)}") }
                            }
                        }.joinToString(" • ")
                        LtrMonoText(
                            text = trafficSummary,
                            color = OrangeBright,
                            fontSize = 11
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (device.isCurrentDevice) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = OrangeBright,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.my_device_protected_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = OrangeBright
                        )
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (device.isBlocked) {
                        Button(
                            onClick = onUnblockClick,
                            enabled = !isBusy && device.macAddress.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SuccessGreenContainer,
                                contentColor = SuccessGreen
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("unblock_device_button")
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    color = SuccessGreen,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_unblock))
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = onBlockClick,
                            enabled = !isBusy && device.macAddress.isNotBlank(),
                            border = BorderStroke(1.dp, DangerCoral.copy(alpha = 0.65f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = DangerCoralContainer.copy(alpha = 0.45f),
                                contentColor = DangerCoral
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("block_device_button")
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    color = DangerCoral,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(Icons.Rounded.Block, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_block))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BlockedDeviceCard(
    device: BlockedDevice,
    isBusy: Boolean,
    onUnblockClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, DangerCoral.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("blocked_device_card_${device.macAddress.replace(":", "_")}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(DangerCoralContainer)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = null,
                        tint = DangerCoral,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    LtrMonoText(
                        text = device.macAddress,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13
                    )
                }
            }

            if (device.appliedSsidIndices.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Router,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "مُطبق على SSID: ${device.appliedSsidIndices.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = onUnblockClick,
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SuccessGreenContainer,
                    contentColor = SuccessGreen
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("unblock_blacklist_button")
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        color = SuccessGreen,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_unblock))
                }
            }
        }
    }
}

@Composable
fun FlyboxFeedbackBanner(
    banner: FeedbackBanner?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = banner != null,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier
    ) {
        if (banner != null) {
            val container = if (banner.isError) DangerCoralContainer else SuccessGreenContainer
            val content = if (banner.isError) DangerCoral else SuccessGreen
            val icon = if (banner.isError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle

            Surface(
                color = container,
                contentColor = content,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, content.copy(alpha = 0.45f)),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("feedback_banner")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = banner.message,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "إغلاق التنبيه",
                            tint = content,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ConfirmActionDialog(
    action: PendingConfirmAction?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (action == null) return

    val title: String
    val message: String
    val confirmLabel: String
    val isDestructive: Boolean
    val icon: ImageVector

    when (action) {
        is PendingConfirmAction.BlockDevice -> {
            title = stringResource(R.string.dialog_block_title)
            message = "هل تريد حظر الجهاز «${action.device.displayName}» (${action.device.macAddress})؟\nسيتم الحفاظ على جميع الأجهزة المحظورة مسبقًا وتطبيق الحظر على 2.4GHz و5GHz معًا."
            confirmLabel = stringResource(R.string.action_confirm_block)
            isDestructive = true
            icon = Icons.Rounded.Block
        }
        is PendingConfirmAction.UnblockConnectedDevice -> {
            title = stringResource(R.string.dialog_unblock_title)
            message = "هل تريد فك الحظر عن «${action.device.displayName}» (${action.device.macAddress})؟"
            confirmLabel = stringResource(R.string.action_confirm_unblock)
            isDestructive = false
            icon = Icons.Rounded.LockOpen
        }
        is PendingConfirmAction.UnblockBlockedDevice -> {
            title = stringResource(R.string.dialog_unblock_title)
            message = "هل تريد فك الحظر عن «${action.device.displayName}» (${action.device.macAddress}) وإعادة السماح له بالاتصال بالواي فاي؟"
            confirmLabel = stringResource(R.string.action_confirm_unblock)
            isDestructive = false
            icon = Icons.Rounded.LockOpen
        }
        PendingConfirmAction.DeleteSavedCredentials -> {
            title = stringResource(R.string.dialog_delete_title)
            message = stringResource(R.string.dialog_delete_message)
            confirmLabel = stringResource(R.string.action_confirm_delete)
            isDestructive = true
            icon = Icons.Rounded.DeleteOutline
        }
        PendingConfirmAction.RebootRouter -> {
            title = stringResource(R.string.dialog_reboot_title)
            message = stringResource(R.string.dialog_reboot_message)
            confirmLabel = stringResource(R.string.action_confirm_reboot)
            isDestructive = true
            icon = Icons.Rounded.RestartAlt
        }
    }

    val accent = if (isDestructive) DangerCoral else SuccessGreen

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f))
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(26.dp)
                )
            }
        },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("dialog_confirm_button")
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("dialog_cancel_button")
            ) {
                Text(
                    stringResource(R.string.action_cancel),
                    color = WarningAmber
                )
            }
        }
    )
}

@Composable
fun DataPlanSettingsDialog(
    visible: Boolean,
    initialQuotaGb: Double?,
    initialRenewalDay: Int,
    errorMessage: String?,
    onSave: (quotaGbText: String, renewalDayText: String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    var quotaText by remember(visible, initialQuotaGb) {
        mutableStateOf(
            initialQuotaGb?.let {
                if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()
            }.orEmpty()
        )
    }
    var renewalDayText by remember(visible, initialRenewalDay) {
        mutableStateOf(initialRenewalDay.coerceIn(1, 31).toString())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(OrangePrimary.copy(alpha = 0.16f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    tint = OrangePrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
        },
        title = {
            Text(
                text = stringResource(R.string.settings_quota_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = quotaText,
                    onValueChange = { quotaText = it },
                    label = { Text(stringResource(R.string.label_quota_gb)) },
                    placeholder = { Text(stringResource(R.string.hint_quota_gb)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OrangePrimary,
                        focusedLabelColor = OrangeBright,
                        cursorColor = OrangePrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("quota_gb_input")
                )
                OutlinedTextField(
                    value = renewalDayText,
                    onValueChange = { renewalDayText = it.filter { ch -> ch.isDigit() }.take(2) },
                    label = { Text(stringResource(R.string.label_renewal_day)) },
                    placeholder = { Text(stringResource(R.string.hint_renewal_day)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OrangePrimary,
                        focusedLabelColor = OrangeBright,
                        cursorColor = OrangePrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("renewal_day_input")
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = DangerCoral
                    )
                }
                if (initialQuotaGb != null) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clear_plan_button")
                    ) {
                        Text(
                            text = stringResource(R.string.action_clear_plan),
                            color = DangerCoral
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(quotaText, renewalDayText) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = OrangePrimary,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("save_plan_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cancel_plan_button")
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = WarningAmber
                )
            }
        }
    )
}
