package com.mooddsu.app.ui.vault

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mooddsu.app.MoodDsuApplication
import com.mooddsu.app.core.DeviceInfo
import com.mooddsu.app.core.DsuStatus
import com.mooddsu.app.core.OperationProgress
import com.mooddsu.app.core.PrivilegeState
import com.mooddsu.app.core.StorageSnapshot
import com.mooddsu.app.core.SwitchProfileWorker
import com.mooddsu.app.core.ZstdWorker
import com.mooddsu.app.data.local.UserSettings
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.data.model.ProfileStatus
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class VaultUiState(
    val profiles: List<DsuProfile> = emptyList(),
    val storageSnapshot: StorageSnapshot = StorageSnapshot(0L, 0L),
    val deviceInfo: DeviceInfo = DeviceInfo.detect(),
    val privilegeState: PrivilegeState = PrivilegeState(),
    val dsuStatus: DsuStatus = DsuStatus.NO_DSU,
    val rawStatusOutput: String = "",
    val activeDsuProfileId: String? = null,
    val activeDsuProfileName: String? = null,
    val settings: UserSettings = UserSettings(),
    val isRefreshing: Boolean = false,
    val stickyDialogPending: Boolean = false,
    val installConfirmProfile: DsuProfile? = null,
    val installConfirmWillWipeExisting: Boolean = false,
    val showDiscardDsuDialog: Boolean = false,
    val deleteConfirmProfile: DsuProfile? = null,
    val activeVaultPath: String = "",
    val activeProgress: OperationProgress = OperationProgress(),
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as MoodDsuApplication).container
    private val profileDao = container.database.profileDao()

    private val _events = MutableSharedFlow<String>()
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _isRefreshing = MutableStateFlow(false)
    private val _stickyDialogPending = MutableStateFlow(false)
    private val _installConfirmProfile = MutableStateFlow<DsuProfile?>(null)
    private val _installConfirmWillWipe = MutableStateFlow(false)
    private val _showDiscardDsuDialog = MutableStateFlow(false)
    private val _deleteConfirmProfile = MutableStateFlow<DsuProfile?>(null)

    private val profilesFlow = profileDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    private data class DialogState(
        val isRefreshing: Boolean,
        val stickyDialogPending: Boolean,
        val installConfirmProfile: DsuProfile?,
        val installConfirmWillWipe: Boolean,
        val showDiscardDsuDialog: Boolean,
        val deleteConfirmProfile: DsuProfile?,
    )

    val uiState: StateFlow<VaultUiState> = combine(
        combine(
            profilesFlow,
            container.spaceGuard.storageSnapshot,
            container.privilegeManager.state,
            container.gsiController.dsuStatus,
            container.preferences.settingsFlow,
        ) { profiles, storage, priv, status, settings ->
            val matchedProfile = if (status.hasInstalledDsu) {
                profiles.firstOrNull { it.status == ProfileStatus.ACTIVE }
                    ?: profiles.firstOrNull { it.id == settings.lastInstalledProfileId }
            } else {
                null
            }
            VaultUiState(
                profiles = profiles,
                storageSnapshot = storage,
                deviceInfo = container.deviceInfo.copy(privilegeMode = priv.mode),
                privilegeState = priv,
                dsuStatus = status,
                activeDsuProfileId = matchedProfile?.id,
                activeDsuProfileName = matchedProfile?.name,
                settings = settings,
                activeVaultPath = container.vaultStorageManager.resolveWritableVaultRoot().absolutePath,
            )
        },
        combine(
            combine(_isRefreshing, _stickyDialogPending, _installConfirmProfile) { r, s, i ->
                Triple(r, s, i)
            },
            combine(_installConfirmWillWipe, _showDiscardDsuDialog, _deleteConfirmProfile) { w, d, del ->
                Triple(w, d, del)
            },
        ) { a, b ->
            DialogState(a.first, a.second, a.third, b.first, b.second, b.third)
        },
        container.gsiController.rawStatusOutput,
        container.progressTracker.progress,
    ) { base, dialogs, rawStatus, progress ->
        base.copy(
            isRefreshing = dialogs.isRefreshing,
            stickyDialogPending = dialogs.stickyDialogPending,
            installConfirmProfile = dialogs.installConfirmProfile,
            installConfirmWillWipeExisting = dialogs.installConfirmWillWipe,
            showDiscardDsuDialog = dialogs.showDiscardDsuDialog,
            deleteConfirmProfile = dialogs.deleteConfirmProfile,
            rawStatusOutput = rawStatus,
            activeProgress = progress,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = VaultUiState(),
    )

    init {
        refreshAll()
        // Automatically re-query gsi_tool status as soon as Shizuku or Root service finishes binding.
        viewModelScope.launch {
            container.privilegeManager.state
                .map { it.isServiceBound }
                .distinctUntilChanged()
                .collect { bound ->
                    if (bound) {
                        container.gsiController.refreshStatus()
                    }
                }
        }
    }

    fun refreshAll() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            container.spaceGuard.refresh()
            container.privilegeManager.refreshPrivilegeState()
            container.gsiController.refreshStatus()
            _isRefreshing.value = false
        }
    }

    fun requestStickyToggle(enableSticky: Boolean) {
        if (enableSticky) {
            _stickyDialogPending.value = true
        } else {
            viewModelScope.launch {
                container.preferences.setStickyModeEnabled(false)
                _events.emit("Safe default active: one-shot boot (gsi_tool enable -s).")
            }
        }
    }

    fun confirmStickyMode() {
        _stickyDialogPending.value = false
        viewModelScope.launch {
            container.preferences.setStickyModeEnabled(true)
            _events.emit("Sticky mode armed. Next boot will run `gsi_tool enable` (persistent).")
        }
    }

    fun dismissStickyDialog() {
        _stickyDialogPending.value = false
    }

    fun requestCompress(profile: DsuProfile) {
        if (profile.status == ProfileStatus.ACTIVE || profile.id == uiState.value.activeDsuProfileId) {
            viewModelScope.launch { _events.emit("Cannot compress the currently installed DSU profile.") }
            return
        }
        val level = uiState.value.settings.zstdCompressionLevel
        ZstdWorker.enqueueCompress(getApplication(), profile.id, level)
        viewModelScope.launch {
            _events.emit("Queued zstd -$level compression with integrity check for ${profile.name}.")
        }
    }

    fun requestDecompress(profile: DsuProfile) {
        val required = profile.uncompressedSizeBytes.takeIf { it > 0L } ?: profile.targetUserdataBytes
        val check = container.spaceGuard.checkCanAllocate(required)
        if (!check.allowed) {
            viewModelScope.launch { _events.emit(check.message) }
            return
        }
        ZstdWorker.enqueueDecompress(getApplication(), profile.id)
        viewModelScope.launch {
            _events.emit("Decompressing ${profile.name} userdata…")
        }
    }

    /**
     * Button 1 (Primary, Green): Resume the already-installed DSU guest OS and reboot immediately
     * via `svc power reboot`, without reinstalling or wiping userdata.
     */
    fun resumeAndReboot() {
        viewModelScope.launch {
            val sticky = uiState.value.settings.stickyModeEnabled
            val modeLabel = if (sticky) "sticky (`gsi_tool enable`)" else "one-shot (`gsi_tool enable -s`)"
            _events.emit("Enabling existing DSU in $modeLabel mode and rebooting…")
            container.gsiController.resumeAndReboot(sticky = sticky)
                .onFailure { err ->
                    _events.emit(err.message ?: "Failed to resume and reboot into DSU.")
                }
        }
    }

    /**
     * Button 2 (Outlined Warning): ALWAYS goes through an explicit wipe confirmation dialog when
     * `gsi_tool status` reports an existing installed DSU.
     */
    fun requestInstallFresh(profile: DsuProfile) {
        val required = profile.uncompressedSizeBytes.takeIf { it > 0L } ?: profile.targetUserdataBytes
        val check = container.spaceGuard.checkCanAllocate(required)
        if (!check.allowed) {
            viewModelScope.launch { _events.emit(check.message) }
            return
        }
        _installConfirmWillWipe.value = uiState.value.dsuStatus.hasInstalledDsu
        _installConfirmProfile.value = profile
    }

    /**
     * Safety guard when tapping another profile card while a DSU is already installed
     * in single-slot Shizuku mode.
     */
    fun onProfileCardTapped(profile: DsuProfile) {
        val state = uiState.value
        val isThisInstalled = state.dsuStatus.hasInstalledDsu &&
            (profile.status == ProfileStatus.ACTIVE || profile.id == state.activeDsuProfileId)
        if (state.dsuStatus.hasInstalledDsu && !isThisInstalled && !state.privilegeState.supportsMultiSlotStashing) {
            requestInstallFresh(profile)
        }
    }

    fun confirmInstallFresh() {
        val profile = _installConfirmProfile.value ?: return
        val shouldWipeExisting = _installConfirmWillWipe.value || uiState.value.dsuStatus.hasInstalledDsu
        _installConfirmProfile.value = null
        _installConfirmWillWipe.value = false

        val sticky = uiState.value.settings.stickyModeEnabled
        SwitchProfileWorker.enqueue(
            context = getApplication(),
            profileId = profile.id,
            sticky = sticky,
            wipeExistingFirst = shouldWipeExisting,
        )
        viewModelScope.launch {
            val prefix = if (shouldWipeExisting) "Wiping existing DSU slot and installing" else "Preparing"
            _events.emit("$prefix ${profile.name}…")
        }
    }

    fun dismissInstallDialog() {
        _installConfirmProfile.value = null
        _installConfirmWillWipe.value = false
    }

    /**
     * Button 3 (Destructive Red): Opens confirmation dialog before running `gsi_tool wipe`.
     */
    fun requestDiscardDsu() {
        _showDiscardDsuDialog.value = true
    }

    fun confirmDiscardDsu() {
        _showDiscardDsuDialog.value = false
        viewModelScope.launch {
            container.gsiController.discard()
                .onSuccess {
                    container.spaceGuard.refresh()
                    _events.emit("DSU slot deleted and storage freed.")
                }
                .onFailure { _events.emit("Discard failed: ${it.message}") }
        }
    }

    fun dismissDiscardDsuDialog() {
        _showDiscardDsuDialog.value = false
    }

    fun requestDeleteVaultProfile(profile: DsuProfile) {
        _deleteConfirmProfile.value = profile
    }

    fun confirmDeleteVaultProfile() {
        val profile = _deleteConfirmProfile.value ?: return
        _deleteConfirmProfile.value = null
        viewModelScope.launch {
            runCatching {
                container.vaultStorageManager.deleteProfileVault(profile)
                profileDao.deleteById(profile.id)
                container.spaceGuard.refresh()
            }.onSuccess {
                _events.emit("Removed ${profile.name} copy from Vault.")
            }.onFailure { err ->
                _events.emit("Delete failed: ${err.message}")
            }
        }
    }

    fun dismissDeleteVaultDialog() {
        _deleteConfirmProfile.value = null
    }

    fun disableDsu() {
        viewModelScope.launch {
            container.gsiController.disable()
                .onSuccess { _events.emit("DSU disabled. Next reboot stays on your host OS.") }
                .onFailure { _events.emit("Disable failed: ${it.message}") }
        }
    }

    fun requestShizuku() {
        container.privilegeManager.requestShizukuPermission()
    }
}
