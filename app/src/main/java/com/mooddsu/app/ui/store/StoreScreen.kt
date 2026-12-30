package com.mooddsu.app.ui.store

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mooddsu.app.core.ReleaseCompatibility
import com.mooddsu.app.data.model.GsiFilesystem
import com.mooddsu.app.data.model.GsiVariant
import com.mooddsu.app.data.model.StoreRelease
import com.mooddsu.app.data.model.formatBytes
import com.mooddsu.app.ui.components.DeviceCompatibilityBanner
import com.mooddsu.app.ui.components.InfoBadgeChip
import com.mooddsu.app.ui.theme.DangerRed
import com.mooddsu.app.ui.theme.ReserveAmber
import com.mooddsu.app.ui.theme.StatusGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(
    viewModel: StoreViewModel,
    onNavigateToVault: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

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
                        Text("GSI Store", style = MaterialTheme.typography.headlineMedium)
                        val apiLimitText = when {
                            state.rateLimitRemaining != null ->
                                "${state.filteredReleases.size} builds • API left: ${state.rateLimitRemaining}/${if (state.hasGithubPat) "5000" else "60"}"
                            else -> "${state.sources.size} sources • ${state.filteredReleases.size} builds"
                        }
                        Text(
                            text = apiLimitText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.showAddRepoDialog() }) {
                        Icon(Icons.Outlined.Add, contentDescription = "Add custom repo")
                    }
                    IconButton(
                        onClick = { viewModel.refreshStore(forceIgnoreEtag = false) },
                        enabled = !state.isRefreshing,
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh store")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.isRefreshing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = viewModel::onSearchQueryChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                placeholder = { Text("Search ROMs, repos, filenames…") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onSearchQueryChanged("") }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(
                        selected = state.matchMyDeviceOnly,
                        onClick = viewModel::toggleMatchMyDeviceOnly,
                        leadingIcon = if (state.matchMyDeviceOnly) {
                            { Icon(Icons.Outlined.CheckCircle, null, Modifier.size(16.dp)) }
                        } else null,
                        label = { Text("Filter: Matching My Device") },
                    )
                }
                item {
                    FilterChip(
                        selected = state.selectedVariant == GsiVariant.GAPPS,
                        onClick = { viewModel.toggleVariant(GsiVariant.GAPPS) },
                        label = { Text("GAPPS") },
                    )
                }
                item {
                    FilterChip(
                        selected = state.selectedVariant == GsiVariant.VANILLA,
                        onClick = { viewModel.toggleVariant(GsiVariant.VANILLA) },
                        label = { Text("Vanilla") },
                    )
                }
                item {
                    FilterChip(
                        selected = state.selectedVariant == GsiVariant.MICROG,
                        onClick = { viewModel.toggleVariant(GsiVariant.MICROG) },
                        label = { Text("MicroG") },
                    )
                }
                if (state.deviceInfo.androidMajorVersion > 0) {
                    item {
                        FilterChip(
                            selected = state.hostAndroidOnly,
                            onClick = viewModel::toggleHostAndroidOnly,
                            label = { Text("Android ${state.deviceInfo.androidMajorVersion}") },
                        )
                    }
                }
                item {
                    FilterChip(
                        selected = state.ext4Only,
                        onClick = viewModel::toggleExt4Only,
                        label = { Text("EXT4 only") },
                    )
                }
                item {
                    FilterChip(
                        selected = state.excludeVndkLite,
                        onClick = viewModel::toggleExcludeVndkLite,
                        label = { Text("No VNDK-Lite") },
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    DeviceCompatibilityBanner(
                        deviceInfo = state.deviceInfo,
                        privilegeMode = state.privilegeMode,
                    )
                }

                if (state.hitRateLimit && !state.hasGithubPat) {
                    item {
                        RateLimitBannerCard(onOpenSettings = onOpenSettings)
                    }
                }

                if (state.filteredReleases.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp, horizontal = 24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = if (state.isRefreshing) "Fetching GitHub releases…" else "No matching GSI assets",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = when {
                                    state.allReleases.isEmpty() ->
                                        "Tap Refresh to fetch releases using ETag conditional caching."
                                    state.matchMyDeviceOnly ->
                                        "No builds match ${state.deviceInfo.archPartitionTag} / Android ${state.deviceInfo.androidMajorVersion}+. Toggle off 'Filter: Matching My Device' to browse everything."
                                    else ->
                                        "Try clearing search or relaxing filter chips."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = { viewModel.refreshStore(forceIgnoreEtag = false) },
                                enabled = !state.isRefreshing,
                            ) {
                                Text("Refresh Releases")
                            }
                        }
                    }
                } else {
                    items(state.filteredReleases, key = { it.id }) { release ->
                        val compat = state.deviceInfo.compatibilityWith(release)
                        StoreReleaseCard(
                            release = release,
                            compatibility = compat,
                            onNotes = { viewModel.openReleaseNotes(release) },
                            onDownload = {
                                viewModel.requestDownload(release, onQueued = onNavigateToVault)
                            },
                        )
                    }
                }
            }
        }
    }

    state.selectedReleaseForNotes?.let { release ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = viewModel::closeReleaseNotes,
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = release.releaseTitle.ifBlank { release.tagName },
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = "${release.repo} • ${release.tagName} • ${formatBytes(release.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = release.assetName,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = release.changelog.ifBlank { "No release notes provided by maintainer." },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        viewModel.closeReleaseNotes()
                        viewModel.requestDownload(release, onQueued = onNavigateToVault)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download & Add to Vault")
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    state.incompatibleWarningRelease?.let { release ->
        AlertDialog(
            onDismissRequest = viewModel::dismissIncompatibleDialog,
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = ReserveAmber) },
            title = { Text("Incompatible GSI Warning") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${release.assetName} likely will not boot on ${state.deviceInfo.deviceName}:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    state.incompatibleWarningReasons.forEach { reason ->
                        Text(
                            text = "• $reason",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        text = "Your host OS will stay safe if booted with one-shot mode (`gsi_tool enable -s`), but you may waste storage/time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmIncompatibleDownload(onQueued = onNavigateToVault) },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed, contentColor = Color.White),
                ) {
                    Text("Download Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissIncompatibleDialog) {
                    Text("Cancel")
                }
            },
        )
    }

    if (state.showAddRepoDialog) {
        AddRepoDialog(
            onDismiss = viewModel::dismissAddRepoDialog,
            onAdd = viewModel::addCustomRepo,
        )
    }
}

@Composable
private fun RateLimitBannerCard(onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = ReserveAmber.copy(alpha = 0.14f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Key, contentDescription = null, tint = ReserveAmber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "GitHub rate limit reached (showing cached builds)",
                    style = MaterialTheme.typography.labelMedium,
                    color = ReserveAmber,
                )
            }
            Text(
                text = "GitHub allows 60 unauthenticated requests/hr. Add an optional free read-only Personal Access Token (PAT) in Settings for 5,000 requests/hr.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(onClick = onOpenSettings) {
                Text("Open Settings to Add PAT")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoreReleaseCard(
    release: StoreRelease,
    compatibility: ReleaseCompatibility,
    onNotes: () -> Unit,
    onDownload: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = release.releaseTitle.ifBlank { release.tagName },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${release.repo} • ${release.tagName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatBytes(release.sizeBytes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (compatibility.matchesArchAndPartition) {
                    InfoBadgeChip(
                        label = "Compatible",
                        containerColor = StatusGreen.copy(alpha = 0.18f),
                        contentColor = StatusGreen,
                    )
                } else {
                    InfoBadgeChip(
                        label = "Incompatible",
                        containerColor = DangerRed.copy(alpha = 0.16f),
                        contentColor = DangerRed,
                    )
                }
                InfoBadgeChip(label = release.androidVersion)
                InfoBadgeChip(
                    label = release.variant.name,
                    containerColor = when (release.variant) {
                        GsiVariant.GAPPS -> MaterialTheme.colorScheme.primaryContainer
                        GsiVariant.VANILLA -> StatusGreen.copy(alpha = 0.18f)
                        else -> MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = when (release.variant) {
                        GsiVariant.GAPPS -> MaterialTheme.colorScheme.onPrimaryContainer
                        GsiVariant.VANILLA -> StatusGreen
                        else -> MaterialTheme.colorScheme.onSecondaryContainer
                    },
                )
                InfoBadgeChip(
                    label = release.filesystem.name,
                    containerColor = if (release.filesystem == GsiFilesystem.EROFS) {
                        ReserveAmber.copy(alpha = 0.18f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (release.filesystem == GsiFilesystem.EROFS) {
                        ReserveAmber
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                InfoBadgeChip(
                    label = if (release.isAb) "${release.architecture}-ab" else "${release.architecture}-aonly",
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (release.isVndkLite) {
                    InfoBadgeChip(label = "VNDK-Lite")
                }
            }

            Text(
                text = release.assetName,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onNotes) {
                    Icon(Icons.Outlined.Description, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Notes")
                }
                Button(
                    onClick = onDownload,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Download & Add",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddRepoDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String) -> Unit,
) {
    var repoInput by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add GitHub Source") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Enter a GitHub owner/repo (e.g. Doze-off/PixelOS_GSI_treble), a GitHub user/org, or a full repo URL.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = repoInput,
                    onValueChange = { repoInput = it },
                    label = { Text("owner/repo or URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onAdd(repoInput, displayName) },
                enabled = repoInput.isNotBlank(),
            ) {
                Text("Add Source")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
