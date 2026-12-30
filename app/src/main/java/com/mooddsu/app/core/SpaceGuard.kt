package com.mooddsu.app.core

import android.content.Context
import android.os.StatFs
import com.mooddsu.app.data.model.formatBytes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class StorageSnapshot(
    val totalBytes: Long,
    val availableBytes: Long,
    val reserveBytes: Long = SpaceGuard.MIN_HOST_RESERVE_BYTES,
) {
    val usedBytes: Long
        get() = (totalBytes - availableBytes).coerceAtLeast(0L)

    val safeHeadroomBytes: Long
        get() = (availableBytes - reserveBytes).coerceAtLeast(0L)

    val isBelowReserve: Boolean
        get() = availableBytes < reserveBytes

    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val reserveFractionFromEnd: Float
        get() = if (totalBytes > 0L) (reserveBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class SpaceCheckResult(
    val allowed: Boolean,
    val availableBytes: Long,
    val requiredBytes: Long,
    val remainingAfterBytes: Long,
    val reserveBytes: Long,
    val message: String,
)

/**
 * Hard free-space safety guard querying /data via StatFs.
 * Blocks downloading, importing, decompressing, or allocating any userdata_gsi.img
 * if less than 15 GiB would remain free for your host OS.
 */
class SpaceGuard(private val context: Context) {

    private val _storageSnapshot = MutableStateFlow(readSnapshot())
    val storageSnapshot: StateFlow<StorageSnapshot> = _storageSnapshot.asStateFlow()

    fun refresh(): StorageSnapshot {
        return readSnapshot().also { _storageSnapshot.value = it }
    }

    fun availableDataBytes(): Long = readSnapshot().availableBytes

    fun checkCanAllocate(requiredBytes: Long): SpaceCheckResult {
        val snapshot = refresh()
        return evaluateSpace(
            availableBytes = snapshot.availableBytes,
            requiredBytes = requiredBytes,
            reserveBytes = MIN_HOST_RESERVE_BYTES,
        )
    }

    @Throws(IllegalStateException::class)
    fun ensureCanAllocate(requiredBytes: Long) {
        val result = checkCanAllocate(requiredBytes)
        if (!result.allowed) {
            throw IllegalStateException(result.message)
        }
    }

    private fun readSnapshot(): StorageSnapshot {
        val candidatePaths = listOf("/data", context.filesDir.absolutePath)
        for (path in candidatePaths) {
            try {
                if (File(path).exists()) {
                    val stat = StatFs(path)
                    return StorageSnapshot(
                        totalBytes = stat.totalBytes,
                        availableBytes = stat.availableBytes,
                        reserveBytes = MIN_HOST_RESERVE_BYTES,
                    )
                }
            } catch (_: Throwable) {
                // Fall through to next path
            }
        }
        return StorageSnapshot(totalBytes = 0L, availableBytes = 0L)
    }

    companion object {
        const val MIN_HOST_RESERVE_GB = 15L
        const val MIN_HOST_RESERVE_BYTES = MIN_HOST_RESERVE_GB * 1024L * 1024L * 1024L

        fun evaluateSpace(
            availableBytes: Long,
            requiredBytes: Long,
            reserveBytes: Long = MIN_HOST_RESERVE_BYTES,
        ): SpaceCheckResult {
            val safeRequired = requiredBytes.coerceAtLeast(0L)
            val remainingAfter = availableBytes - safeRequired
            val allowed = remainingAfter >= reserveBytes
            val message = if (allowed) {
                "OK: ${formatBytes(remainingAfter)} would remain free (minimum ${MIN_HOST_RESERVE_GB} GB reserved)."
            } else {
                "Insufficient space for host OS safety reserve: need ${formatBytes(safeRequired)} + " +
                    "${MIN_HOST_RESERVE_GB} GB reserve, but only ${formatBytes(availableBytes)} is free " +
                    "(${formatBytes(remainingAfter.coerceAtLeast(0L))} would remain). Free up space or compress inactive profiles first."
            }
            return SpaceCheckResult(
                allowed = allowed,
                availableBytes = availableBytes,
                requiredBytes = safeRequired,
                remainingAfterBytes = remainingAfter,
                reserveBytes = reserveBytes,
                message = message,
            )
        }
    }
}
