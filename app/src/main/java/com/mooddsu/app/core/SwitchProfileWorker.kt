package com.mooddsu.app.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mooddsu.app.MoodDsuApplication
import com.mooddsu.app.R
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.VaultStorageManager
import com.mooddsu.app.data.model.ProfileStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Orchestrates the full profile switch flow safely in the background:
 * 1. SpaceGuard.ensureCanAllocate(targetUncompressedBytes) — reserve >= 15 GiB for host OS.
 * 2. If another profile is active in gsid and Root is available, stash its userdata back to its vault.
 * 3. Decompress the selected profile's userdata_gsi.img.zst -> userdata_gsi.img (if compressed).
 * 4. Extract system.img.xz -> system_gsi.img (if not already extracted).
 * 5. Register system + userdata images with GsiController (`gsid`).
 * 6. Enable boot mode: one-shot (`gsi_tool enable -s`) by default, sticky ONLY when explicitly toggled.
 */
class SwitchProfileWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val profileId = inputData.getString(KEY_PROFILE_ID) ?: return@withContext Result.failure()
        val sticky = inputData.getBoolean(KEY_STICKY, false)
        val wipeExistingFirst = inputData.getBoolean(KEY_WIPE_EXISTING, false)

        val app = applicationContext as MoodDsuApplication
        val container = app.container
        val dao = container.database.profileDao()
        val entity = dao.getById(profileId) ?: return@withContext Result.failure()
        val profile = entity.toDomain()

        val tracker = container.progressTracker
        fun report(stage: String, percent: Int, bytesProcessed: Long = 0L, totalBytes: Long = 0L) {
            val clamped = percent.coerceIn(0, 100)
            tracker.update(profile.id, stage, clamped, bytesProcessed, totalBytes)
            val notifText = if (totalBytes > 0L && bytesProcessed > 0L) {
                "$stage $clamped% (${com.mooddsu.app.data.model.formatBytes(bytesProcessed)} / ${com.mooddsu.app.data.model.formatBytes(totalBytes)})"
            } else {
                "$stage $clamped%"
            }
            setForegroundAsync(createForegroundInfo(notifText, clamped))
        }

        setForeground(createForegroundInfo("Checking space…", 2))
        tracker.update(profile.id, "Checking space", 2)

        try {
            // Step 1: SpaceGuard check before any write or allocation
            val targetUncompressedBytes = profile.uncompressedSizeBytes.takeIf { it > 0L }
                ?: profile.targetUserdataBytes
            container.spaceGuard.ensureCanAllocate(targetUncompressedBytes)

            // Step 2: Hard safety lock against accidental wipes + Root userdata stash
            report("Checking active DSU", 6)
            val currentDsu = container.gsiController.refreshStatus()
            val stashRes = container.gsiController.stashActiveUserdataIfRoot()
            if (stashRes.isFailure) {
                throw stashRes.exceptionOrNull() ?: IllegalStateException("Failed to stash active profile")
            }

            if (currentDsu.hasInstalledDsu) {
                if (!wipeExistingFirst) {
                    throw IllegalStateException(
                        "Safety lock: an existing DSU guest OS is already installed. " +
                            "Use 'Install Fresh (Wipes Old)' and confirm before overwriting it.",
                    )
                }
                report("Wiping old DSU slot", 8)
                val wipeRes = container.gsiController.discard()
                if (wipeRes.isFailure) {
                    throw wipeRes.exceptionOrNull() ?: IllegalStateException("gsi_tool wipe failed")
                }
            }

            // Step 3: Decompress userdata_gsi.img.zst if present
            val userdataRaw = container.vaultStorageManager.userdataRawFile(profile)
            val userdataZst = container.vaultStorageManager.userdataZstFile(profile)
            if (userdataZst.exists() && !userdataRaw.exists()) {
                val zstTotal = userdataZst.length()
                dao.updateProgress(profile.id, ProfileStatus.DECOMPRESSING.name, 0)
                val tempRaw = PathSafety.assertAllowedWritePath(
                    File(userdataRaw.parentFile!!, "${userdataRaw.name}.${System.nanoTime()}.tmp"),
                    container.vaultStorageManager.allowedRoots,
                )
                try {
                    ZstdEngine.decompressFile(
                        archive = userdataZst,
                        destination = tempRaw,
                        isCancelled = { isStopped },
                    ) { pct ->
                        val scaled = 10 + (pct * 0.25f).toInt()
                        val approxBytes = (zstTotal * pct) / 100L
                        report("Decompressing userdata", scaled, approxBytes, zstTotal)
                    }
                    VaultStorageManager.finalizeTempFile(
                        tempFile = tempRaw,
                        destFile = userdataRaw,
                        label = "decompressed userdata_gsi.img",
                        spaceGuard = container.spaceGuard,
                    )
                    userdataZst.delete()
                } catch (e: Exception) {
                    VaultStorageManager.cleanupTempFile(tempRaw)
                    throw e
                }
            }

            // Step 4 & 5: Prepare payload per privilege mode:
            // - Root mode: streams raw system_gsi.img directly into IDynamicSystemService (no gzip needed).
            // - Shizuku mode: AOSP com.android.dynsystem requires `.img.gz` + exact uncompressed KEY_SYSTEM_SIZE
            //   (matching VegaBobo/DSU-Sideloader's prepareImage() contract). Raw .img causes immediate "Install failed".
            val isShizukuMode = container.privilegeManager.state.value.mode == PrivilegeMode.SHIZUKU
            val existingGz = container.vaultStorageManager.systemGzFile(profile)
            val savedLogicalSize = container.vaultStorageManager.readSavedLogicalSystemSize(profile)

            val (installPayloadFile, keySystemSizeBytes) = if (
                isShizukuMode &&
                VaultStorageManager.isValidGzipFile(existingGz) &&
                savedLogicalSize > 0L
            ) {
                report("Using packed DSU gzip", 60, savedLogicalSize, savedLogicalSize)
                existingGz to savedLogicalSize
            } else {
                val existingRaw = container.vaultStorageManager.systemRawFile(profile)
                val rawSystemFile = if (existingRaw.exists() && existingRaw.length() > 0L) {
                    report("Using extracted image", 50, existingRaw.length(), existingRaw.length())
                    existingRaw
                } else {
                    val sysFile = container.vaultStorageManager.resolveSystemFile(profile)
                        ?: throw IllegalStateException("Missing system image in vault for ${profile.name}")
                    if (sysFile.name.endsWith(".xz", ignoreCase = true)) {
                        dao.updateProgress(profile.id, ProfileStatus.EXTRACTING.name, 0)
                        report("Extracting", 0, 0L, sysFile.length())
                        container.vaultStorageManager.extractSystemXz(
                            archiveFile = sysFile,
                            profile = profile,
                            isCancelled = { isStopped },
                        ) { pct, compressedRead, totalArchiveBytes, _ ->
                            report("Extracting", pct, compressedRead, totalArchiveBytes)
                        }
                    } else {
                        sysFile
                    }
                }

                if (isShizukuMode) {
                    dao.updateProgress(profile.id, ProfileStatus.INSTALLING.name, 0)
                    report("Packing DSU gzip", 0, 0L, rawSystemFile.length())
                    container.vaultStorageManager.packSystemToGzip(
                        rawSystemFile = rawSystemFile,
                        profile = profile,
                        isCancelled = { isStopped },
                    ) { pct, processed, total ->
                        report("Packing DSU gzip", pct, processed, total)
                    }
                } else {
                    rawSystemFile to VaultStorageManager.detectLogicalSystemSize(rawSystemFile)
                }
            }

            // Step 5: Hand images to GsiController (gsid / Shizuku VerificationActivity)
            dao.updateProgress(profile.id, ProfileStatus.INSTALLING.name, 0)
            val installRes = container.gsiController.installProfile(
                profile = profile,
                systemImageFile = installPayloadFile,
                userdataImageFile = userdataRaw.takeIf { it.exists() && it.length() > 0L },
                uncompressedSystemSizeBytes = keySystemSizeBytes,
            ) { pct, stage, bytesProcessed, totalBytes ->
                report(stage, pct, bytesProcessed, totalBytes)
            }
            if (installRes.isFailure) {
                throw installRes.exceptionOrNull() ?: IllegalStateException("DSU install failed")
            }

            // Step 6: Enable DSU in safe one-shot mode unless sticky was explicitly confirmed
            if (container.privilegeManager.state.value.mode == PrivilegeMode.ROOT) {
                report("Enabling DSU", 98)
                val enableRes = container.gsiController.enable(sticky = sticky)
                if (enableRes.isFailure) {
                    throw enableRes.exceptionOrNull() ?: IllegalStateException("Failed to enable DSU")
                }
            } else {
                // Record which profile owns the DSU slot once VerificationActivity finishes.
                container.preferences.setLastInstalledProfileId(profile.id)
                dao.updateProgress(profile.id, ProfileStatus.READY.name, 100)
                dao.updateStatus(profile.id, ProfileStatus.READY.name, null)
            }

            Result.success(
                Data.Builder()
                    .putString(KEY_PROFILE_ID, profileId)
                    .putBoolean(KEY_STICKY, sticky)
                    .build(),
            )
        } catch (e: Exception) {
            val rootCause = generateSequence<Throwable>(e) { it.cause }.last()
            val msg = if (rootCause !== e && !rootCause.message.isNullOrBlank() && e.message?.contains(rootCause.message!!) != true) {
                "${e.message ?: e.javaClass.simpleName} (${rootCause.javaClass.simpleName}: ${rootCause.message})"
            } else {
                e.message ?: "${e.javaClass.simpleName}: Profile switch failed"
            }
            dao.updateStatus(profile.id, ProfileStatus.ERROR.name, msg)
            Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        } finally {
            tracker.clear(profile.id)
        }
    }

    private fun createForegroundInfo(text: String, percent: Int): ForegroundInfo {
        ensureChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("MoodDSU Switch")
            .setContentText(text)
            .setProgress(100, percent, percent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    applicationContext.getString(R.string.notif_channel_switch),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "mooddsu_switch"
        const val NOTIF_ID = 4301
        const val KEY_PROFILE_ID = "profile_id"
        const val KEY_STICKY = "sticky"
        const val KEY_WIPE_EXISTING = "wipe_existing_first"
        const val KEY_ERROR = "error"

        fun enqueue(context: Context, profileId: String, sticky: Boolean, wipeExistingFirst: Boolean = false) {
            val req = OneTimeWorkRequestBuilder<SwitchProfileWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_PROFILE_ID, profileId)
                        .putBoolean(KEY_STICKY, sticky)
                        .putBoolean(KEY_WIPE_EXISTING, wipeExistingFirst)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "switch_active_profile",
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}
