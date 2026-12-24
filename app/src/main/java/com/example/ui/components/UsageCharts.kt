package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.data.model.UsageHistoryPoint
import com.example.data.network.LocalNetworkHelper
import com.example.ui.theme.OrangeBright
import com.example.ui.theme.OrangePrimary
import com.example.ui.theme.SignalTeal

@Composable
fun UsageHistoryChart(
    points: List<UsageHistoryPoint>,
    modifier: Modifier = Modifier
) {
    if (points.size < 2) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .fillMaxWidth()
                .height(110.dp)
                .padding(8.dp)
        ) {
            Text(
                text = "سيظهر الرسم البياني بعد تسجيل نقطتين على الأقل من عدّاد الراوتر الشهري.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val minBytes = points.minOf { it.monthTotalBytes }.toDouble()
    val maxBytes = points.maxOf { it.monthTotalBytes }.toDouble()
    val span = (maxBytes - minBytes).coerceAtLeast(1.0)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
        ) {
            Text(
                text = "أقل: ${LocalNetworkHelper.formatBytes(minBytes.toLong())}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "أعلى: ${LocalNetworkHelper.formatBytes(maxBytes.toLong())}",
                style = MaterialTheme.typography.labelSmall,
                color = OrangeBright
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(130.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val pad = 10f
                val usableW = (w - pad * 2).coerceAtLeast(1f)
                val usableH = (h - pad * 2).coerceAtLeast(1f)

                for (i in 0..2) {
                    val y = pad + (usableH * i / 2f)
                    drawLine(
                        color = gridColor,
                        start = Offset(pad, y),
                        end = Offset(w - pad, y),
                        strokeWidth = 1f
                    )
                }

                val coords = points.mapIndexed { idx, pt ->
                    val x = pad + (idx.toFloat() / (points.size - 1).coerceAtLeast(1)) * usableW
                    val norm = ((pt.monthTotalBytes.toDouble() - minBytes) / span).toFloat()
                    val y = pad + (1f - norm) * usableH
                    Offset(x, y)
                }

                val fillPath = Path().apply {
                    moveTo(coords.first().x, h - pad)
                    coords.forEach { lineTo(it.x, it.y) }
                    lineTo(coords.last().x, h - pad)
                    close()
                }
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        listOf(OrangePrimary.copy(alpha = 0.35f), Color.Transparent)
                    )
                )

                val linePath = Path().apply {
                    moveTo(coords.first().x, coords.first().y)
                    coords.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(
                    path = linePath,
                    color = OrangeBright,
                    style = Stroke(width = 4f, cap = StrokeCap.Round)
                )

                coords.forEachIndexed { idx, c ->
                    drawCircle(
                        color = if (idx == coords.lastIndex) SignalTeal else OrangeBright,
                        radius = if (idx == coords.lastIndex) 7f else 4f,
                        center = c
                    )
                }
            }
        }
    }
}
