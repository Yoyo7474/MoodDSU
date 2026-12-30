package com.mooddsu.app.core

import com.mooddsu.app.data.model.formatBytes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single live-progress snapshot shared 1-to-1 between foreground notifications
 * and the in-app Vault profile card.
 */
data class OperationProgress(
    val profileId: String? = null,
    val currentStage: String = "",
    val progressPercent: Int = 0,
    val bytesProcessed: Long = 0L,
    val totalBytes: Long = 0L,
    val isActive: Boolean = false,
) {
    val displayLabel: String
        get() {
            val stage = currentStage.ifBlank { "Working" }
            return if (totalBytes > 0L && bytesProcessed > 0L) {
                "$stage ${progressPercent}% (${formatBytes(bytesProcessed)} / ${formatBytes(totalBytes)})"
            } else {
                "$stage ${progressPercent}%"
            }
        }
}

class OperationProgressTracker {
    private val _progress = MutableStateFlow(OperationProgress())
    val progress: StateFlow<OperationProgress> = _progress.asStateFlow()

    fun update(
        profileId: String,
        stage: String,
        percent: Int,
        bytesProcessed: Long = 0L,
        totalBytes: Long = 0L,
    ) {
        _progress.value = OperationProgress(
            profileId = profileId,
            currentStage = stage,
            progressPercent = percent.coerceIn(0, 100),
            bytesProcessed = bytesProcessed.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            isActive = true,
        )
    }

    fun clear(profileId: String? = null) {
        if (profileId == null || _progress.value.profileId == profileId) {
            _progress.value = OperationProgress()
        }
    }
}
