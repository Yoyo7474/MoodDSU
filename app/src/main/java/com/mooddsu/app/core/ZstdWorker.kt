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
import com.mooddsu.app.data.local.DsuProfileEntity
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.VaultStorageManager
import com.mooddsu.app.data.model.ProfileStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * WorkManager background worker performing multithreaded zstd compression and decompression
 * for inactive guest OS userdata images.
 *
 * SAFETY:
 * - Compression always verifies archive integrity (`verifyArchive`, equivalent to `zstd -t`)
 *   BEFORE deleting the uncompressed `userdata_gsi.img`.
 * - Decompression runs `SpaceGuard.checkCanAllocate(targetUncompressedBytes)` (15 GiB reserve)
 *   BEFORE writing a single byte.
 */
class ZstdWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val profileId = inputData.getString(KEY_PROFILE_ID) ?: return@withContext Result.failure()
        val action = inputData.getString(KEY_ACTION) ?: ACTION_COMPRESS
        val level = inputData.getInt(KEY_LEVEL, 3).coerceIn(1, 9)

        val app = applicationContext as MoodDsuApplication
        val container = app.container
        val dao = container.database.profileDao()
        val entity = dao.getById(profileId) ?: return@withContext Result.failure()
        val profile = entity.toDomain()

        return@withContext when (action) {
            ACTION_COMPRESS -> runCompress(container, dao, entity, profile, level)
            ACTION_DECOMPRESS -> runDecompress(container, dao, entity, profile)
            else -> Result.failure()
        }
    }

    private suspend fun runCompress(
        container: com.mooddsu.app.AppContainer,
        dao: com.mooddsu.app.data.local.DsuProfileDao,
        entity: DsuProfileEntity,
        profile: com.mooddsu.app.data.model.DsuProfile,
        level: Int,
    ): Result {
        if (profile.status == ProfileStatus.ACTIVE) {
            val msg = "Cannot compress an active DSU profile while it is loaded in gsid."
            return Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        }

        val rawFile = container.vaultStorageManager.userdataRawFile(profile)
        if (!rawFile.exists() || rawFile.length() == 0L) {
            val msg = "No uncompressed userdata_gsi.img found in vault for ${profile.name}."
            dao.updateStatus(profile.id, ProfileStatus.ERROR.name, msg)
            return Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        }

        // Guard temporary archive space (worst case ~25% of raw, minimum 512 MiB headroom)
        val estimatedTempBytes = maxOf(rawFile.length() / 4L, 512L * 1024L * 1024L)
        val spaceCheck = container.spaceGuard.checkCanAllocate(estimatedTempBytes)
        if (!spaceCheck.allowed) {
            dao.updateStatus(profile.id, ProfileStatus.ERROR.name, spaceCheck.message)
            return Result.failure(Data.Builder().putString(KEY_ERROR, spaceCheck.message).build())
        }

        val archiveFile = container.vaultStorageManager.userdataZstFile(profile)
        val tempArchive = PathSafety.assertAllowedWritePath(
            File(archiveFile.parentFile!!, "${archiveFile.name}.tmp"),
            container.vaultStorageManager.allowedRoots,
        )

        dao.updateProgress(profile.id, ProfileStatus.COMPRESSING.name, 0)
        container.progressTracker.update(profile.id, "Compressing", 0, 0L, rawFile.length())
        setForeground(createForegroundInfo("Compressing ${profile.name}", 0))

        return try {
            val uncompressedBytes = rawFile.length()
            ZstdEngine.compressFile(
                source = rawFile,
                destination = tempArchive,
                level = level,
                isCancelled = { isStopped },
            ) { pct ->
                val scaled = (pct * 0.8f).toInt()
                container.progressTracker.update(
                    profile.id,
                    "Compressing",
                    scaled,
                    (uncompressedBytes * pct) / 100L,
                    uncompressedBytes,
                )
                setForegroundAsync(createForegroundInfo("Compressing ${profile.name} ($scaled%)", scaled))
            }

            container.progressTracker.update(profile.id, "Verifying archive", 80, 0L, tempArchive.length())
            setForeground(createForegroundInfo("Verifying ${profile.name} archive…", 85))
            val valid = ZstdEngine.verifyArchive(
                archive = tempArchive,
                isCancelled = { isStopped },
            ) { pct ->
                val scaled = 80 + (pct * 0.2f).toInt()
                container.progressTracker.update(
                    profile.id,
                    "Verifying archive",
                    scaled,
                    (tempArchive.length() * pct) / 100L,
                    tempArchive.length(),
                )
                setForegroundAsync(createForegroundInfo("Verifying integrity ($scaled%)", scaled))
            }

            if (!valid) {
                tempArchive.delete()
                val msg = "Archive integrity check (zstd -t) failed — original userdata_gsi.img kept untouched."
                dao.updateStatus(profile.id, ProfileStatus.ERROR.name, msg)
                return Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
            }

            VaultStorageManager.finalizeTempFile(
                tempFile = tempArchive,
                destFile = archiveFile,
                label = "compressed userdata_gsi.img.zst",
                spaceGuard = container.spaceGuard,
            )

            // Safe to delete raw image ONLY after full integrity check passed
            PathSafety.assertAllowedWritePath(rawFile, container.vaultStorageManager.allowedRoots)
            rawFile.delete()

            dao.upsert(
                entity.copy(
                    status = ProfileStatus.COMPRESSED.name,
                    uncompressedSizeBytes = uncompressedBytes,
                    compressedSizeBytes = archiveFile.length(),
                    compressionLevel = level,
                    downloadProgress = 100,
                    errorMessage = null,
                ),
            )
            Result.success()
        } catch (e: Exception) {
            VaultStorageManager.cleanupTempFile(tempArchive)
            val msg = e.message ?: "Compression failed"
            dao.updateStatus(profile.id, ProfileStatus.READY.name, msg)
            Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        } finally {
            container.progressTracker.clear(profile.id)
        }
    }

    private suspend fun runDecompress(
        container: com.mooddsu.app.AppContainer,
        dao: com.mooddsu.app.data.local.DsuProfileDao,
        entity: DsuProfileEntity,
        profile: com.mooddsu.app.data.model.DsuProfile,
    ): Result {
        val archiveFile = container.vaultStorageManager.userdataZstFile(profile)
        if (!archiveFile.exists()) {
            val msg = "No userdata_gsi.img.zst archive found for ${profile.name}."
            dao.updateStatus(profile.id, ProfileStatus.ERROR.name, msg)
            return Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        }

        val targetBytes = profile.uncompressedSizeBytes.takeIf { it > 0L } ?: profile.targetUserdataBytes
        val spaceCheck = container.spaceGuard.checkCanAllocate(targetBytes)
        if (!spaceCheck.allowed) {
            dao.updateStatus(profile.id, ProfileStatus.COMPRESSED.name, spaceCheck.message)
            return Result.failure(Data.Builder().putString(KEY_ERROR, spaceCheck.message).build())
        }

        val rawFile = container.vaultStorageManager.userdataRawFile(profile)
        val tempRaw = PathSafety.assertAllowedWritePath(
            File(rawFile.parentFile!!, "${rawFile.name}.tmp"),
            container.vaultStorageManager.allowedRoots,
        )

        dao.updateProgress(profile.id, ProfileStatus.DECOMPRESSING.name, 0)
        container.progressTracker.update(profile.id, "Decompressing", 0, 0L, archiveFile.length())
        setForeground(createForegroundInfo("Decompressing ${profile.name}", 0))

        return try {
            val archiveLen = archiveFile.length()
            ZstdEngine.decompressFile(
                archive = archiveFile,
                destination = tempRaw,
                isCancelled = { isStopped },
            ) { pct ->
                container.progressTracker.update(
                    profile.id,
                    "Decompressing",
                    pct,
                    (archiveLen * pct) / 100L,
                    archiveLen,
                )
                setForegroundAsync(createForegroundInfo("Decompressing ${profile.name} ($pct%)", pct))
            }
            VaultStorageManager.finalizeTempFile(
                tempFile = tempRaw,
                destFile = rawFile,
                label = "decompressed userdata_gsi.img",
                spaceGuard = container.spaceGuard,
            )

            PathSafety.assertAllowedWritePath(archiveFile, container.vaultStorageManager.allowedRoots)
            archiveFile.delete()

            dao.upsert(
                entity.copy(
                    status = ProfileStatus.READY.name,
                    uncompressedSizeBytes = rawFile.length(),
                    compressedSizeBytes = 0L,
                    downloadProgress = 100,
                    errorMessage = null,
                ),
            )
            Result.success()
        } catch (e: Exception) {
            VaultStorageManager.cleanupTempFile(tempRaw)
            val msg = e.message ?: "Decompression failed"
            dao.updateStatus(profile.id, ProfileStatus.COMPRESSED.name, msg)
            Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        } finally {
            container.progressTracker.clear(profile.id)
        }
    }

    private fun createForegroundInfo(title: String, percent: Int): ForegroundInfo {
        ensureChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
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
                    applicationContext.getString(R.string.notif_channel_compression),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "mooddsu_compression"
        const val NOTIF_ID = 4201
        const val KEY_PROFILE_ID = "profile_id"
        const val KEY_ACTION = "action"
        const val KEY_LEVEL = "level"
        const val KEY_ERROR = "error"
        const val ACTION_COMPRESS = "compress"
        const val ACTION_DECOMPRESS = "decompress"

        fun enqueueCompress(context: Context, profileId: String, level: Int) {
            enqueue(context, profileId, ACTION_COMPRESS, level)
        }

        fun enqueueDecompress(context: Context, profileId: String) {
            enqueue(context, profileId, ACTION_DECOMPRESS, 3)
        }

        private fun enqueue(context: Context, profileId: String, action: String, level: Int) {
            val req = OneTimeWorkRequestBuilder<ZstdWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_PROFILE_ID, profileId)
                        .putString(KEY_ACTION, action)
                        .putInt(KEY_LEVEL, level)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "zstd_$profileId",
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}
