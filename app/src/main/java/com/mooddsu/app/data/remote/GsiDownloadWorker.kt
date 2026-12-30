package com.mooddsu.app.data.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mooddsu.app.MoodDsuApplication
import com.mooddsu.app.R
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.VaultStorageManager
import com.mooddsu.app.data.model.ProfileStatus
import com.mooddsu.app.data.model.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * WorkManager foreground worker streaming a GSI asset directly into the profile's
 * isolated vault directory with SpaceGuard pre-check and HTTP Range resume support.
 */
class GsiDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val profileId = inputData.getString(KEY_PROFILE_ID) ?: return@withContext Result.failure()
        val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL) ?: return@withContext Result.failure()
        val expectedBytes = inputData.getLong(KEY_EXPECTED_BYTES, 0L)
        val assetName = inputData.getString(KEY_ASSET_NAME) ?: "system.img.xz"

        val app = applicationContext as MoodDsuApplication
        val container = app.container
        val profileDao = container.database.profileDao()
        val profileEntity = profileDao.getById(profileId) ?: return@withContext Result.failure()
        val profile = profileEntity.toDomain()

        // Guard free space before downloading (reserve 15 GB for host OS)
        val estimateBytes = expectedBytes.coerceAtLeast(1500L * 1024L * 1024L)
        val spaceCheck = container.spaceGuard.checkCanAllocate(estimateBytes)
        if (!spaceCheck.allowed) {
            profileDao.updateStatus(profileId, ProfileStatus.ERROR.name, spaceCheck.message)
            return@withContext Result.failure(
                Data.Builder().putString(KEY_ERROR, spaceCheck.message).build(),
            )
        }

        val targetFileName = if (assetName.endsWith(".img.xz", ignoreCase = true)) {
            VaultStorageManager.SYSTEM_XZ_NAME
        } else {
            VaultStorageManager.SYSTEM_RAW_NAME
        }
        val dir = container.vaultStorageManager.profileDir(profileId, profile.vaultDirPath)
        val destFile = PathSafety.assertAllowedWritePath(
            File(dir, targetFileName),
            container.vaultStorageManager.allowedRoots,
        )
        val partFile = PathSafety.assertAllowedWritePath(
            File(dir, "$targetFileName.part"),
            container.vaultStorageManager.allowedRoots,
        )

        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        profileDao.updateProgress(profileId, ProfileStatus.DOWNLOADING.name, 0)
        container.progressTracker.update(profileId, "Downloading", 0, existingBytes, expectedBytes)
        setForeground(createForegroundInfo(profile.name, 0, "Starting download…"))

        try {
            val reqBuilder = Request.Builder().url(downloadUrl).get()
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val response = container.gitHubRepository.okHttpClient.newCall(reqBuilder.build()).execute()
            response.use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    val msg = "Download failed: HTTP ${resp.code}"
                    profileDao.updateStatus(profileId, ProfileStatus.ERROR.name, msg)
                    return@withContext Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
                }

                val body = resp.body ?: run {
                    val msg = "Empty HTTP response body"
                    profileDao.updateStatus(profileId, ProfileStatus.ERROR.name, msg)
                    return@withContext Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
                }

                val isResumed = resp.code == 206 && existingBytes > 0L
                val totalBytes = if (isResumed) {
                    existingBytes + body.contentLength().coerceAtLeast(0L)
                } else {
                    body.contentLength().takeIf { it > 0L } ?: expectedBytes
                }

                var downloaded = if (isResumed) existingBytes else 0L
                var lastPct = -1
                var lastNotifyMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile, isResumed).use { output ->
                        val buffer = ByteArray(1 shl 16)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            if (isStopped) {
                                return@withContext Result.retry()
                            }
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                val now = System.currentTimeMillis()
                                if (pct != lastPct && now - lastNotifyMs >= 300L) {
                                    lastPct = pct
                                    lastNotifyMs = now
                                    profileDao.updateProgress(profileId, ProfileStatus.DOWNLOADING.name, pct)
                                    container.progressTracker.update(profileId, "Downloading", pct, downloaded, totalBytes)
                                    setForeground(
                                        createForegroundInfo(
                                            profile.name,
                                            pct,
                                            "${formatBytes(downloaded)} / ${formatBytes(totalBytes)}",
                                        ),
                                    )
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }

            VaultStorageManager.finalizeTempFile(
                tempFile = partFile,
                destFile = destFile,
                label = "downloaded $targetFileName",
                spaceGuard = container.spaceGuard,
            )

            profileDao.upsert(
                profileEntity.copy(
                    status = ProfileStatus.READY.name,
                    vaultDirPath = dir.absolutePath,
                    systemImageName = targetFileName,
                    systemSizeBytes = destFile.length(),
                    downloadProgress = 100,
                    errorMessage = null,
                ),
            )
            Result.success()
        } catch (e: Exception) {
            val msg = e.message ?: "Download interrupted"
            profileDao.updateStatus(profileId, ProfileStatus.ERROR.name, msg)
            Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        } finally {
            container.progressTracker.clear(profileId)
        }
    }

    private fun createForegroundInfo(title: String, percent: Int, text: String): ForegroundInfo {
        ensureChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $title")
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
                    applicationContext.getString(R.string.notif_channel_downloads),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "mooddsu_downloads"
        const val NOTIF_ID = 4101
        const val KEY_PROFILE_ID = "profile_id"
        const val KEY_DOWNLOAD_URL = "download_url"
        const val KEY_EXPECTED_BYTES = "expected_bytes"
        const val KEY_ASSET_NAME = "asset_name"
        const val KEY_ERROR = "error"

        fun enqueue(
            context: Context,
            profileId: String,
            downloadUrl: String,
            expectedBytes: Long,
            assetName: String,
        ) {
            val request = OneTimeWorkRequestBuilder<GsiDownloadWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_PROFILE_ID, profileId)
                        .putString(KEY_DOWNLOAD_URL, downloadUrl)
                        .putLong(KEY_EXPECTED_BYTES, expectedBytes)
                        .putString(KEY_ASSET_NAME, assetName)
                        .build(),
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "download_$profileId",
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
