package com.mooddsu.app

import com.mooddsu.app.core.DsuStatus
import com.mooddsu.app.core.GsiCommandBuilder
import com.mooddsu.app.data.local.PathSafety
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SafetyGuardsTest {

    @Test
    fun gsiToolDefaultIsOneShotSingleBootFlag() {
        // Verified AOSP gsi_tool semantics:
        // -s = single-boot / one-shot (safe default)
        // no -s = sticky
        assertEquals("enable -s", GsiCommandBuilder.enableArgs(sticky = false))
        assertEquals("enable", GsiCommandBuilder.enableArgs(sticky = true))
    }

    @Test
    fun parsesGsiToolStatusOutput() {
        assertEquals(DsuStatus.NO_DSU, GsiCommandBuilder.parseGsiStatusOutput("normal"))
        assertEquals(DsuStatus.NO_DSU, GsiCommandBuilder.parseGsiStatusOutput(""))
        assertEquals(DsuStatus.NO_DSU, GsiCommandBuilder.parseGsiStatusOutput("not installed"))
        assertEquals(DsuStatus.INSTALLED_PAUSED, GsiCommandBuilder.parseGsiStatusOutput("installed (disabled)"))
        assertEquals(DsuStatus.INSTALLED_PAUSED, GsiCommandBuilder.parseGsiStatusOutput("installed\nnormal"))
        assertEquals(DsuStatus.INSTALLED_PAUSED, GsiCommandBuilder.parseGsiStatusOutput("installed\ndisabled"))
        assertEquals(
            DsuStatus.ENABLED_ONESHOT,
            GsiCommandBuilder.parseGsiStatusOutput("installed\nenabled single-boot"),
        )
        assertEquals(
            DsuStatus.ENABLED_STICKY,
            GsiCommandBuilder.parseGsiStatusOutput("installed\nenabled"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMetadataWritePath() {
        PathSafety.assertAllowedWritePath(
            File("/metadata/gsi/dsu/foo"),
            listOf(File("/data/local/tmp/mooddsu")),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSystemWritePath() {
        PathSafety.assertAllowedWritePath(
            File("/system/bin/test"),
            listOf(File("/data/local/tmp/mooddsu")),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTraversalPath() {
        PathSafety.assertAllowedWritePath(
            File("/data/local/tmp/mooddsu/../gsi/dsu"),
            listOf(File("/data/local/tmp/mooddsu")),
        )
    }

    @Test
    fun allowsIsolatedVaultPath() {
        val allowed = File("/data/local/tmp/mooddsu/vault/evox-12/userdata_gsi.img")
        val verified = PathSafety.assertAllowedWritePath(
            allowed,
            listOf(File("/data/local/tmp/mooddsu")),
        )
        assertEquals(allowed, verified)
    }
}
