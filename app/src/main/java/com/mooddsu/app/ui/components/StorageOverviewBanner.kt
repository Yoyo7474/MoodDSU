package com.mooddsu.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mooddsu.app.core.SpaceGuard
import com.mooddsu.app.core.StorageSnapshot
import com.mooddsu.app.data.model.formatBytes
import com.mooddsu.app.ui.theme.ReserveAmber

@Composable
fun StorageOverviewBanner(
    snapshot: StorageSnapshot,
    modifier: Modifier = Modifier,
) {
    val isWarning = snapshot.isBelowReserve
    val containerColor = if (isWarning) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val contentColor = if (isWarning) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isWarning) Icons.Outlined.WarningAmber else Icons.Outlined.Storage,
                        contentDescription = null,
                        tint = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "/data Free Space",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                    )
                }
                Text(
                    text = "${formatBytes(snapshot.availableBytes)} free",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(10.dp))

            val trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
            val usedColor = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            val reserveColor = ReserveAmber

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(trackColor),
            ) {
                val w = size.width
                val h = size.height
                val usedW = (w * snapshot.usedFraction).coerceIn(0f, w)
                val reserveW = (w * snapshot.reserveFractionFromEnd).coerceIn(0f, w)
                val reserveStartX = (w - reserveW).coerceIn(0f, w)

                // Reserve zone tint anchored at the right edge
                drawRoundRect(
                    color = reserveColor.copy(alpha = 0.28f),
                    topLeft = Offset(reserveStartX, 0f),
                    size = Size(reserveW, h),
                    cornerRadius = CornerRadius(6f, 6f),
                )

                // Used space bar
                drawRoundRect(
                    color = usedColor,
                    topLeft = Offset(0f, 0f),
                    size = Size(usedW, h),
                    cornerRadius = CornerRadius(6f, 6f),
                )

                // Crisp 15 GB safety reserve marker line
                drawRect(
                    color = reserveColor,
                    topLeft = Offset(reserveStartX - 2f, 0f),
                    size = Size(4f, h),
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Safe headroom: ${formatBytes(snapshot.safeHeadroomBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.82f),
                )
                Text(
                    text = "${SpaceGuard.MIN_HOST_RESERVE_GB} GB host reserve",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (isWarning) MaterialTheme.colorScheme.error else ReserveAmber,
                )
            }
        }
    }
}

@Composable
fun InfoBadgeChip(
    label: String,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = contentColor,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
