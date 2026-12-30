package com.mooddsu.app

import com.mooddsu.app.data.model.GsiFilesystem
import com.mooddsu.app.data.model.GsiVariant
import com.mooddsu.app.data.model.StoreRelease
import com.mooddsu.app.data.remote.GsiAssetParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GsiAssetParserTest {

    @Test
    fun parsesDozeOffEvolutionXAsset() {
        val meta = GsiAssetParser.parse(
            assetName = "Evox-12.4-GSI_treble_arm64-ab-GAPPS-Official-20261201.img.xz",
            releaseTitle = "Evolution X 12.4 | A17 QPR0 | TREBLE GSI UNOFFICIAL-signed",
            tagName = "2026-12-01",
        )
        assertEquals("arm64", meta.architecture)
        assertTrue(meta.isAb)
        assertFalse(meta.isVndkLite)
        assertEquals(GsiVariant.GAPPS, meta.variant)
        assertEquals(GsiFilesystem.EXT4, meta.filesystem)
        assertEquals(17, meta.androidApiMajor)
        assertEquals("Android 17", meta.androidVersion)
        assertTrue(meta.isOfficial)
    }

    @Test
    fun parsesErofsVariantCorrectly() {
        val meta = GsiAssetParser.parse(
            assetName = "Derpfest-16.2-GSI_treble_arm64-ab-GAPPS-EROFS-Official-20260719.img.xz",
            releaseTitle = "DerpFest 16.2 | A16 QPR2 | TREBLE GSI OFFICIAL-signed",
            tagName = "2026-07-19",
        )
        assertEquals(GsiFilesystem.EROFS, meta.filesystem)
        assertEquals(16, meta.androidApiMajor)
    }

    @Test
    fun parsesPhhVndkLiteAndA64Assets() {
        val meta = GsiAssetParser.parse(
            assetName = "system-squeak-arm32_binder64-ab-vndklite-gogapps.img.xz",
            releaseTitle = "AOSP 12.1 v416",
            tagName = "v416",
        )
        assertEquals("a64", meta.architecture)
        assertTrue(meta.isAb)
        assertTrue(meta.isVndkLite)
        assertEquals(GsiVariant.GAPPS, meta.variant)
    }

    @Test
    fun parsesTrebleDroidAndroid16Arm64WithoutExplicitAb() {
        val meta = GsiAssetParser.parse(
            assetName = "system-td-arm64-vanilla.img.xz",
            releaseTitle = "android_16.0.0_r1 ci-20250617",
            tagName = "ci-20250617",
        )
        assertEquals("arm64", meta.architecture)
        assertTrue(meta.isAb)
        assertEquals(GsiVariant.VANILLA, meta.variant)
        assertEquals(16, meta.androidApiMajor)
    }

    @Test
    fun filtersNonArm64AndVndkLiteByDefault() {
        val arm64Ok = StoreRelease(
            id = "1",
            repo = "Doze-off/crdroid_gsi_treble",
            tagName = "2026-12-02",
            releaseTitle = "crDroid 13.1 | A17 QPR0",
            assetName = "crDroid-13.1-GSI_treble_arm64-ab-VANILLA-20261202.img.xz",
            downloadUrl = "https://example.com/1",
            sizeBytes = 100L,
            androidVersion = "Android 17",
            androidApiMajor = 17,
            variant = GsiVariant.VANILLA,
            filesystem = GsiFilesystem.EXT4,
            architecture = "arm64",
            isAb = true,
            isVndkLite = false,
            changelog = "",
        )
        val a64Vndk = arm64Ok.copy(id = "2", architecture = "a64", isVndkLite = true)
        val filtered = GsiAssetParser.filterReleases(
            releases = listOf(arm64Ok, a64Vndk),
            query = "crdroid",
            arm64AbOnly = true,
            excludeVndkLite = true,
            ext4Only = true,
            selectedVariant = GsiVariant.VANILLA,
            androidMajorFilter = 17,
        )
        assertEquals(listOf("1"), filtered.map { it.id })
    }
}
