package com.mooddsu.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.ui.components.InfoBadgeChip
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showCustomSizeDialog by remember { mutableStateOf(false) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var showFaqSheet by remember { mutableStateOf(false) }
    var patInput by remember(state.settings.githubPat) { mutableStateOf(state.settings.githubPat) }
    var showPat by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.onLocalFilePicked(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Settings", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = "MoodDSU v${com.mooddsu.app.BuildConfig.VERSION_NAME} • Safety-first DSU manager",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Default userdata allocation
            item {
                SettingsSectionCard(title = "Default Userdata Allocation") {
                    Text(
                        text = "Sparse userdata_gsi.img size for new profiles (current: ${state.settings.defaultUserdataSizeGb} GB). SpaceGuard enforces >= 15 GB free for your host OS.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DsuProfile.USERDATA_PRESETS_GB.forEach { presetGb ->
                            FilterChip(
                                selected = state.settings.defaultUserdataSizeGb == presetGb,
                                onClick = { viewModel.setDefaultUserdataSizeGb(presetGb) },
                                label = { Text("$presetGb GB") },
                            )
                        }
                        val isCustom = state.settings.defaultUserdataSizeGb !in DsuProfile.USERDATA_PRESETS_GB
                        FilterChip(
                            selected = isCustom,
                            onClick = { showCustomSizeDialog = true },
                            label = { Text(if (isCustom) "${state.settings.defaultUserdataSizeGb} GB" else "Custom") },
                        )
                    }
                }
            }

            // 2. Local File Import
            item {
                SettingsSectionCard(title = "Local File Import") {
                    Text(
                        text = "Import a local .img or .img.xz GSI straight into your isolated MoodDSU vault without touching host partitions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.isImporting) {
                        LinearProgressIndicator(
                            progress = { (state.importProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Importing… ${state.importProgress}%",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Button(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Import .img / .img.xz to Vault")
                        }
                    }
                }
            }

            // 3. Cold-storage Zstd compression
            item {
                SettingsSectionCard(title = "Zstandard Cold-Storage Compression") {
                    val lvl = state.settings.zstdCompressionLevel
                    val label = when {
                        lvl <= 3 -> "Fast (level $lvl)"
                        lvl <= 6 -> "Balanced (level $lvl)"
                        else -> "High ratio (level $lvl)"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Compression level", style = MaterialTheme.typography.labelMedium)
                        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = lvl.toFloat(),
                        onValueChange = { viewModel.setZstdLevel(it.roundToInt()) },
                        valueRange = 1f..9f,
                        steps = 7,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-compress inactive profiles", style = MaterialTheme.typography.labelMedium)
                            Text(
                                "Compress idle userdata_gsi.img with full checksum check before deleting raw image.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.settings.autoCompressInactive,
                            onCheckedChange = viewModel::setAutoCompress,
                        )
                    }
                    val zstdNote = state.privilegeState.zstdBinaryPath?.let {
                        "Engine: bundled zstd-jni (device binary also detected at $it)"
                    } ?: "Engine: bundled multithreaded zstd-jni (ARM64 native)"
                    Text(
                        text = zstdNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 4. Optional GitHub PAT
            item {
                SettingsSectionCard(title = "GitHub API Token (Optional)") {
                    Text(
                        text = "Unauthenticated GitHub requests are limited to 60/hr. Adding a read-only PAT increases this to 5,000/hr (stored locally; backups disabled).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = patInput,
                        onValueChange = { patInput = it },
                        label = { Text("github_pat_... / ghp_...") },
                        singleLine = true,
                        visualTransformation = if (showPat) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPat = !showPat }) {
                                Icon(
                                    if (showPat) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = "Toggle token visibility",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.saveGithubPat(patInput) }) {
                            Text("Save Token")
                        }
                        if (state.settings.githubPat.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    patInput = ""
                                    viewModel.saveGithubPat("")
                                },
                            ) {
                                Text("Clear")
                            }
                        }
                    }
                }
            }

            // 5. Store sources
            item {
                SettingsSectionCard(title = "GSI Store Sources") {
                    state.sources.forEach { src ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(src.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    src.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (src.isCustom) {
                                IconButton(onClick = { viewModel.removeCustomSource(src.id) }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Remove source")
                                }
                            } else {
                                InfoBadgeChip(label = "Default")
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { showAddSourceDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Custom GitHub Source")
                    }
                }
            }

            // 6. Privilege & Safety info
            item {
                SettingsSectionCard(title = "Privilege & Safety Boundaries") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Active mode: ${state.privilegeState.label}", style = MaterialTheme.typography.bodyMedium)
                        IconButton(onClick = viewModel::recheckPrivileges) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Re-check privileges")
                        }
                    }
                    if (state.privilegeState.shizukuAvailable && !state.privilegeState.shizukuPermissionGranted) {
                        FilledTonalButton(onClick = viewModel::requestShizuku) {
                            Text("Grant Shizuku Permission")
                        }
                    }
                    Text(
                        text = "Vault root: ${state.activeVaultPath}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "• Safe default: `gsi_tool enable -s` (one-shot single-boot)\n" +
                            "• Sticky mode: `gsi_tool enable` (explicit toggle + warning)\n" +
                            "• Reserve guard: >= 15 GB always kept free on /data\n" +
                            "• Hard block: zero dd/fastboot/blockdev/sgdisk or /metadata writes",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = { showFaqSheet = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.HelpOutline, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Help & FAQ")
                    }
                }
            }
        }
    }

    if (showFaqSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFaqSheet = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Help & FAQ", style = MaterialTheme.typography.titleLarge)
                FaqEntry(
                    question = "Do I need an unlocked bootloader?",
                    answer = "Yes. Every phone needs an unlocked bootloader to boot custom/third-party GSIs (Evolution X, crDroid, DerpFest, Infinity X, TrebleDroid, etc.). Locked bootloaders reject them via Android Verified Boot.",
                )
                FaqEntry(
                    question = "Why isn't my specific phone model listed?",
                    answer = "Only end-to-end tested devices are listed in the repository README's Confirmed Working table. Project Treble GSIs work across brands and models by matching CPU architecture (arm64 / a64 / arm32), partition layout (A/B vs A-only), and Android/VNDK version — check the compatibility banner at the top of Vault or GSI Store to verify your phone.",
                )
                FaqEntry(
                    question = "Will this wipe my main OS?",
                    answer = "No. Android's Dynamic System Updates (DSU) runs guest OSes inside temporary images managed by gsid. MoodDSU never invokes dd, fastboot, blockdev, or sgdisk and never writes to /system, /vendor, /boot, /super, or /metadata.",
                )
                FaqEntry(
                    question = "How do I exit Sticky Mode?",
                    answer = "Sticky mode runs `gsi_tool enable` (without -s). To return to your main OS, tap 'Pause / Disable' or 'Discard DSU' in MoodDSU, tap 'Discard' in the Android DSU system notification, or run `adb shell gsi_tool disable`.",
                )
                FaqEntry(
                    question = "Why do I only get 1 slot without root?",
                    answer = "Android's native gsid daemon only exposes a single active DSU slot to shell/Shizuku (UID 2000). Root mode (KernelSU / Magisk / APatch) can read-only stash userdata into MoodDSU's vault and stream saved images back into gsid.",
                )
                FaqEntry(
                    question = "Can I install a DSU inside a DSU?",
                    answer = "No. Android's gsid blocks nested DSU installations while you are booted inside a guest OS. Reboot back to your main host OS first.",
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showCustomSizeDialog) {
        var text by remember { mutableStateOf(state.settings.defaultUserdataSizeGb.toString()) }
        AlertDialog(
            onDismissRequest = { showCustomSizeDialog = false },
            title = { Text("Custom Userdata Size (GB)") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit) },
                    label = { Text("Size in GB (4–128)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val parsed = text.toIntOrNull()?.coerceIn(4, 128) ?: 12
                        viewModel.setDefaultUserdataSizeGb(parsed)
                        showCustomSizeDialog = false
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomSizeDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showAddSourceDialog) {
        var repo by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSourceDialog = false },
            title = { Text("Add Store Source") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = repo,
                        onValueChange = { repo = it },
                        label = { Text("owner/repo or owner") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Display name (optional)") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addCustomSource(repo, label)
                        showAddSourceDialog = false
                    },
                    enabled = repo.isNotBlank(),
                ) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { showAddSourceDialog = false }) { Text("Cancel") }
            },
        )
    }

    state.pendingImportUri?.let {
        var name by remember {
            mutableStateOf(
                state.pendingImportFilename
                    .removeSuffix(".xz")
                    .removeSuffix(".img"),
            )
        }
        var sizeGb by remember { mutableIntStateOf(state.settings.defaultUserdataSizeGb) }
        AlertDialog(
            onDismissRequest = viewModel::cancelLocalImport,
            title = { Text("Import Local GSI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        state.pendingImportFilename,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Profile name") },
                        singleLine = true,
                    )
                    Text("Userdata size: $sizeGb GB sparse", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DsuProfile.USERDATA_PRESETS_GB.forEach { preset ->
                            FilterChip(
                                selected = sizeGb == preset,
                                onClick = { sizeGb = preset },
                                label = { Text("${preset}G") },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmLocalImport(name, sizeGb) }) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelLocalImport) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun FaqEntry(
    question: String,
    answer: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = question,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = answer,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(0.dp))
            content()
        }
    }
}
