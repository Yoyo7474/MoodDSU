package com.mooddsu.app.core

import android.os.Build
import android.os.SystemProperties
import com.mooddsu.app.data.model.StoreRelease
import java.io.File
import java.util.Locale

data class ReleaseCompatibility(
    val isCompatible: Boolean,
    val matchesArchAndPartition: Boolean,
    val issues: List<String>,
)

/**
 * Dynamically detected device hardware, partition layout, and Project Treble / DSU capabilities.
 * Zero hardcoded device models or ROM names.
 */
data class DeviceInfo(
    val deviceName: String,
    val arch: String,
    val partitionStyle: String,
    val hasDynamicPartitions: Boolean,
    val isTrebleEnabled: Boolean,
    val hasGsidBinary: Boolean,
    val androidVersion: String,
    val androidMajorVersion: Int,
    val sdkInt: Int,
    val vndkVersion: String,
    val isDsuSupported: Boolean,
    val unsupportedReason: String?,
    val privilegeMode: PrivilegeMode = PrivilegeMode.NONE,
) {
    val isAb: Boolean
        get() = partitionStyle == "ab"

    val archPartitionTag: String
        get() = "$arch-$partitionStyle"

    fun compatibilityWith(release: StoreRelease): ReleaseCompatibility {
        val issues = mutableListOf<String>()
        val archOk = release.architecture.equals(arch, ignoreCase = true)
        if (!archOk) {
            issues.add("Architecture mismatch: build is ${release.architecture}, your device uses $arch.")
        }
        val partitionOk = release.isAb == isAb
        if (!partitionOk) {
            val buildLayout = if (release.isAb) "A/B" else "A-only"
            val hostLayout = if (isAb) "A/B" else "A-only"
            issues.add("Partition mismatch: build is $buildLayout, your device uses $hostLayout.")
        }
        val versionOk = release.androidApiMajor == 0 ||
            androidMajorVersion == 0 ||
            release.androidApiMajor >= androidMajorVersion
        if (!versionOk) {
            issues.add(
                "Older Android version: build is Android ${release.androidApiMajor}, " +
                    "while your host OS is Android $androidMajorVersion. Older GSIs rarely boot cleanly.",
            )
        }
        val matchesArchAndPartition = archOk && partitionOk
        return ReleaseCompatibility(
            isCompatible = matchesArchAndPartition && versionOk,
            matchesArchAndPartition = matchesArchAndPartition,
            issues = issues,
        )
    }

    companion object {
        fun detect(privilegeMode: PrivilegeMode = PrivilegeMode.NONE): DeviceInfo {
            val manufacturer = Build.MANUFACTURER.orEmpty()
            val model = Build.MODEL.orEmpty()
            val deviceName = formatDeviceName(manufacturer, model)

            val supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
            val abList64 = safeGetProp("ro.product.cpu.abilist64", "")
            val zygoteProp = safeGetProp("ro.zygote", "")
            val arch = mapArchitecture(supportedAbis, abList64, zygoteProp)

            val abUpdate = safeGetProp("ro.build.ab_update", "")
            val slotSuffix = safeGetProp("ro.boot.slot_suffix", "")
            val partitionStyle = detectPartitionStyle(abUpdate, slotSuffix)

            val dynamicPartitions = safeGetProp("ro.boot.dynamic_partitions", "").equals("true", ignoreCase = true)
            val trebleEnabled = safeGetProp("ro.treble.enabled", "").equals("true", ignoreCase = true)
            val hasGsid = File("/system/bin/gsid").exists() || File("/system/bin/gsi_tool").exists()
            val vndkVersion = safeGetProp("ro.vndk.version", "").ifBlank { "unknown" }

            val sdkInt = Build.VERSION.SDK_INT
            val androidVersion = Build.VERSION.RELEASE.orEmpty().ifBlank { sdkInt.toString() }
            val androidMajor = parseAndroidMajor(androidVersion, sdkInt)

            val (supported, reason) = evaluateCompatibility(
                sdkInt = sdkInt,
                isTrebleEnabled = trebleEnabled,
                hasDynamicPartitions = dynamicPartitions,
                hasGsidBinary = hasGsid,
            )

            return DeviceInfo(
                deviceName = deviceName,
                arch = arch,
                partitionStyle = partitionStyle,
                hasDynamicPartitions = dynamicPartitions,
                isTrebleEnabled = trebleEnabled,
                hasGsidBinary = hasGsid,
                androidVersion = androidVersion,
                androidMajorVersion = androidMajor,
                sdkInt = sdkInt,
                vndkVersion = vndkVersion,
                isDsuSupported = supported,
                unsupportedReason = reason,
                privilegeMode = privilegeMode,
            )
        }

        fun formatDeviceName(manufacturer: String, model: String): String {
            val cleanMfg = manufacturer.trim()
            val cleanModel = model.trim()
            if (cleanMfg.isBlank() && cleanModel.isBlank()) return "Android Device"
            if (cleanMfg.isBlank()) return cleanModel
            if (cleanModel.isBlank()) return titleCaseBrand(cleanMfg)
            return if (cleanModel.startsWith(cleanMfg, ignoreCase = true)) {
                cleanModel
            } else {
                "${titleCaseBrand(cleanMfg)} $cleanModel"
            }
        }

        private fun titleCaseBrand(brand: String): String {
            return if (brand.all { it.isLowerCase() }) {
                brand.replaceFirstChar { it.titlecase(Locale.ROOT) }
            } else {
                brand
            }
        }

        fun mapArchitecture(
            supportedAbis: List<String>,
            abiList64: String = "",
            zygoteProp: String = "",
        ): String {
            val primaryAbi = supportedAbis.firstOrNull().orEmpty().lowercase(Locale.ROOT)
            val has64BitBinder = abiList64.isNotBlank() ||
                zygoteProp.contains("32_64") ||
                zygoteProp.contains("64_32") ||
                supportedAbis.any { it.contains("64") }
            return when {
                primaryAbi.startsWith("arm64") -> "arm64"
                primaryAbi.startsWith("armeabi") && has64BitBinder -> "a64"
                primaryAbi.startsWith("armeabi") -> "arm32"
                primaryAbi.startsWith("x86_64") -> "x86_64"
                else -> "arm64"
            }
        }

        fun detectPartitionStyle(abUpdateProp: String, slotSuffixProp: String): String {
            return if (abUpdateProp.equals("true", ignoreCase = true) || slotSuffixProp.isNotBlank()) {
                "ab"
            } else {
                "a-only"
            }
        }

        fun parseAndroidMajor(release: String, sdkInt: Int): Int {
            val fromRelease = Regex("^(\\d+)").find(release.trim())?.groupValues?.get(1)?.toIntOrNull()
            if (fromRelease != null && fromRelease > 0) return fromRelease
            return when {
                sdkInt >= 37 -> 17
                sdkInt == 36 -> 16
                sdkInt == 35 -> 15
                sdkInt == 34 -> 14
                sdkInt == 33 -> 13
                sdkInt in 31..32 -> 12
                sdkInt == 30 -> 11
                else -> 0
            }
        }

        fun evaluateCompatibility(
            sdkInt: Int,
            isTrebleEnabled: Boolean,
            hasDynamicPartitions: Boolean,
            hasGsidBinary: Boolean,
        ): Pair<Boolean, String?> {
            val missing = mutableListOf<String>()
            if (sdkInt < 30) missing.add("Android 11+ (current SDK $sdkInt)")
            if (!isTrebleEnabled) missing.add("Project Treble (ro.treble.enabled)")
            if (!hasDynamicPartitions && !hasGsidBinary) missing.add("dynamic partitions / gsid")
            return if (missing.isEmpty()) {
                true to null
            } else {
                false to "DSU requires ${missing.joinToString(", ")}."
            }
        }

        private fun safeGetProp(key: String, default: String): String {
            return runCatching { SystemProperties.get(key, default).orEmpty() }
                .getOrDefault(default)
                .trim()
        }
    }
}
