package com.mooddsu.app.core

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.gsi.IGsiService
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Log
import androidx.core.content.FileProvider
import com.mooddsu.app.data.local.AppPreferences
import com.mooddsu.app.data.local.DsuProfileDao
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.VaultStorageManager
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.data.model.ProfileStatus
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale

enum class DsuStatus {
    NO_DSU,
    INSTALLED_PAUSED,
    ENABLED_ONESHOT,
    ENABLED_STICKY,
    ;

    val hasInstalledDsu: Boolean
        get() = this != NO_DSU

    val isEnabled: Boolean
        get() = this == ENABLED_ONESHOT || this == ENABLED_STICKY
}

/**
 * Pure helper generating allowlisted AOSP `gsi_tool` flags.
 *
 * CRITICAL AOSP VERIFICATION (system/gsid/gsi_tool.cpp):
 * - `gsi_tool enable -s` (--single-boot) = ONE-SHOT mode (safe default; reboot returns to host OS)
 * - `gsi_tool enable`    (no -s flag)    = STICKY mode (persists across reboots until disabled/discarded)
 */
object GsiCommandBuilder {
    const val ENABLE_ONESHOT = "enable -s"
    const val ENABLE_STICKY = "enable"
    const val DISABLE = "disable"
    const val WIPE = "wipe"
    const val STATUS = "status"

    fun enableArgs(sticky: Boolean): String = if (sticky) ENABLE_STICKY else ENABLE_ONESHOT

    /**
     * Exact equivalent shell command matching VegaBobo/DSU-Sideloader's InstallationCmdline.kt
     * and AOSP DynamicSystemInstallationService contract.
     */
    fun buildVerificationCmdline(
        uriString: String,
        userdataSizeBytes: Long,
        uncompressedSystemSizeBytes: Long = -1L,
    ): String = buildString {
        append("am start-activity ")
        append("-n com.android.dynsystem/com.android.dynsystem.VerificationActivity ")
        append("-a android.os.image.action.START_INSTALL ")
        append("-d ").append(uriString).append(' ')
        append("--el KEY_USERDATA_SIZE ").append(userdataSizeBytes)
        if (uncompressedSystemSizeBytes > 0L) {
            append(" --el KEY_SYSTEM_SIZE ").append(uncompressedSystemSizeBytes)
        }
    }

    fun isSupportedDsuPayloadFile(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        return lower.endsWith(".gz") || lower.endsWith(".zip")
    }

    fun parseGsiStatusOutput(output: String): DsuStatus {
        val lower = output.lowercase(Locale.ROOT)
        if (lower.isBlank()) return DsuStatus.NO_DSU
        // Check explicit negative phrases first so "installed\nnormal" is never misclassified as NO_DSU.
        val explicitlyNotInstalled = lower.contains("not installed") || lower.contains("no gsi")
        val hasInstalled = !explicitlyNotInstalled && (
            lower.contains("installed") || lower.contains("running") || lower.contains("enabled")
            )
        if (!hasInstalled) {
            return DsuStatus.NO_DSU
        }
        val lines = lower.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val isSingleBoot = lower.contains("single") || lower.contains("one-shot") || lower.contains("oneshot")
        val isExplicitlyDisabled = lines.any { it == "disabled" || it.contains("disabled") }
        val isEnabled = !isExplicitlyDisabled && lines.any {
            it == "enabled" || it.startsWith("enabled ") || it.contains("enabled (") || it.contains("enabled:")
        }
        return when {
            isEnabled && isSingleBoot -> DsuStatus.ENABLED_ONESHOT
            isEnabled -> DsuStatus.ENABLED_STICKY
            else -> DsuStatus.INSTALLED_PAUSED
        }
    }
}

/**
 * Wraps Android's native DSU daemon (`gsid` / `IDynamicSystemService` / `gsi_tool`).
 *
 * HARD SAFETY BOUNDARIES:
 * - Never invokes `dd`, `fastboot`, `blockdev`, or `sgdisk`.
 * - Never writes to `/system`, `/vendor`, `/boot`, `/super`, `/metadata`, or `/data/gsi`.
 * - Activation defaults to ONE-SHOT (`oneShot = true` / `gsi_tool enable -s`).
 * - Root-mode userdata stashing reads `/data/gsi/dsu/...` strictly READ-ONLY into
 *   `/data/local/tmp/mooddsu/vault/<profile_id>/userdata_gsi.img`.
 */
class GsiController(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
    private val vaultStorageManager: VaultStorageManager,
    private val spaceGuard: SpaceGuard,
    private val profileDao: DsuProfileDao,
    private val progressTracker: OperationProgressTracker,
    private val preferences: AppPreferences,
) {
    private val tag = "GsiController"

    private val _activeProfile = MutableStateFlow<DsuProfile?>(null)
    val activeProfile: StateFlow<DsuProfile?> = _activeProfile.asStateFlow()

    private val _dsuStatus = MutableStateFlow(DsuStatus.NO_DSU)
    val dsuStatus: StateFlow<DsuStatus> = _dsuStatus.asStateFlow()

    private val _rawStatusOutput = MutableStateFlow("")
    val rawStatusOutput: StateFlow<String> = _rawStatusOutput.asStateFlow()

    private val _progressPercent = MutableStateFlow(0)
    val progressPercent: StateFlow<Int> = _progressPercent.asStateFlow()

    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private class MappedAshmemBuffer(var buffer: ByteBuffer?) : AutoCloseable {
        override fun close() {
            buffer?.let {
                SharedMemory.unmap(it)
                buffer = null
            }
        }
    }

    suspend fun refreshStatus(): DsuStatus = withContext(Dispatchers.IO) {
        val svc = privilegeManager.currentService()
        val parsed = if (svc != null && privilegeManager.state.value.mode == PrivilegeMode.ROOT) {
            runCatching {
                when {
                    !svc.isInstalled && !svc.isInUse -> {
                        _rawStatusOutput.value = "normal"
                        DsuStatus.NO_DSU
                    }
                    svc.isEnabled -> {
                        val statusText = privilegeManager.execGsiTool(GsiCommandBuilder.STATUS).getOrDefault("")
                        _rawStatusOutput.value = statusText
                        val detailed = GsiCommandBuilder.parseGsiStatusOutput(statusText)
                        if (detailed == DsuStatus.NO_DSU) DsuStatus.ENABLED_ONESHOT else detailed
                    }
                    else -> {
                        val statusText = privilegeManager.execGsiTool(GsiCommandBuilder.STATUS).getOrDefault("installed")
                        _rawStatusOutput.value = statusText
                        DsuStatus.INSTALLED_PAUSED
                    }
                }
            }.getOrElse {
                queryStatusViaCli()
            }
        } else {
            queryStatusViaCli()
        }
        _dsuStatus.value = parsed

        val profiles = profileDao.getAll().map { it.toDomain() }
        val savedId = preferences.current().lastInstalledProfileId
        val active = profiles.firstOrNull { it.status == ProfileStatus.ACTIVE }
            ?: profiles.firstOrNull { it.id == savedId }
        if (parsed == DsuStatus.NO_DSU) {
            _activeProfile.value = null
            if (active?.status == ProfileStatus.ACTIVE) {
                profileDao.clearAllActive()
            }
            if (savedId.isNotBlank()) {
                preferences.setLastInstalledProfileId("")
            }
        } else {
            _activeProfile.value = active
        }
        parsed
    }

    private suspend fun queryStatusViaCli(): DsuStatus {
        val res = privilegeManager.execGsiTool(GsiCommandBuilder.STATUS)
        return res.fold(
            onSuccess = { out ->
                _rawStatusOutput.value = out
                GsiCommandBuilder.parseGsiStatusOutput(out)
            },
            onFailure = { err ->
                _rawStatusOutput.value = err.message.orEmpty()
                DsuStatus.NO_DSU
            },
        )
    }

    /**
     * Reads the active DSU slot's userdata_gsi.img (READ-ONLY) into the active profile's
     * vault folder before switching slots. Only available in Root mode.
     *
     * Note: Because MoodDSU never writes to `/metadata/vold/metadata_encryption/`,
     * metadata-encrypted userdata restored into a new gsid slot may prompt to re-format
     * inside the guest OS if the host rotated the GSI encryption key.
     */
    suspend fun stashActiveUserdataIfRoot(): Result<File?> = withContext(Dispatchers.IO) {
        if (privilegeManager.state.value.mode != PrivilegeMode.ROOT) {
            return@withContext Result.success(null)
        }
        val currentActive = profileDao.getAll().map { it.toDomain() }
            .firstOrNull { it.status == ProfileStatus.ACTIVE }
            ?: return@withContext Result.success(null)

        val candidates = listOf(
            "/data/gsi/dsu/dsu/userdata_gsi.img",
            "/data/gsi/dsu/userdata_gsi.img",
        )
        val sourcePath = candidates.firstOrNull { path ->
            Shell.cmd("[ -f '$path' ] && echo YES").exec().out.firstOrNull()?.trim() == "YES"
        } ?: return@withContext Result.success(null)

        val sizeBytes = Shell.cmd("stat -c %s '$sourcePath' 2>/dev/null")
            .exec().out.firstOrNull()?.trim()?.toLongOrNull() ?: 0L
        if (sizeBytes <= 0L) return@withContext Result.success(null)

        val spaceCheck = spaceGuard.checkCanAllocate(sizeBytes)
        if (!spaceCheck.allowed) {
            return@withContext Result.failure(IllegalStateException(spaceCheck.message))
        }

        val destFile = vaultStorageManager.userdataRawFile(currentActive)
        PathSafety.assertAllowedWritePath(destFile, vaultStorageManager.allowedRoots)
        val tempFile = PathSafety.assertAllowedWritePath(
            File(destFile.parentFile!!, "${destFile.name}.stash_tmp"),
            vaultStorageManager.allowedRoots,
        )

        _statusMessage.value = "Stashing ${currentActive.name} userdata to vault…"
        // Read-only copy from active DSU slot into MoodDSU's isolated vault directory
        val copyRes = Shell.cmd("cp --sparse=auto '$sourcePath' '${tempFile.absolutePath}'").exec()
        if (!copyRes.isSuccess) {
            VaultStorageManager.cleanupTempFile(tempFile)
            return@withContext Result.failure(
                IllegalStateException("Failed to stash userdata: ${(copyRes.out + copyRes.err).joinToString(" ")}"),
            )
        }
        try {
            VaultStorageManager.finalizeTempFile(tempFile, destFile, "stashed userdata_gsi.img", spaceGuard)
        } catch (e: Exception) {
            VaultStorageManager.cleanupTempFile(tempFile)
            return@withContext Result.failure(e)
        }
        Shell.cmd("chmod 644 '${destFile.absolutePath}'").exec()

        val updated = currentActive.copy(
            uncompressedSizeBytes = destFile.length(),
            status = ProfileStatus.READY,
        )
        profileDao.upsert(com.mooddsu.app.data.local.DsuProfileEntity.fromDomain(updated))
        _statusMessage.value = "Stashed ${currentActive.name}"
        Result.success(destFile)
    }

    /**
     * Installs a profile into Android's native DSU daemon (`gsid`).
     *
     * - Root mode: streams directly into `IDynamicSystemService` (`startInstallation("dsu")`,
     *   `createPartition`, `setAshmem` / `submitFromAshmem`, `closePartition`, `finishInstallation`).
     * - Shizuku mode: launches `com.android.dynsystem.VerificationActivity` with the system image URI
     *   and target userdata size so Android's system DSU app handles installation safely.
     */
    suspend fun installProfile(
        profile: DsuProfile,
        systemImageFile: File,
        userdataImageFile: File?,
        uncompressedSystemSizeBytes: Long = -1L,
        onProgress: (percent: Int, stage: String, bytesProcessed: Long, totalBytes: Long) -> Unit =
            { _, _, _, _ -> },
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val targetUserdataBytes = userdataImageFile?.length()?.takeIf { it > 0L }
            ?: profile.targetUserdataBytes
        val check = spaceGuard.checkCanAllocate(targetUserdataBytes)
        if (!check.allowed) {
            return@withContext Result.failure(IllegalStateException(check.message))
        }

        val mode = privilegeManager.state.value.mode
        return@withContext when (mode) {
            PrivilegeMode.ROOT -> installViaDynamicSystemService(
                profile = profile,
                systemImageFile = systemImageFile,
                userdataImageFile = userdataImageFile,
                userdataSizeBytes = targetUserdataBytes,
                onProgress = onProgress,
            )
            PrivilegeMode.SHIZUKU -> launchSystemDsuInstallerViaShizuku(
                profile = profile,
                dsuPayloadFile = systemImageFile,
                uncompressedSystemSizeBytes = uncompressedSystemSizeBytes,
                userdataSizeBytes = targetUserdataBytes,
                onProgress = onProgress,
            )
            PrivilegeMode.NONE -> Result.failure(
                IllegalStateException("Grant Root (KernelSU/Magisk/APatch) or Shizuku access before installing."),
            )
        }
    }

    private suspend fun installViaDynamicSystemService(
        profile: DsuProfile,
        systemImageFile: File,
        userdataImageFile: File?,
        userdataSizeBytes: Long,
        onProgress: (percent: Int, stage: String, bytesProcessed: Long, totalBytes: Long) -> Unit,
    ): Result<Unit> {
        val svc = privilegeManager.currentService()
            ?: return Result.failure(IllegalStateException("Root privileged service is not bound yet."))

        return try {
            svc.setDynProp()
            if (svc.isInUse) {
                return Result.failure(
                    IllegalStateException("Currently booted inside a DSU guest OS. Reboot back to your host OS first."),
                )
            }
            if (svc.isInstalled) {
                onProgress(2, "Discarding previous DSU slot", 0L, 0L)
                svc.setEnable(false, false)
                svc.remove()
            }
            runCatching { svc.forceStopPackage("com.android.dynsystem") }

            onProgress(5, "Starting gsid session", 0L, 0L)
            check(svc.startInstallation(DEFAULT_DSU_SLOT)) { "gsid startInstallation returned false" }

            // 1. Userdata partition (either stream stashed image or allocate fresh sparse partition)
            if (userdataImageFile != null && userdataImageFile.exists() && userdataImageFile.length() > 0L) {
                val udTotal = userdataImageFile.length()
                onProgress(8, "Restoring userdata", 0L, udTotal)
                streamPartitionImage(
                    svc = svc,
                    partition = "userdata",
                    rawSize = udTotal,
                    inputStream = FileInputStream(userdataImageFile),
                    readOnly = false,
                ) { written, total ->
                    val frac = if (total > 0L) (written.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    val pct = 8 + (frac * 35f).toInt()
                    _progressPercent.value = pct
                    onProgress(pct, "Restoring userdata", written, total)
                }
            } else {
                onProgress(10, "Allocating ${profile.userdataSizeGb} GB userdata", 0L, userdataSizeBytes)
                val rc = svc.createPartition("userdata", userdataSizeBytes, false)
                check(rc == IGsiService.INSTALL_OK) { "gsid failed to create userdata partition (code=$rc)" }
                check(svc.closePartition()) { "gsid failed to close userdata partition" }
                onProgress(20, "Userdata slot ready", userdataSizeBytes, userdataSizeBytes)
            }

            // 2. System partition (unsparses on the fly if Android sparse image)
            val sysTotal = systemImageFile.length()
            onProgress(45, "Installing to DSU", 0L, sysTotal)
            streamPartitionImage(
                svc = svc,
                partition = "system",
                rawSize = sysTotal,
                inputStream = FileInputStream(systemImageFile),
                readOnly = true,
            ) { written, total ->
                val frac = if (total > 0L) (written.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                val pct = 45 + (frac * 50f).toInt()
                _progressPercent.value = pct
                onProgress(pct, "Installing to DSU", written, total)
            }

            onProgress(96, "Finalizing DSU slot", sysTotal, sysTotal)
            check(svc.finishInstallation()) { "gsid finishInstallation returned false" }
            _progressPercent.value = 100
            _dsuStatus.value = DsuStatus.INSTALLED_PAUSED
            profileDao.clearOtherActive(profile.id)
            profileDao.markActive(profile.id, System.currentTimeMillis())
            preferences.setLastInstalledProfileId(profile.id)
            _activeProfile.value = profile.copy(status = ProfileStatus.ACTIVE, lastBootedAt = System.currentTimeMillis())
            onProgress(100, "Installed to DSU", sysTotal, sysTotal)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(tag, "DSU installation failed", e)
            runCatching { svc.abort() }
            Result.failure(e)
        }
    }

    private fun streamPartitionImage(
        svc: com.mooddsu.app.IPrivilegedService,
        partition: String,
        rawSize: Long,
        inputStream: InputStream,
        readOnly: Boolean,
        onBytes: (written: Long, total: Long) -> Unit,
    ) {
        SparseInputStream(BufferedInputStream(inputStream, SHARED_MEM_SIZE)).use { sis ->
            val partitionSize = if (sis.unsparseSize != -1L) sis.unsparseSize else rawSize
            val rc = svc.createPartition(partition, partitionSize, readOnly)
            check(rc == IGsiService.INSTALL_OK) {
                "Failed to create $partition partition in gsid (code=$rc)"
            }
            SharedMemory.create("mooddsu_$partition", SHARED_MEM_SIZE).use { shm ->
                MappedAshmemBuffer(shm.mapReadWrite()).use { mapped ->
                    val fdDup = HiddenApiBypass.invoke(shm.javaClass, shm, "getFdDup") as ParcelFileDescriptor
                    fdDup.use { pfd ->
                        check(svc.setAshmem(pfd, shm.size.toLong())) {
                            "gsid setAshmem failed for $partition"
                        }
                        val readBuf = ByteArray(shm.size)
                        val bb = mapped.buffer ?: error("SharedMemory unmapped")
                        var written = 0L
                        var lastReport = 0L
                        var n: Int
                        while (sis.read(readBuf, 0, readBuf.size).also { n = it } > 0) {
                            bb.position(0)
                            bb.put(readBuf, 0, n)
                            check(svc.submitFromAshmem(n.toLong())) {
                                "gsid submitFromAshmem failed for $partition"
                            }
                            written += n
                            if (partitionSize > 0L && written - lastReport >= PROGRESS_STEP_BYTES) {
                                lastReport = written
                                onBytes(written, partitionSize)
                            }
                        }
                        onBytes(partitionSize, partitionSize)
                    }
                }
            }
            check(svc.closePartition()) { "gsid closePartition failed for $partition" }
        }
    }

    private fun launchSystemDsuInstallerViaShizuku(
        profile: DsuProfile,
        dsuPayloadFile: File,
        uncompressedSystemSizeBytes: Long,
        userdataSizeBytes: Long,
        onProgress: (percent: Int, stage: String, bytesProcessed: Long, totalBytes: Long) -> Unit,
    ): Result<Unit> {
        val svc = privilegeManager.currentService()
            ?: return Result.failure(IllegalStateException("Shizuku privileged service is not bound."))
        return try {
            val payloadSize = dsuPayloadFile.length()
            if (!dsuPayloadFile.exists() || payloadSize <= 0L) {
                return Result.failure(
                    IllegalStateException("DSU payload missing or empty: ${dsuPayloadFile.absolutePath}"),
                )
            }
            // Enforce AOSP DynamicSystemInstallationService contract (matches VegaBobo/DSU-Sideloader):
            // ONLY `.gz` (with KEY_SYSTEM_SIZE = uncompressed raw image bytes) or `.zip` DSU packages.
            // Passing a raw `.img` or `.img.xz` triggers immediate "Install failed".
            if (!GsiCommandBuilder.isSupportedDsuPayloadFile(dsuPayloadFile.name)) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unsupported DSU payload format '${dsuPayloadFile.name}'. Android's DSU service " +
                            "requires a GZIP (.img.gz) image or DSU .zip package, not a raw .img or .img.xz.",
                    ),
                )
            }
            val isGzip = dsuPayloadFile.name.endsWith(".gz", ignoreCase = true)
            if (isGzip) {
                if (!VaultStorageManager.isValidGzipFile(dsuPayloadFile)) {
                    return Result.failure(
                        IllegalStateException("DSU payload is not a valid GZIP file: ${dsuPayloadFile.name}"),
                    )
                }
                if (uncompressedSystemSizeBytes <= 0L) {
                    return Result.failure(
                        IllegalArgumentException(
                            "KEY_SYSTEM_SIZE must be the exact uncompressed byte size (> 0) for .img.gz DSU installs.",
                        ),
                    )
                }
            }
            val keySystemSize = if (isGzip) uncompressedSystemSizeBytes else -1L

            svc.setDynProp()
            runCatching { svc.forceStopPackage("com.android.dynsystem") }

            val primaryRoot = PathSafety.PRIMARY_VAULT_ROOT.trimEnd('/')
            val isAlreadyInPrimaryVault = dsuPayloadFile.canonicalPath.startsWith("$primaryRoot/")

            if (isAlreadyInPrimaryVault) {
                val relPath = dsuPayloadFile.canonicalPath.removePrefix("$primaryRoot/")
                svc.ensureReadableStagingFile(relPath)
                val readableSize = svc.getReadableFileSize(relPath)
                if (readableSize != payloadSize) {
                    return Result.failure(
                        IllegalStateException(
                            "Shizuku (UID 2000) cannot read $relPath (readableSize=$readableSize, expected=$payloadSize)",
                        ),
                    )
                }
                val fileUri = Uri.fromFile(dsuPayloadFile)
                onProgress(85, "Launching DSU installer", payloadSize, payloadSize)
                startVerificationActivity(svc, fileUri, userdataSizeBytes, keySystemSize, grantReadFlag = false)
            } else {
                val contentUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.provider",
                    dsuPayloadFile,
                )
                // Grant READ permission to BOTH com.android.shell (UID 2000) and com.android.dynsystem,
                // then verify UID 2000 actually holds the grant before ever passing content:// to Shizuku.
                val shellGranted = grantAndVerifyUriPermissionForShell(contentUri)
                if (shellGranted) {
                    onProgress(80, "Launching DSU installer", payloadSize, payloadSize)
                    try {
                        startVerificationActivity(svc, contentUri, userdataSizeBytes, keySystemSize, grantReadFlag = true)
                    } catch (e: Exception) {
                        if (!isPermissionDeniedError(e)) throw e
                        Log.w(
                            tag,
                            "UID 2000 rejected content:// URI even after grant (${e.javaClass.simpleName}: ${e.message}); staging to $primaryRoot/staging/",
                            e,
                        )
                        stageAndLaunchViaFileUri(svc, profile, dsuPayloadFile, keySystemSize, userdataSizeBytes, primaryRoot, onProgress)
                    }
                } else {
                    Log.w(
                        tag,
                        "UID 2000 does not hold verified grant for $contentUri; skipping content:// and staging under $primaryRoot/staging/",
                    )
                    stageAndLaunchViaFileUri(svc, profile, dsuPayloadFile, keySystemSize, userdataSizeBytes, primaryRoot, onProgress)
                }
            }

            _statusMessage.value = "Follow the Android DSU notification to finish installing ${profile.name}."
            onProgress(100, "Opened DSU installer", payloadSize, payloadSize)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(tag, "Shizuku DSU handoff failed: ${e.javaClass.simpleName}: ${e.message}", e)
            Result.failure(e)
        }
    }

    private fun stageAndLaunchViaFileUri(
        svc: com.mooddsu.app.IPrivilegedService,
        profile: DsuProfile,
        dsuPayloadFile: File,
        keySystemSize: Long,
        userdataSizeBytes: Long,
        primaryRoot: String,
        onProgress: (percent: Int, stage: String, bytesProcessed: Long, totalBytes: Long) -> Unit,
    ) {
        val payloadSize = dsuPayloadFile.length()
        val stagedFileName = when {
            dsuPayloadFile.name.endsWith(".gz", ignoreCase = true) -> VaultStorageManager.SYSTEM_GZ_NAME
            dsuPayloadFile.name.endsWith(".zip", ignoreCase = true) -> "system.zip"
            else -> VaultStorageManager.SYSTEM_RAW_NAME
        }
        val spaceCheck = spaceGuard.checkCanAllocate(payloadSize)
        if (!spaceCheck.allowed) {
            throw IllegalStateException("Cannot stage payload for Shizuku (UID 2000): ${spaceCheck.message}")
        }
        onProgress(60, "Staging for Shizuku", 0L, payloadSize)
        progressTracker.update(profile.id, "Staging for Shizuku", 60, 0L, payloadSize)

        val staged = ParcelFileDescriptor.open(dsuPayloadFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            svc.stageSystemImageFromFd(profile.id, stagedFileName, pfd, payloadSize)
        }
        if (!staged) {
            throw IllegalStateException(
                "Failed to stage ${dsuPayloadFile.name} into $primaryRoot/staging/${profile.id}/$stagedFileName for Shizuku (UID 2000)",
            )
        }

        val relPath = "staging/${profile.id}/$stagedFileName"
        val verifiedSize = svc.getReadableFileSize(relPath)
        if (verifiedSize != payloadSize) {
            throw IllegalStateException(
                "Staged payload size verification failed for UID 2000 at $primaryRoot/$relPath " +
                    "(readableSize=$verifiedSize, expected=$payloadSize)",
            )
        }

        val stagedFile = File("$primaryRoot/$relPath")
        onProgress(90, "Launching DSU installer", payloadSize, payloadSize)
        startVerificationActivity(
            svc = svc,
            uri = Uri.fromFile(stagedFile),
            userdataSizeBytes = userdataSizeBytes,
            keySystemSizeBytes = keySystemSize,
            grantReadFlag = false,
        )
    }

    private fun grantAndVerifyUriPermissionForShell(contentUri: Uri): Boolean {
        val packages = listOf("com.android.shell", "com.android.dynsystem")
        for (pkg in packages) {
            runCatching {
                context.grantUriPermission(pkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                Log.i(tag, "Granted READ URI permission to $pkg for $contentUri")
            }.onFailure {
                Log.w(tag, "grantUriPermission failed for $pkg: ${it.message}")
            }
        }
        val uid2000Status = runCatching {
            context.checkUriPermission(
                contentUri,
                /* pid = */ 0,
                /* uid = */ SHELL_UID,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }.getOrDefault(PackageManager.PERMISSION_DENIED)
        val granted = uid2000Status == PackageManager.PERMISSION_GRANTED
        Log.i(tag, "checkUriPermission(uid=$SHELL_UID, uri=$contentUri) -> granted=$granted (code=$uid2000Status)")
        return granted
    }

    private fun startVerificationActivity(
        svc: com.mooddsu.app.IPrivilegedService,
        uri: Uri,
        userdataSizeBytes: Long,
        keySystemSizeBytes: Long,
        grantReadFlag: Boolean,
    ) {
        val intent = Intent("android.os.image.action.START_INSTALL").apply {
            setClassName("com.android.dynsystem", "com.android.dynsystem.VerificationActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (grantReadFlag) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("system_image", uri)
            }
            data = uri
            putExtra("KEY_USERDATA_SIZE", userdataSizeBytes)
            if (keySystemSizeBytes > 0L) {
                putExtra("KEY_SYSTEM_SIZE", keySystemSizeBytes)
            }
        }
        Log.i(
            tag,
            "Equivalent cmd: ${GsiCommandBuilder.buildVerificationCmdline(uri.toString(), userdataSizeBytes, keySystemSizeBytes)}",
        )
        svc.startActivity(intent)
    }

    /** Safe default: single-boot / one-shot (`gsi_tool enable -s`, `oneShot = true`). */
    suspend fun enableOneShot(): Result<Unit> = enable(sticky = false)

    /** Explicit sticky mode (`gsi_tool enable`, `oneShot = false`). Only after confirmation dialog! */
    suspend fun enableSticky(): Result<Unit> = enable(sticky = true)

    suspend fun enable(sticky: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = privilegeManager.currentService()
        val ok = if (svc != null && privilegeManager.state.value.mode == PrivilegeMode.ROOT) {
            runCatching { svc.setEnable(true, !sticky) }.getOrDefault(false)
        } else {
            false
        }
        val result = if (ok) {
            Result.success("enabled")
        } else {
            privilegeManager.execGsiTool(GsiCommandBuilder.enableArgs(sticky))
        }
        result.fold(
            onSuccess = {
                _dsuStatus.value = if (sticky) DsuStatus.ENABLED_STICKY else DsuStatus.ENABLED_ONESHOT
                _statusMessage.value = if (sticky) {
                    "DSU enabled in STICKY mode (run `gsi_tool disable` or Discard to return)"
                } else {
                    "DSU enabled for ONE-SHOT boot (next reboot returns to your host OS)"
                }
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) },
        )
    }

    suspend fun disable(): Result<Unit> = withContext(Dispatchers.IO) {
        val res = privilegeManager.execGsiTool(GsiCommandBuilder.DISABLE)
        res.fold(
            onSuccess = {
                _dsuStatus.value = DsuStatus.INSTALLED_PAUSED
                _statusMessage.value = "DSU disabled — next reboot stays on your host OS."
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) },
        )
    }

    /**
     * Enables the already-installed DSU guest OS (one-shot `-s` safe default unless sticky ON)
     * and immediately reboots via `svc power reboot` without reinstalling or wiping userdata.
     */
    suspend fun resumeAndReboot(sticky: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val currentStatus = refreshStatus()
        if (!currentStatus.hasInstalledDsu) {
            return@withContext Result.failure(
                IllegalStateException("No installed DSU guest OS found (gsi_tool status reported normal)."),
            )
        }
        val enableRes = enable(sticky = sticky)
        if (enableRes.isFailure) {
            return@withContext enableRes
        }
        privilegeManager.requestReboot()
    }

    suspend fun discard(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = privilegeManager.currentService()
        val removed = if (svc != null && privilegeManager.state.value.mode == PrivilegeMode.ROOT) {
            runCatching { svc.remove() }.getOrDefault(false)
        } else {
            false
        }
        val res = if (removed) Result.success("wiped") else privilegeManager.execGsiTool(GsiCommandBuilder.WIPE)
        res.fold(
            onSuccess = {
                _dsuStatus.value = DsuStatus.NO_DSU
                _rawStatusOutput.value = "normal"
                _activeProfile.value = null
                profileDao.clearAllActive()
                preferences.setLastInstalledProfileId("")
                _statusMessage.value = "Active DSU slot deleted."
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) },
        )
    }

    suspend fun rebootDevice(): Result<Unit> = privilegeManager.requestReboot()

    companion object {
        const val DEFAULT_DSU_SLOT = "dsu"
        const val SHELL_UID = 2000
        private const val SHARED_MEM_SIZE = 524288 // 512 KiB
        private const val PROGRESS_STEP_BYTES = 16L * 1024L * 1024L

        fun isPermissionDeniedError(throwable: Throwable): Boolean {
            if (throwable is SecurityException) return true
            val msg = generateSequence(throwable) { it.cause }
                .mapNotNull { it.message }
                .joinToString(" ")
                .lowercase(Locale.ROOT)
            return msg.contains("does not have permission") ||
                msg.contains("permission denied") ||
                msg.contains("securityexception") ||
                msg.contains("uid 2000")
        }
    }
}
