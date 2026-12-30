package com.mooddsu.app.data.model

enum class ProfileStatus {
    READY,
    COMPRESSED,
    ACTIVE,
    DOWNLOADING,
    EXTRACTING,
    INSTALLING,
    COMPRESSING,
    DECOMPRESSING,
    ERROR,
}

data class DsuProfile(
    val id: String,
    val name: String,
    val sourceRepo: String,
    val assetName: String,
    val userdataSizeGb: Int = DEFAULT_USERDATA_SIZE_GB,
    val compressedSizeBytes: Long = 0L,
    val uncompressedSizeBytes: Long = 0L,
    val status: ProfileStatus = ProfileStatus.READY,
    val lastBootedAt: Long? = null,
    val androidVersion: String = "Unknown",
    val variant: String = "UNKNOWN",
    val filesystem: String = "EXT4",
    val vaultDirPath: String = "",
    val systemImageName: String = "",
    val systemSizeBytes: Long = 0L,
    val downloadProgress: Int = 0,
    val compressionLevel: Int = 3,
    val isLocalImport: Boolean = false,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val targetUserdataBytes: Long
        get() = userdataSizeGb.toLong() * GIB_BYTES

    val displaySizeSummary: String
        get() {
            val targetGb = "$userdataSizeGb GB"
            return when {
                status == ProfileStatus.COMPRESSED && compressedSizeBytes > 0L ->
                    "${formatBytes(compressedSizeBytes)} / $targetGb"
                uncompressedSizeBytes > 0L ->
                    "${formatBytes(uncompressedSizeBytes)} / $targetGb"
                systemSizeBytes > 0L ->
                    "${formatBytes(systemSizeBytes)} sys / $targetGb"
                else -> "0 B / $targetGb"
            }
        }

    companion object {
        const val DEFAULT_USERDATA_SIZE_GB = 12
        const val GIB_BYTES = 1024L * 1024L * 1024L
        val USERDATA_PRESETS_GB = listOf(10, 12, 16, 24)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    return when {
        bytes >= gib -> String.format(java.util.Locale.US, "%.2f GB", bytes / gib)
        bytes >= mib -> String.format(java.util.Locale.US, "%.1f MB", bytes / mib)
        bytes >= kib -> String.format(java.util.Locale.US, "%.0f KB", bytes / kib)
        else -> "$bytes B"
    }
}
