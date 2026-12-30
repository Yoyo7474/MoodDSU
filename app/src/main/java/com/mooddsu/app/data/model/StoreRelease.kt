package com.mooddsu.app.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class GsiVariant {
    GAPPS,
    VANILLA,
    MICROG,
    UNKNOWN,
}

@Serializable
enum class GsiFilesystem {
    EXT4,
    EROFS,
    UNKNOWN,
}

@Serializable
data class StoreRelease(
    val id: String,
    val repo: String,
    val tagName: String,
    val releaseTitle: String = "",
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val androidVersion: String,
    val androidApiMajor: Int = 0,
    val variant: GsiVariant,
    val filesystem: GsiFilesystem = GsiFilesystem.EXT4,
    val architecture: String = "arm64",
    val isAb: Boolean = true,
    val isVndkLite: Boolean = false,
    val isOfficial: Boolean = false,
    val publishedAt: String = "",
    val changelog: String,
) {
    val isArm64Ab: Boolean
        get() = architecture.equals("arm64", ignoreCase = true) && isAb

    val searchableText: String
        get() = "$repo $tagName $releaseTitle $assetName $androidVersion ${variant.name} ${filesystem.name}".lowercase()
}
