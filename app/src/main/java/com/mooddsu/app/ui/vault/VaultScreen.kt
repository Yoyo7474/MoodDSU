package com.mooddsu.app.ui.vault

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mooddsu.app.core.DsuStatus
import com.mooddsu.app.core.OperationProgress
import com.mooddsu.app.core.PrivilegeMode
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.data.model.ProfileStatus
import com.mooddsu.app.ui.components.DeviceCompatibilityBanner
import com.mooddsu.app.ui.components.InfoBadgeChip
import com.mooddsu.app.ui.components.StorageOverviewBanner
import com.mooddsu.app.ui.theme.DangerRed
import com.mooddsu.app.ui.theme.ReserveAmber
import com.mooddsu.app.ui.theme.StatusGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    onOpenStore: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    // Refresh gsi_tool status every time the user returns to the app.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshAll()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("My OSes", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = "Vault • ${state.deviceInfo.deviceName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshAll() }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh status")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = viewModel::refreshAll,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    DeviceCompatibilityBanner(
                        deviceInfo = state.deviceInfo,
                        privilegeMode = state.privilegeState.mode,
                    )
                }

                item {
                    StorageOverviewBanner(snapshot = state.storageSnapshot)
                }

                if (state.privilegeState.mode == PrivilegeMode.NONE) {
                    item {
                        NoPrivilegeOnboardingCard(
                            shizukuAvailable = state.privilegeState.shizukuAvailable,
                            onAuthorizeShizuku = viewModel::requestShizuku,
                            onOpenOrInstallShizuku = {
                                val launchIntent = context.packageManager
                                    .getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                val target = launchIntent ?: Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/RikkaApps/Shizuku/releases/latest"),
                                )
                                runCatching { context.startActivity(target) }
                            },
                        )
                    }
                }

                item {
                    PrivilegeAndSlotCard(
                        state = state,
                        onRequestShizuku = viewModel::requestShizuku,
                        onResumeAndReboot = viewModel::resumeAndReboot,
                        onDisable = viewModel::disableDsu,
                        onRequestDiscard = viewModel::requestDiscardDsu,
                        onToggleSticky = viewModel::requestStickyToggle,
                    )
                }

                if (state.profiles.isEmpty()) {
                    item {
                        EmptyVaultCard(onOpenStore = onOpenStore)
                    }
                } else {
                    items(state.profiles, key = { it.id }) { profile ->
                        val liveProgress = state.activeProgress.takeIf {
                            it.isActive && it.profileId == profile.id
                        }
                        val isThisInstalledDsu = state.dsuStatus.hasInstalledDsu &&
                            (profile.status == ProfileStatus.ACTIVE || profile.id == state.activeDsuProfileId)
                        ProfileCard(
                            profile = profile,
                            liveProgress = liveProgress,
                            hasAnyInstalledDsu = state.dsuStatus.hasInstalledDsu,
                            isThisInstalledDsu = isThisInstalledDsu,
                            dsuStatus = state.dsuStatus,
                            onCardTap = { viewModel.onProfileCardTapped(profile) },
                            onResumeAndReboot = viewModel::resumeAndReboot,
                            onInstallFresh = { viewModel.requestInstallFresh(profile) },
                            onDiscardDsu = viewModel::requestDiscardDsu,
                            onCompress = { viewModel.requestCompress(profile) },
                            onDecompress = { viewModel.requestDecompress(profile) },
                            onDeleteVaultCopy = { viewModel.requestDeleteVaultProfile(profile) },
                        )
                    }
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            modifier = Modifier
                                .size(15.dp)
                                .padding(top = 2.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Vault: ${state.activeVaultPath}. MoodDSU never writes to /metadata, /system, /vendor, /boot, or /super.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    // Dialog 1: Sticky boot mode warning
    if (state.stickyDialogPending) {
        AlertDialog(
            onDismissRequest = viewModel::dismissStickyDialog,
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = ReserveAmber) },
            title = { Text("Enable Sticky Boot Mode?") },
            text = {
                Text(
                    "Sticky mode runs `gsi_tool enable` (without -s), meaning the guest OS stays active across reboots until you disable it.\n\n" +
                        "How to return to your host OS:\n" +
                        "• Run `gsi_tool disable` via Shizuku, ADB (`adb shell gsi_tool disable`), or Root shell\n" +
                        "• Or tap Discard in the Android DSU system notification\n\n" +
                        "Keep this OFF for safe one-shot boot (`gsi_tool enable -s`).",
                )
            },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmStickyMode,
                    colors = ButtonDefaults.buttonColors(containerColor = ReserveAmber),
                ) {
                    Text("Enable Sticky")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissStickyDialog) {
                    Text("Keep One-Shot")
                }
            },
        )
    }

    // Dialog 2: Install Fresh (Wipes Old) / Switch warning — hard safety lock
    state.installConfirmProfile?.let { profile ->
        val willWipe = state.installConfirmWillWipeExisting || state.dsuStatus.hasInstalledDsu
        val sticky = state.settings.stickyModeEnabled
        val existingName = state.activeDsuProfileName?.takeIf { it.isNotBlank() }
        val isSwitchingOther = willWipe && profile.id != state.activeDsuProfileId && !state.privilegeState.supportsMultiSlotStashing

        AlertDialog(
            onDismissRequest = viewModel::dismissInstallDialog,
            icon = {
                Icon(
                    if (willWipe) Icons.Outlined.WarningAmber else Icons.Outlined.Layers,
                    contentDescription = null,
                    tint = if (willWipe) ReserveAmber else MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    when {
                        isSwitchingOther -> "Switch & Wipe Existing Guest OS?"
                        willWipe -> "Install Fresh (Wipes Old)?"
                        else -> "Install ${profile.name} to DSU?"
                    },
                )
            },
            text = {
                val bootModeText = if (sticky) {
                    "STICKY mode (`gsi_tool enable`)."
                } else {
                    "ONE-SHOT mode (`gsi_tool enable -s`). Next reboot returns to your host OS."
                }
                val message = if (willWipe) {
                    val ownerLine = if (existingName != null && isSwitchingOther) {
                        "Currently installed guest OS: $existingName (single-slot Shizuku mode).\n\n"
                    } else {
                        ""
                    }
                    ownerLine +
                        "This will permanently delete your existing guest OS and all apps/data inside it, " +
                        "then install a brand-new ${profile.userdataSizeGb} GB system. Continue?\n\n" +
                        "Boot mode: $bootModeText"
                } else {
                    "Target userdata: ${profile.userdataSizeGb} GB sparse.\nBoot mode: $bootModeText"
                }
                Text(message)
            },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmInstallFresh,
                    colors = if (willWipe) {
                        ButtonDefaults.buttonColors(containerColor = DangerRed, contentColor = Color.White)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                ) {
                    Text(if (willWipe) "Wipe & Install Fresh" else "Install")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissInstallDialog) {
                    Text("Cancel")
                }
            },
        )
    }

    // Dialog 3: Delete / Discard active DSU slot (`gsi_tool wipe`)
    if (state.showDiscardDsuDialog) {
        val existingName = state.activeDsuProfileName?.let { " ($it)" }.orEmpty()
        AlertDialog(
            onDismissRequest = viewModel::dismissDiscardDsuDialog,
            icon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null, tint = DangerRed) },
            title = { Text("Delete / Discard DSU Slot?") },
            text = {
                Text(
                    "This runs `gsi_tool wipe` to permanently delete your installed guest OS$existingName and all apps/data inside it, freeing up storage on /data.\n\n" +
                        "Your downloaded Vault backup files (.img.xz / .img.gz) remain untouched.",
                )
            },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmDiscardDsu,
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed, contentColor = Color.White),
                ) {
                    Text("Delete DSU")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDiscardDsuDialog) {
                    Text("Cancel")
                }
            },
        )
    }

    // Dialog 4: Delete downloaded Vault backup copy
    state.deleteConfirmProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteVaultDialog,
            title = { Text("Delete ${profile.name} from Vault?") },
            text = {
                Text(
                    "This removes the downloaded Vault files for ${profile.name} from MoodDSU storage. " +
                        "It does not wipe the active DSU slot in gsid (use 'Delete / Discard DSU' for that).",
                )
            },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmDeleteVaultProfile,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Delete Vault Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDeleteVaultDialog) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun PrivilegeAndSlotCard(
    state: VaultUiState,
    onRequestShizuku: () -> Unit,
    onResumeAndReboot: () -> Unit,
    onDisable: () -> Unit,
    onRequestDiscard: () -> Unit,
    onToggleSticky: (Boolean) -> Unit,
) {
    val dsuLabel = when (state.dsuStatus) {
        DsuStatus.NO_DSU -> "No DSU"
        DsuStatus.INSTALLED_PAUSED -> "Installed • Paused"
        DsuStatus.ENABLED_ONESHOT -> "Armed • One-Shot (-s)"
        DsuStatus.ENABLED_STICKY -> "Armed • Sticky"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Security,
                        contentDescription = null,
                        tint = when (state.privilegeState.mode) {
                            PrivilegeMode.ROOT -> StatusGreen
                            PrivilegeMode.SHIZUKU -> MaterialTheme.colorScheme.primary
                            PrivilegeMode.NONE -> ReserveAmber
                        },
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = state.privilegeState.label,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                InfoBadgeChip(
                    label = dsuLabel,
                    containerColor = when (state.dsuStatus) {
                        DsuStatus.ENABLED_STICKY -> ReserveAmber.copy(alpha = 0.2f)
                        DsuStatus.ENABLED_ONESHOT, DsuStatus.INSTALLED_PAUSED -> StatusGreen.copy(alpha = 0.2f)
                        DsuStatus.NO_DSU -> MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = when (state.dsuStatus) {
                        DsuStatus.ENABLED_STICKY -> ReserveAmber
                        DsuStatus.ENABLED_ONESHOT, DsuStatus.INSTALLED_PAUSED -> StatusGreen
                        DsuStatus.NO_DSU -> MaterialTheme.colorScheme.onSecondaryContainer
                    },
                )
            }

            if (state.dsuStatus.hasInstalledDsu) {
                val activeLabel = state.activeDsuProfileName?.let { "Saved guest OS: $it" }
                    ?: "Saved DSU guest OS detected (ready to boot)"
                Text(
                    text = activeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = StatusGreen,
                )
            }

            if (state.rawStatusOutput.isNotBlank()) {
                Text(
                    text = "gsi_tool status: ${state.rawStatusOutput.replace("\n", " | ").take(120)}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (state.privilegeState.mode == PrivilegeMode.SHIZUKU) {
                Text(
                    text = if (state.dsuStatus.hasInstalledDsu) {
                        "Safety lock active: one-tap overwrite is disabled. Use 'Resume & Reboot' to keep your guest OS safely."
                    } else {
                        "Shizuku single-slot mode: ready to install a guest OS."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (state.privilegeState.mode == PrivilegeMode.NONE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (state.privilegeState.shizukuAvailable) {
                            "Shizuku detected — grant permission to manage DSU."
                        } else {
                            "Grant Root (KernelSU/Magisk/APatch) or start Shizuku."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.privilegeState.shizukuAvailable) {
                        Spacer(Modifier.width(8.dp))
                        FilledTonalButton(onClick = onRequestShizuku) {
                            Text("Authorize")
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sticky boot mode",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (state.settings.stickyModeEnabled) {
                            "ON: runs `gsi_tool enable` (persists across reboots)"
                        } else {
                            "OFF (safe): runs `gsi_tool enable -s` (one-shot)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.settings.stickyModeEnabled,
                    onCheckedChange = onToggleSticky,
                )
            }

            if (state.dsuStatus.hasInstalledDsu) {
                Button(
                    onClick = onResumeAndReboot,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StatusGreen,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.PowerSettingsNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Resume & Reboot")
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.dsuStatus.isEnabled) {
                        OutlinedButton(onClick = onDisable, modifier = Modifier.weight(1f)) {
                            Text("Pause / Disable")
                        }
                    }
                    OutlinedButton(
                        onClick = onRequestDiscard,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerRed),
                        border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.DeleteForever, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Discard DSU")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
    profile: DsuProfile,
    liveProgress: OperationProgress?,
    hasAnyInstalledDsu: Boolean,
    isThisInstalledDsu: Boolean,
    dsuStatus: DsuStatus,
    onCardTap: () -> Unit,
    onResumeAndReboot: () -> Unit,
    onInstallFresh: () -> Unit,
    onDiscardDsu: () -> Unit,
    onCompress: () -> Unit,
    onDecompress: () -> Unit,
    onDeleteVaultCopy: () -> Unit,
) {
    val isBusy = liveProgress != null ||
        profile.status == ProfileStatus.DOWNLOADING ||
        profile.status == ProfileStatus.EXTRACTING ||
        profile.status == ProfileStatus.INSTALLING ||
        profile.status == ProfileStatus.COMPRESSING ||
        profile.status == ProfileStatus.DECOMPRESSING

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isBusy) { onCardTap() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isThisInstalledDsu) 4.dp else 2.dp),
        border = if (isThisInstalledDsu) BorderStroke(1.5.dp, StatusGreen.copy(alpha = 0.7f)) else null,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (isThisInstalledDsu) StatusGreen.copy(alpha = 0.2f)
                            else MaterialTheme.colorScheme.primaryContainer,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = profile.name.take(2).uppercase(),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isThisInstalledDsu) StatusGreen else MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = profile.sourceRepo,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusChip(
                    status = profile.status,
                    isThisInstalledDsu = isThisInstalledDsu,
                    dsuStatus = dsuStatus,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InfoBadgeChip(label = profile.androidVersion)
                InfoBadgeChip(label = profile.variant)
                InfoBadgeChip(label = profile.filesystem)
                InfoBadgeChip(
                    label = profile.displaySizeSummary,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (isBusy) {
                val pct = (liveProgress?.progressPercent ?: profile.downloadProgress).coerceIn(0, 100)
                val stageText = liveProgress?.displayLabel
                    ?: "${profile.status.name.lowercase().replaceFirstChar { it.uppercase() }} $pct%"
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stageText,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "$pct%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { pct / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                }
            }

            profile.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // Button 1 (Primary, Green): "Resume & Reboot" — ONLY when a DSU is already installed on this slot
            if (isThisInstalledDsu) {
                Button(
                    onClick = onResumeAndReboot,
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StatusGreen,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Resume & Reboot")
                }

                // Button 2 (Outlined Warning) + Button 3 (Small Red Destructive)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onInstallFresh,
                        enabled = !isBusy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ReserveAmber),
                        border = BorderStroke(1.dp, ReserveAmber.copy(alpha = 0.7f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Install Fresh (Wipes Old)",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    OutlinedButton(
                        onClick = onDiscardDsu,
                        enabled = !isBusy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerRed),
                        border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.7f)),
                    ) {
                        Icon(Icons.Outlined.DeleteForever, contentDescription = "Delete / Discard DSU", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Discard")
                    }
                }
            } else {
                // Non-active card: hard safety lock behind "Install Fresh (Wipes Old)" when any DSU exists.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasAnyInstalledDsu) {
                        OutlinedButton(
                            onClick = onInstallFresh,
                            enabled = !isBusy,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = ReserveAmber),
                            border = BorderStroke(1.dp, ReserveAmber.copy(alpha = 0.7f)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.WarningAmber, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Install Fresh (Wipes Old)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Button(
                            onClick = onInstallFresh,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "Install to DSU",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    IconButton(
                        onClick = onDeleteVaultCopy,
                        enabled = !isBusy,
                    ) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "Delete vault copy",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Cold-storage compression controls (never shown on the active installed DSU slot)
            if (!isThisInstalledDsu && (profile.status == ProfileStatus.READY || profile.status == ProfileStatus.COMPRESSED || profile.status == ProfileStatus.ERROR)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (profile.status == ProfileStatus.COMPRESSED) {
                        FilledTonalButton(onClick = onDecompress, enabled = !isBusy) {
                            Icon(Icons.Outlined.Unarchive, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Decompress")
                        }
                    } else {
                        FilledTonalButton(onClick = onCompress, enabled = !isBusy) {
                            Icon(Icons.Outlined.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Compress Now")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(
    status: ProfileStatus,
    isThisInstalledDsu: Boolean,
    dsuStatus: DsuStatus,
) {
    val (label, bg, fg) = when {
        isThisInstalledDsu && dsuStatus == DsuStatus.ENABLED_STICKY ->
            Triple("Armed • Sticky", ReserveAmber.copy(alpha = 0.2f), ReserveAmber)
        isThisInstalledDsu && dsuStatus == DsuStatus.ENABLED_ONESHOT ->
            Triple("Armed • One-Shot", StatusGreen.copy(alpha = 0.2f), StatusGreen)
        isThisInstalledDsu ->
            Triple("Installed • Paused", StatusGreen.copy(alpha = 0.2f), StatusGreen)
        status == ProfileStatus.COMPRESSED ->
            Triple("Compressed", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        status == ProfileStatus.READY ->
            Triple("Ready", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        status == ProfileStatus.DOWNLOADING ->
            Triple("Downloading", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        status == ProfileStatus.EXTRACTING ->
            Triple("Extracting", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        status == ProfileStatus.INSTALLING ->
            Triple("Installing", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        status == ProfileStatus.COMPRESSING ->
            Triple("Compressing", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        status == ProfileStatus.DECOMPRESSING ->
            Triple("Decompressing", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        status == ProfileStatus.ERROR ->
            Triple("Error", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        else ->
            Triple("Ready", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    }
    InfoBadgeChip(label = label, containerColor = bg, contentColor = fg)
}

@Composable
private fun NoPrivilegeOnboardingCard(
    shizukuAvailable: Boolean,
    onAuthorizeShizuku: () -> Unit,
    onOpenOrInstallShizuku: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Set up Shizuku or Root to manage DSU",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "• No root? Install and start Shizuku (wireless debugging) for single-slot DSU management.\n" +
                    "• Rooted? Grant KernelSU, Magisk, or APatch access for direct gsid installs and multi-slot stashing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shizukuAvailable) {
                    Button(onClick = onAuthorizeShizuku, modifier = Modifier.weight(1f)) {
                        Text("Authorize Shizuku")
                    }
                } else {
                    Button(onClick = onOpenOrInstallShizuku, modifier = Modifier.weight(1f)) {
                        Text("Open / Install Shizuku")
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyVaultCard(onOpenStore: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Outlined.Layers,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text("No guest OS profiles yet", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Browse the GSI Store to download a compatible arm64-ab image, or import a local .img / .img.xz from Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenStore) {
                Text("Browse GSI Store")
            }
        }
    }
}
