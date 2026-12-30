package com.mooddsu.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mooddsu.app.core.DeviceInfo
import com.mooddsu.app.core.PrivilegeMode
import com.mooddsu.app.ui.theme.DangerRed
import com.mooddsu.app.ui.theme.ReserveAmber
import com.mooddsu.app.ui.theme.StatusGreen

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceCompatibilityBanner(
    deviceInfo: DeviceInfo,
    privilegeMode: PrivilegeMode,
    modifier: Modifier = Modifier,
) {
    val (accent, containerBg, statusText, statusIcon) = when {
        !deviceInfo.isDsuSupported -> BannerStyle(
            accent = DangerRed,
            container = DangerRed.copy(alpha = 0.14f),
            label = "DSU Not Supported",
            icon = Icons.Outlined.ErrorOutline,
        )
        privilegeMode == PrivilegeMode.ROOT -> BannerStyle(
            accent = StatusGreen,
            container = StatusGreen.copy(alpha = 0.13f),
            label = "DSU Compatible",
            icon = Icons.Outlined.CheckCircle,
        )
        privilegeMode == PrivilegeMode.SHIZUKU -> BannerStyle(
            accent = ReserveAmber,
            container = ReserveAmber.copy(alpha = 0.14f),
            label = "Limited / Shizuku single-slot",
            icon = Icons.Outlined.WarningAmber,
        )
        else -> BannerStyle(
            accent = ReserveAmber,
            container = ReserveAmber.copy(alpha = 0.14f),
            label = "Needs Root or Shizuku",
            icon = Icons.Outlined.WarningAmber,
        )
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerBg),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Smartphone,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = deviceInfo.deviceName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InfoBadgeChip(label = deviceInfo.archPartitionTag)
                InfoBadgeChip(label = "Android ${deviceInfo.androidVersion}")
                if (deviceInfo.isTrebleEnabled) {
                    InfoBadgeChip(label = "Treble")
                }
                if (deviceInfo.vndkVersion != "unknown") {
                    InfoBadgeChip(label = "VNDK ${deviceInfo.vndkVersion}")
                }
                InfoBadgeChip(
                    label = if (deviceInfo.isDsuSupported) "DSU Ready" else "No DSU",
                    containerColor = accent.copy(alpha = 0.2f),
                    contentColor = accent,
                )
            }

            if (!deviceInfo.isDsuSupported && !deviceInfo.unsupportedReason.isNullOrBlank()) {
                Text(
                    text = deviceInfo.unsupportedReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = accent,
                )
            }
        }
    }
}

private data class BannerStyle(
    val accent: androidx.compose.ui.graphics.Color,
    val container: androidx.compose.ui.graphics.Color,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)
