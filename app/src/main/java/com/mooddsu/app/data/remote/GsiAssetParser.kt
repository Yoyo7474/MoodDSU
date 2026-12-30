package com.mooddsu.app.data.remote

import com.mooddsu.app.data.model.GsiFilesystem
import com.mooddsu.app.data.model.GsiVariant
import com.mooddsu.app.data.model.StoreRelease
import java.util.Locale

data class ParsedAssetMetadata(
    val architecture: String,
    val isAb: Boolean,
    val isVndkLite: Boolean,
    val variant: GsiVariant,
    val filesystem: GsiFilesystem,
    val androidVersion: String,
    val androidApiMajor: Int,
    val isOfficial: Boolean,
)

object GsiAssetParser {

    private val SUPPORTED_IMAGE_EXTENSIONS = listOf(".img.xz", ".img", ".img.gz")
    private val IGNORED_EXTENSIONS = listOf(".sha256", ".md5", ".txt", ".json", ".xml", ".zip")

    fun isDownloadableGsiAsset(assetName: String): Boolean {
        val lower = assetName.lowercase(Locale.ROOT)
        if (IGNORED_EXTENSIONS.any { lower.endsWith(it) }) return false
        return SUPPORTED_IMAGE_EXTENSIONS.any { lower.endsWith(it) }
    }

    fun parse(
        assetName: String,
        releaseTitle: String,
        tagName: String,
        body: String = "",
    ): ParsedAssetMetadata {
        val lowerAsset = assetName.lowercase(Locale.ROOT)
        val arch = parseArchitecture(lowerAsset)
        val isAb = parseIsAb(lowerAsset, arch)
        val isVndkLite = lowerAsset.contains("vndklite") ||
            lowerAsset.contains("vndk-lite") ||
            lowerAsset.contains("vndk_lite")
        val variant = parseVariant(lowerAsset)
        val filesystem = parseFilesystem(lowerAsset, releaseTitle.lowercase(Locale.ROOT))
        val (major, label) = parseAndroidVersion(releaseTitle, tagName, assetName, body.take(240))
        val isOfficial = lowerAsset.contains("official") || releaseTitle.contains("OFFICIAL", ignoreCase = false)

        return ParsedAssetMetadata(
            architecture = arch,
            isAb = isAb,
            isVndkLite = isVndkLite,
            variant = variant,
            filesystem = filesystem,
            androidVersion = label,
            androidApiMajor = major,
            isOfficial = isOfficial,
        )
    }

    fun parseArchitecture(lowerAsset: String): String = when {
        lowerAsset.contains("arm32_binder64") || lowerAsset.contains("a64") -> "a64"
        lowerAsset.contains("arm64") || lowerAsset.contains("aarch64") -> "arm64"
        lowerAsset.contains("x86_64") || lowerAsset.contains("x86-64") -> "x86_64"
        lowerAsset.contains("arm32") || Regex("(^|[-_])arm([-_.]|$)").containsMatchIn(lowerAsset) -> "arm32"
        else -> "unknown"
    }

    fun parseIsAb(lowerAsset: String, arch: String): Boolean {
        if (lowerAsset.contains("aonly") || lowerAsset.contains("a-only") || lowerAsset.contains("_aonly")) {
            return false
        }
        if (Regex("(^|[-_])ab([-_.]|$)").containsMatchIn(lowerAsset) ||
            lowerAsset.contains("-bv") ||
            lowerAsset.contains("-bg") ||
            lowerAsset.contains("-bm")
        ) {
            return true
        }
        // Newer TrebleDroid CI assets (Android 16+) drop "-ab-" for arm64 A/B builds.
        if (arch == "arm64" && lowerAsset.startsWith("system-td-arm64-")) {
            return true
        }
        return false
    }

    fun parseVariant(lowerAsset: String): GsiVariant = when {
        lowerAsset.contains("microg") || lowerAsset.contains("-bm") -> GsiVariant.MICROG
        lowerAsset.contains("gapps") ||
            lowerAsset.contains("gogapps") ||
            lowerAsset.contains("gms") ||
            lowerAsset.contains("-bg") -> GsiVariant.GAPPS
        lowerAsset.contains("vanilla") ||
            lowerAsset.contains("foss") ||
            lowerAsset.contains("-bv") -> GsiVariant.VANILLA
        else -> GsiVariant.UNKNOWN
    }

    fun parseFilesystem(lowerAsset: String, lowerTitle: String): GsiFilesystem = when {
        lowerAsset.contains("erofs") || lowerTitle.contains("erofs") -> GsiFilesystem.EROFS
        lowerAsset.contains("ext4") -> GsiFilesystem.EXT4
        // Custom GSIs from Doze-off / Phh / TrebleDroid ship EXT4 unless explicitly tagged EROFS.
        else -> GsiFilesystem.EXT4
    }

    fun parseAndroidVersion(vararg texts: String): Pair<Int, String> {
        val combined = texts.joinToString(" ").lowercase(Locale.ROOT)
        return when {
            Regex("\\b(android[-_ ]?17|a17|17\\.0)\\b").containsMatchIn(combined) -> 17 to "Android 17"
            Regex("\\b(android[-_ ]?16|a16|baklava|16\\.0)\\b").containsMatchIn(combined) -> 16 to "Android 16"
            Regex("\\b(android[-_ ]?15|a15|vanillaicecream|15\\.0)\\b").containsMatchIn(combined) -> 15 to "Android 15"
            Regex("\\b(android[-_ ]?14|a14|upsidedowncake|14\\.0)\\b").containsMatchIn(combined) -> 14 to "Android 14"
            Regex("\\b(android[-_ ]?13|a13|tiramisu|13\\.0)\\b").containsMatchIn(combined) -> 13 to "Android 13"
            Regex("\\b(android[-_ ]?12\\.?1?|a12|snowcone|12\\.1|12\\.0)\\b").containsMatchIn(combined) -> 12 to "Android 12"
            Regex("\\b(android[-_ ]?11|a11|11\\.0)\\b").containsMatchIn(combined) -> 11 to "Android 11"
            else -> 0 to "AOSP GSI"
        }
    }

    fun filterReleases(
        releases: List<StoreRelease>,
        query: String,
        targetArch: String? = null,
        targetIsAb: Boolean? = null,
        minAndroidMajor: Int = 0,
        excludeVndkLite: Boolean = true,
        ext4Only: Boolean = false,
        selectedVariant: GsiVariant? = null,
        androidMajorFilter: Int? = null,
        // Legacy convenience parameter retained for existing callers/tests
        arm64AbOnly: Boolean = false,
    ): List<StoreRelease> {
        val trimmedQuery = query.trim().lowercase(Locale.ROOT)
        return releases.filter { release ->
            if (arm64AbOnly && !release.isArm64Ab) return@filter false
            if (targetArch != null && !release.architecture.equals(targetArch, ignoreCase = true)) return@filter false
            if (targetIsAb != null && release.isAb != targetIsAb) return@filter false
            if (minAndroidMajor > 0 && release.androidApiMajor > 0 && release.androidApiMajor < minAndroidMajor) {
                return@filter false
            }
            if (excludeVndkLite && release.isVndkLite) return@filter false
            if (ext4Only && release.filesystem != GsiFilesystem.EXT4) return@filter false
            if (selectedVariant != null && release.variant != selectedVariant) return@filter false
            if (androidMajorFilter != null && release.androidApiMajor != androidMajorFilter) return@filter false
            if (trimmedQuery.isNotEmpty() && !release.searchableText.contains(trimmedQuery)) return@filter false
            true
        }
    }
}
