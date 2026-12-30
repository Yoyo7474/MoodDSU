package com.mooddsu.app.ui.settings

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mooddsu.app.MoodDsuApplication
import com.mooddsu.app.core.PrivilegeState
import com.mooddsu.app.data.local.DsuProfileEntity
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.UserSettings
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.data.model.ProfileStatus
import com.mooddsu.app.data.remote.GsiAssetParser
import com.mooddsu.app.data.remote.StoreSource
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val sources: List<StoreSource> = emptyList(),
    val privilegeState: PrivilegeState = PrivilegeState(),
    val activeVaultPath: String = "",
    val isImporting: Boolean = false,
    val importProgress: Int = 0,
    val pendingImportUri: Uri? = null,
    val pendingImportFilename: String = "",
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as MoodDsuApplication).container

    private val _events = MutableSharedFlow<String>()
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _isImporting = MutableStateFlow(false)
    private val _importProgress = MutableStateFlow(0)
    private val _pendingImportUri = MutableStateFlow<Uri?>(null)
    private val _pendingImportFilename = MutableStateFlow("")

    val uiState: StateFlow<SettingsUiState> = combine(
        container.preferences.settingsFlow,
        container.gitHubRepository.sourcesFlow,
        container.privilegeManager.state,
        combine(_isImporting, _importProgress, _pendingImportUri, _pendingImportFilename) { imp, pct, uri, name ->
            ImportState(imp, pct, uri, name)
        },
    ) { settings, sources, priv, imp ->
        SettingsUiState(
            settings = settings,
            sources = sources,
            privilegeState = priv,
            activeVaultPath = container.vaultStorageManager.resolveWritableVaultRoot().absolutePath,
            isImporting = imp.isImporting,
            importProgress = imp.progress,
            pendingImportUri = imp.uri,
            pendingImportFilename = imp.filename,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SettingsUiState(),
    )

    private data class ImportState(
        val isImporting: Boolean,
        val progress: Int,
        val uri: Uri?,
        val filename: String,
    )

    fun setDefaultUserdataSizeGb(gb: Int) {
        viewModelScope.launch {
            container.preferences.setDefaultUserdataSizeGb(gb)
            _events.emit("Default userdata size set to $gb GB sparse.")
        }
    }

    fun setZstdLevel(level: Int) {
        viewModelScope.launch {
            container.preferences.setZstdCompressionLevel(level)
        }
    }

    fun setAutoCompress(enabled: Boolean) {
        viewModelScope.launch {
            container.preferences.setAutoCompressInactive(enabled)
        }
    }

    fun saveGithubPat(token: String) {
        viewModelScope.launch {
            container.preferences.setGithubPat(token)
            _events.emit(
                if (token.isBlank()) "Cleared GitHub token (60 req/hr limit)."
                else "Saved GitHub token (up to 5,000 req/hr).",
            )
        }
    }

    fun addCustomSource(rawInput: String, label: String) {
        viewModelScope.launch {
            container.gitHubRepository.addCustomSource(rawInput, label)
                .onSuccess { _events.emit("Added ${it.id} to GSI Store sources.") }
                .onFailure { _events.emit(it.message ?: "Invalid GitHub repo.") }
        }
    }

    fun removeCustomSource(repoId: String) {
        viewModelScope.launch {
            container.gitHubRepository.removeCustomSource(repoId)
            _events.emit("Removed $repoId.")
        }
    }

    fun onLocalFilePicked(uri: Uri) {
        val filename = container.vaultStorageManager.queryDisplayName(uri)
        if (!filename.endsWith(".img", true) && !filename.endsWith(".img.xz", true)) {
            viewModelScope.launch {
                _events.emit("Select a .img or .img.xz GSI image file.")
            }
            return
        }
        _pendingImportUri.value = uri
        _pendingImportFilename.value = filename
    }

    fun cancelLocalImport() {
        _pendingImportUri.value = null
        _pendingImportFilename.value = ""
    }

    fun confirmLocalImport(profileName: String, userdataSizeGb: Int) {
        val uri = _pendingImportUri.value ?: return
        val filename = _pendingImportFilename.value
        _pendingImportUri.value = null

        viewModelScope.launch {
            _isImporting.value = true
            _importProgress.value = 0
            try {
                val safeName = profileName.trim().ifBlank { filename.removeSuffix(".xz").removeSuffix(".img") }
                val profileId = PathSafety.sanitizeProfileId("local-$safeName-${System.currentTimeMillis() % 10000}")
                val targetName = if (filename.endsWith(".img.xz", true)) {
                    com.mooddsu.app.data.local.VaultStorageManager.SYSTEM_XZ_NAME
                } else {
                    com.mooddsu.app.data.local.VaultStorageManager.SYSTEM_RAW_NAME
                }
                val result = container.vaultStorageManager.importLocalImage(
                    uri = uri,
                    profileId = profileId,
                    targetName = targetName,
                ) { pct -> _importProgress.value = pct }

                val meta = GsiAssetParser.parse(filename, safeName, "")
                val profile = DsuProfile(
                    id = profileId,
                    name = safeName,
                    sourceRepo = "Local Import",
                    assetName = filename,
                    userdataSizeGb = userdataSizeGb.coerceIn(4, 128),
                    status = ProfileStatus.READY,
                    androidVersion = meta.androidVersion,
                    variant = meta.variant.name,
                    filesystem = meta.filesystem.name,
                    vaultDirPath = result.vaultDir.absolutePath,
                    systemImageName = targetName,
                    systemSizeBytes = result.sizeBytes,
                    downloadProgress = 100,
                    compressionLevel = uiState.value.settings.zstdCompressionLevel,
                    isLocalImport = true,
                )
                container.database.profileDao().upsert(DsuProfileEntity.fromDomain(profile))
                container.spaceGuard.refresh()
                _events.emit("Imported $safeName into Vault.")
            } catch (e: Exception) {
                _events.emit("Import aborted: ${e.message}")
            } finally {
                _isImporting.value = false
                _importProgress.value = 0
            }
        }
    }

    fun recheckPrivileges() {
        viewModelScope.launch {
            container.privilegeManager.refreshPrivilegeState()
            _events.emit("Mode: ${container.privilegeManager.state.value.label}")
        }
    }

    fun requestShizuku() {
        container.privilegeManager.requestShizukuPermission()
    }
}
