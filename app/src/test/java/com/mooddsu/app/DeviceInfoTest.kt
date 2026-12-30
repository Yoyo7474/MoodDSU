package com.mooddsu.app

import com.mooddsu.app.core.DeviceInfo
import com.mooddsu.app.core.PrivilegeMode
import com.mooddsu.app.data.model.GsiFilesystem
import com.mooddsu.app.data.model.GsiVariant
import com.mooddsu.app.data.model.StoreRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceInfoTest {

    @Test
    fun formatsDeviceNameWithoutDuplicateBrand() {
        assertEquals("Acme Phone 1", DeviceInfo.formatDeviceName("Acme", "Acme Phone 1"))
        assertEquals("Google Pixel 8", DeviceInfo.formatDeviceName("google", "Pixel 8"))
        assertEquals("Samsung SM-S911B", DeviceInfo.formatDeviceName("samsung", "SM-S911B"))
        assertEquals("Android Device", DeviceInfo.formatDeviceName("", ""))
    }

    @Test
    fun mapsArchitectureAndBinderMode() {
        assertEquals("arm64", DeviceInfo.mapArchitecture(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("a64", DeviceInfo.mapArchitecture(listOf("armeabi-v7a"), zygoteProp = "zygote32_64"))
        assertEquals("arm32", DeviceInfo.mapArchitecture(listOf("armeabi-v7a"), abiList64 = "", zygoteProp = "zygote32"))
        assertEquals("x86_64", DeviceInfo.mapArchitecture(listOf("x86_64")))
    }

    @Test
    fun detectsPartitionStyleAndDsuSupport() {
        assertEquals("ab", DeviceInfo.detectPartitionStyle("true", ""))
        assertEquals("ab", DeviceInfo.detectPartitionStyle("", "_a"))
        assertEquals("a-only", DeviceInfo.detectPartitionStyle("false", ""))

        val (ok, reasonOk) = DeviceInfo.evaluateCompatibility(
            sdkInt = 35,
            isTrebleEnabled = true,
            hasDynamicPartitions = true,
            hasGsidBinary = true,
        )
        assertTrue(ok)
        assertNull(reasonOk)

        val (bad, reasonBad) = DeviceInfo.evaluateCompatibility(
            sdkInt = 29,
            isTrebleEnabled = false,
            hasDynamicPartitions = false,
            hasGsidBinary = false,
        )
        assertFalse(bad)
        assertTrue(reasonBad!!.contains("Android 11+"))
        assertTrue(reasonBad.contains("Project Treble"))
    }

    @Test
    fun evaluatesReleaseCompatibilityAndFlagsMismatches() {
        val device = DeviceInfo(
            deviceName = "Test Phone",
            arch = "arm64",
            partitionStyle = "ab",
            hasDynamicPartitions = true,
            isTrebleEnabled = true,
            hasGsidBinary = true,
            androidVersion = "17",
            androidMajorVersion = 17,
            sdkInt = 37,
            vndkVersion = "37",
            isDsuSupported = true,
            unsupportedReason = null,
            privilegeMode = PrivilegeMode.SHIZUKU,
        )
        val matching = StoreRelease(
            id = "ok",
            repo = "owner/repo",
            tagName = "t1",
            assetName = "rom-arm64-ab-gapps.img.xz",
            downloadUrl = "https://example.com/ok",
            sizeBytes = 100L,
            androidVersion = "Android 17",
            androidApiMajor = 17,
            variant = GsiVariant.GAPPS,
            filesystem = GsiFilesystem.EXT4,
            architecture = "arm64",
            isAb = true,
            changelog = "",
        )
        val mismatch = matching.copy(
            id = "bad",
            architecture = "a64",
            isAb = false,
            androidApiMajor = 14,
            androidVersion = "Android 14",
        )

        val okResult = device.compatibilityWith(matching)
        assertTrue(okResult.isCompatible)
        assertTrue(okResult.matchesArchAndPartition)
        assertTrue(okResult.issues.isEmpty())

        val badResult = device.compatibilityWith(mismatch)
        assertFalse(badResult.isCompatible)
        assertFalse(badResult.matchesArchAndPartition)
        assertEquals(3, badResult.issues.size)
    }
}
