package com.mooddsu.app.ui.store

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mooddsu.app.MoodDsuApplication
import com.mooddsu.app.core.DeviceInfo
import com.mooddsu.app.core.PrivilegeMode
import com.mooddsu.app.data.local.DsuProfileEntity
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.UserSettings
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.data.model.GsiVariant
import com.mooddsu.app.data.model.ProfileStatus
import com.mooddsu.app.data.model.StoreRelease
import com.mooddsu.app.data.remote.GsiAssetParser
import com.mooddsu.app.data.remote.GsiDownloadWorker
import com.mooddsu.app.data.remote.StoreSource
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StoreUiState(
    val allReleases: List<StoreRelease> = emptyList(),
    val filteredReleases: List<StoreRelease> = emptyList(),
    val sources: List<StoreSource> = emptyList(),
    val deviceInfo: DeviceInfo = DeviceInfo.detect(),
    val privilegeMode: PrivilegeMode = PrivilegeMode.NONE,
    val searchQuery: String = "",
    val matchMyDeviceOnly: Boolean = true,
    val excludeVndkLite: Boolean = true,
    val ext4Only: Boolean = false,
    val selectedVariant: GsiVariant? = null,
    val hostAndroidOnly: Boolean = false,
    val isRefreshing: Boolean = false,
    val rateLimitRemaining: Int? = null,
    val hitRateLimit: Boolean = false,
    val selectedReleaseForNotes: StoreRelease? = null,
    val incompatibleWarningRelease: StoreRelease? = null,
    val incompatibleWarningReasons: List<String> = emptyList(),
    val showAddRepoDialog: Boolean = false,
    val defaultUserdataSizeGb: Int = DsuProfile.DEFAULT_USERDATA_SIZE_GB,
    val hasGithubPat: Boolean = false,
)

class StoreViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as MoodDsuApplication).container
    private val repository = container.gitHubRepository

    private val _events = MutableSharedFlow<String>()
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _searchQuery = MutableStateFlow("")
    private val _selectedVariant = MutableStateFlow<GsiVariant?>(null)
    private val _hostAndroidOnly = MutableStateFlow(false)
    private val _ext4Only = MutableStateFlow(false)
    private val _isRefreshing = MutableStateFlow(false)
    private val _hitRateLimit = MutableStateFlow(false)
    private val _selectedNotes = MutableStateFlow<StoreRelease?>(null)
    private val _incompatibleRelease = MutableStateFlow<StoreRelease?>(null)
    private val _incompatibleReasons = MutableStateFlow<List<String>>(emptyList())
    private val _showAddRepoDialog = MutableStateFlow(false)

    private data class FilterInputs(
        val query: String,
        val variant: GsiVariant?,
        val hostAndroidOnly: Boolean,
        val ext4Only: Boolean,
    )

    private data class UiMeta(
        val refreshing: Boolean,
        val hitRateLimit: Boolean,
        val notes: StoreRelease?,
        val addRepoDialog: Boolean,
        val incompatibleRelease: StoreRelease?,
        val incompatibleReasons: List<String>,
    )

    val uiState: StateFlow<StoreUiState> = combine(
        repository.releasesFlow,
        repository.observeSourcesWithStats(),
        container.preferences.settingsFlow,
        container.privilegeManager.state,
        combine(
            combine(_searchQuery, _selectedVariant, _hostAndroidOnly, _ext4Only) { q, v, h, ext4 ->
                FilterInputs(q, v, h, ext4)
            },
            combine(
                combine(_isRefreshing, _hitRateLimit, _selectedNotes) { ref, rl, notes -> Triple(ref, rl, notes) },
                combine(_showAddRepoDialog, _incompatibleRelease, _incompatibleReasons) { dlg, inc, reasons ->
                    Triple(dlg, inc, reasons)
                },
            ) { a, b ->
                UiMeta(a.first, a.second, a.third, b.first, b.second, b.third)
            },
        ) { filters, meta -> filters to meta },
    ) { allReleases, sourcesAndRl, settings, privState, filtersAndMeta ->
        val filters = filtersAndMeta.first
        val meta = filtersAndMeta.second
        val device = container.deviceInfo.copy(privilegeMode = privState.mode)

        val targetArch = if (settings.matchMyDeviceOnly) device.arch else null
        val targetIsAb = if (settings.matchMyDeviceOnly) device.isAb else null
        val minAndroid = if (settings.matchMyDeviceOnly) device.androidMajorVersion else 0
        val exactAndroid = if (filters.hostAndroidOnly && device.androidMajorVersion > 0) {
            device.androidMajorVersion
        } else {
            null
        }

        val filtered = GsiAssetParser.filterReleases(
            releases = allReleases,
            query = filters.query,
            targetArch = targetArch,
            targetIsAb = targetIsAb,
            minAndroidMajor = minAndroid,
            excludeVndkLite = settings.excludeVndkLite,
            ext4Only = filters.ext4Only || settings.preferExt4Only,
            selectedVariant = filters.variant,
            androidMajorFilter = exactAndroid,
        )
        StoreUiState(
            allReleases = allReleases,
            filteredReleases = filtered,
            sources = sourcesAndRl.first,
            deviceInfo = device,
            privilegeMode = privState.mode,
            searchQuery = filters.query,
            matchMyDeviceOnly = settings.matchMyDeviceOnly,
            excludeVndkLite = settings.excludeVndkLite,
            ext4Only = filters.ext4Only || settings.preferExt4Only,
            selectedVariant = filters.variant,
            hostAndroidOnly = filters.hostAndroidOnly,
            isRefreshing = meta.refreshing,
            rateLimitRemaining = sourcesAndRl.second,
            hitRateLimit = meta.hitRateLimit || (sourcesAndRl.second == 0),
            selectedReleaseForNotes = meta.notes,
            incompatibleWarningRelease = meta.incompatibleRelease,
            incompatibleWarningReasons = meta.incompatibleReasons,
            showAddRepoDialog = meta.addRepoDialog,
            defaultUserdataSizeGb = settings.defaultUserdataSizeGb,
            hasGithubPat = settings.githubPat.isNotBlank(),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = StoreUiState(),
    )

    init {
        viewModelScope.launch {
            val cached = repository.releasesFlow.first()
            if (cached.isEmpty()) {
                refreshStore(forceIgnoreEtag = false)
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun toggleMatchMyDeviceOnly() {
        viewModelScope.launch {
            val current = container.preferences.current()
            container.preferences.setMatchMyDeviceOnly(!current.matchMyDeviceOnly)
        }
    }

    fun toggleExcludeVndkLite() {
        viewModelScope.launch {
            val current = container.preferences.current()
            container.preferences.setExcludeVndkLite(!current.excludeVndkLite)
        }
    }

    fun toggleExt4Only() {
        val next = !_ext4Only.value
        _ext4Only.value = next
        viewModelScope.launch { container.preferences.setPreferExt4Only(next) }
    }

    fun toggleVariant(variant: GsiVariant) {
        _selectedVariant.value = if (_selectedVariant.value == variant) null else variant
    }

    fun toggleHostAndroidOnly() {
        _hostAndroidOnly.value = !_hostAndroidOnly.value
    }

    fun refreshStore(forceIgnoreEtag: Boolean = false) {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            val result = repository.refreshAll(forceIgnoreEtag = forceIgnoreEtag)
            _isRefreshing.value = false
            _hitRateLimit.value = result.hitRateLimit
            val summary = buildString {
                if (result.hitRateLimit) {
                    append("GitHub API rate limit reached — showing cached builds. ")
                } else {
                    append("Synced ${result.fetchedRepos} repo(s)")
                    if (result.notModifiedRepos > 0) append(", ${result.notModifiedRepos} unchanged (304)")
                    if (result.fallbackAtomRepos > 0) append(", ${result.fallbackAtomRepos} via Atom")
                    if (result.failedRepos.isNotEmpty()) append(", ${result.failedRepos.size} failed")
                }
                result.rateLimitRemaining?.let { append(" • API left: $it") }
            }
            _events.emit(summary)
        }
    }

    fun openReleaseNotes(release: StoreRelease) {
        _selectedNotes.value = release
    }

    fun closeReleaseNotes() {
        _selectedNotes.value = null
    }

    fun showAddRepoDialog() {
        _showAddRepoDialog.value = true
    }

    fun dismissAddRepoDialog() {
        _showAddRepoDialog.value = false
    }

    fun addCustomRepo(rawInput: String, displayName: String) {
        viewModelScope.launch {
            repository.addCustomSource(rawInput, displayName)
                .onSuccess { source ->
                    _showAddRepoDialog.value = false
                    _events.emit("Added ${source.id}. Refreshing store…")
                    refreshStore(forceIgnoreEtag = false)
                }
                .onFailure { err ->
                    _events.emit(err.message ?: "Invalid repository entry")
                }
        }
    }

    fun requestDownload(release: StoreRelease, onQueued: () -> Unit = {}) {
        val compat = uiState.value.deviceInfo.compatibilityWith(release)
        if (!compat.isCompatible) {
            _incompatibleReasons.value = compat.issues
            _incompatibleRelease.value = release
            return
        }
        performDownloadAndAddToVault(release, onQueued)
    }

    fun confirmIncompatibleDownload(onQueued: () -> Unit = {}) {
        val release = _incompatibleRelease.value ?: return
        _incompatibleRelease.value = null
        _incompatibleReasons.value = emptyList()
        performDownloadAndAddToVault(release, onQueued)
    }

    fun dismissIncompatibleDialog() {
        _incompatibleRelease.value = null
        _incompatibleReasons.value = emptyList()
    }

    private fun performDownloadAndAddToVault(release: StoreRelease, onQueued: () -> Unit) {
        viewModelScope.launch {
            val estimate = release.sizeBytes.coerceAtLeast(1500L * 1024L * 1024L)
            val spaceCheck = container.spaceGuard.checkCanAllocate(estimate)
            if (!spaceCheck.allowed) {
                _events.emit(spaceCheck.message)
                return@launch
            }

            val settings: UserSettings = container.preferences.current()
            val cleanBase = release.releaseTitle.substringBefore("|").trim()
                .ifBlank { release.repo.substringAfter("/") }
            val profileName = "$cleanBase (${release.variant.name})"
            val profileId = PathSafety.sanitizeProfileId("${release.repo.substringAfter("/")}-${release.tagName}-${release.variant.name}-${System.currentTimeMillis() % 10000}")
            val vaultDir = container.vaultStorageManager.profileDir(profileId)

            val profile = DsuProfile(
                id = profileId,
                name = profileName,
                sourceRepo = release.repo,
                assetName = release.assetName,
                userdataSizeGb = settings.defaultUserdataSizeGb,
                status = ProfileStatus.DOWNLOADING,
                androidVersion = release.androidVersion,
                variant = release.variant.name,
                filesystem = release.filesystem.name,
                vaultDirPath = vaultDir.absolutePath,
                systemImageName = if (release.assetName.endsWith(".img.xz", true)) {
                    com.mooddsu.app.data.local.VaultStorageManager.SYSTEM_XZ_NAME
                } else {
                    com.mooddsu.app.data.local.VaultStorageManager.SYSTEM_RAW_NAME
                },
                systemSizeBytes = release.sizeBytes,
                compressionLevel = settings.zstdCompressionLevel,
            )

            container.database.profileDao().upsert(DsuProfileEntity.fromDomain(profile))
            GsiDownloadWorker.enqueue(
                context = getApplication(),
                profileId = profileId,
                downloadUrl = release.downloadUrl,
                expectedBytes = release.sizeBytes,
                assetName = release.assetName,
            )
            _events.emit("Added $profileName to Vault. Download started.")
            onQueued()
        }
    }
}
