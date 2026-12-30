package com.mooddsu.app

import com.mooddsu.app.core.GsiCommandBuilder
import com.mooddsu.app.core.GsiController
import com.mooddsu.app.core.OperationProgressTracker
import com.mooddsu.app.data.local.VaultStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

class VaultFinalizeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun finalizesNewTempFileAndRemovesSource() {
        val dir = tempFolder.newFolder("profile_a")
        val tempFile = File(dir, "system_gsi.img.part").apply { writeText("gsi-image-bytes") }
        val destFile = File(dir, "system_gsi.img")

        VaultStorageManager.finalizeTempFile(tempFile, destFile, "extracted system_gsi.img")

        assertFalse(tempFile.exists())
        assertTrue(destFile.exists())
        assertEquals("gsi-image-bytes", destFile.readText())
    }

    @Test
    fun overwritesExistingDestFileCleanly() {
        val dir = tempFolder.newFolder("profile_b")
        val tempFile = File(dir, "system_gsi.img.part").apply { writeText("new-content-12345") }
        val destFile = File(dir, "system_gsi.img").apply { writeText("stale") }

        VaultStorageManager.finalizeTempFile(tempFile, destFile, "extracted system_gsi.img")

        assertFalse(tempFile.exists())
        assertEquals("new-content-12345", destFile.readText())
    }

    @Test
    fun createsMissingDestinationParentDirectory() {
        val srcDir = tempFolder.newFolder("src")
        val tempFile = File(srcDir, "system_gsi.img.part").apply { writeText("moved-across-dirs") }
        val destFile = File(tempFolder.root, "nested/vault/profile_c/system_gsi.img")
        assertFalse(destFile.parentFile!!.exists())

        VaultStorageManager.finalizeTempFile(tempFile, destFile, "extracted system_gsi.img")

        assertFalse(tempFile.exists())
        assertTrue(destFile.exists())
        assertEquals("moved-across-dirs", destFile.readText())
    }

    @Test
    fun throwsInformativeExceptionWhenTempMissingOrEmpty() {
        val dir = tempFolder.newFolder("profile_d")
        val missing = File(dir, "missing.part")
        val dest = File(dir, "system_gsi.img")

        val exMissing = try {
            VaultStorageManager.finalizeTempFile(missing, dest, "extracted system_gsi.img")
            null
        } catch (e: IOException) {
            e
        }
        assertTrue(exMissing != null && exMissing.message!!.contains("missing or empty"))

        val empty = File(dir, "empty.part").apply { createNewFile() }
        val exEmpty = try {
            VaultStorageManager.finalizeTempFile(empty, dest, "extracted system_gsi.img")
            null
        } catch (e: IOException) {
            e
        }
        assertTrue(exEmpty != null && exEmpty.message!!.contains("size=0"))
    }

    @Test
    fun cleanupTempFileDeletesLeftoverPart() {
        val dir = tempFolder.newFolder("profile_e")
        val part = File(dir, "system_gsi.img.part").apply { writeText("partial") }
        VaultStorageManager.cleanupTempFile(part)
        assertFalse(part.exists())
    }

    @Test
    fun extractXzToFileCreatesExactNonEmptySystemImageAndReportsProgress() {
        val dir = tempFolder.newFolder("profile_xz_ok")
        val archive = File(dir, "system.img.xz")
        val outFile = File(dir, "system_gsi.img")
        val payload = ByteArray(256 * 1024) { idx -> (idx % 251).toByte() }

        FileOutputStream(archive).use { rawOut ->
            XZOutputStream(rawOut, LZMA2Options(1)).use { xzOut ->
                xzOut.write(payload)
                xzOut.finish()
            }
        }

        val reportedPcts = mutableListOf<Int>()
        var lastRawWritten = 0L
        val result = VaultStorageManager.extractXzToFile(
            archiveFile = archive,
            outFile = outFile,
        ) { pct, _, _, rawWritten ->
            reportedPcts.add(pct)
            lastRawWritten = rawWritten
        }

        assertEquals(outFile, result)
        assertTrue(outFile.exists())
        assertEquals(payload.size.toLong(), outFile.length())
        assertEquals(payload.size.toLong(), lastRawWritten)
        assertTrue(outFile.readBytes().contentEquals(payload))
        assertEquals(100, reportedPcts.last())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
    }

    @Test
    fun extractXzToFileSkipsReExtractionWhenValidOutputAlreadyExists() {
        val dir = tempFolder.newFolder("profile_xz_skip")
        val archive = File(dir, "system.img.xz").apply { writeText("not-even-read") }
        val existingOut = File(dir, "system_gsi.img").apply { writeText("already-extracted-image") }

        var lastPct = -1
        val result = VaultStorageManager.extractXzToFile(
            archiveFile = archive,
            outFile = existingOut,
        ) { pct, _, _, _ -> lastPct = pct }

        assertEquals(existingOut, result)
        assertEquals("already-extracted-image", existingOut.readText())
        assertEquals(100, lastPct)
    }

    @Test
    fun extractXzToFileSurfacesUnderlyingCorruptXzErrorAndCleansTemp() {
        val dir = tempFolder.newFolder("profile_xz_bad")
        val archive = File(dir, "system.img.xz").apply {
            writeBytes(ByteArray(24) { idx -> (idx + 1).toByte() })
        }
        val outFile = File(dir, "system_gsi.img")

        val ex = try {
            VaultStorageManager.extractXzToFile(archiveFile = archive, outFile = outFile)
            null
        } catch (e: IOException) {
            e
        }

        assertTrue(ex != null)
        assertTrue(
            "Expected XZ format error detail, got: ${ex!!.message}",
            ex.message!!.contains("XZ") || ex.message!!.contains("Corrupted") || ex.message!!.contains("EOF"),
        )
        assertFalse(outFile.exists())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
    }

    @Test
    fun operationProgressTrackerFormatsAndClearsState() {
        val tracker = OperationProgressTracker()
        assertFalse(tracker.progress.value.isActive)

        tracker.update("crdroid-1", "Extracting", 42, 512L * 1024L * 1024L, 1024L * 1024L * 1024L)
        val snap = tracker.progress.value
        assertTrue(snap.isActive)
        assertEquals("crdroid-1", snap.profileId)
        assertEquals(42, snap.progressPercent)
        assertTrue(snap.displayLabel.startsWith("Extracting 42%"))

        tracker.clear("other-profile")
        assertTrue(tracker.progress.value.isActive)

        tracker.clear("crdroid-1")
        assertFalse(tracker.progress.value.isActive)
    }

    @Test
    fun detectsWrappedShizukuUid2000PermissionErrors() {
        assertTrue(GsiController.isPermissionDeniedError(SecurityException("denied")))
        assertTrue(
            GsiController.isPermissionDeniedError(
                IllegalStateException("UID 2000 does not have permission to content://com.mooddsu.app.provider/foo"),
            ),
        )
        assertFalse(GsiController.isPermissionDeniedError(IOException("disk full")))
    }

    @Test
    fun packFileToGzipCreatesValidGzipWithExactUncompressedKeySystemSize() {
        val dir = tempFolder.newFolder("profile_gz_ok")
        val rawFile = File(dir, "system_gsi.img")
        val gzFile = File(dir, "system.img.gz")
        val payload = ByteArray(192 * 1024) { idx -> (idx * 31 % 256).toByte() }
        rawFile.writeBytes(payload)

        val pcts = mutableListOf<Int>()
        val (outGz, keySystemSize) = VaultStorageManager.packFileToGzip(
            rawSystemFile = rawFile,
            gzOutFile = gzFile,
        ) { pct, _, _ -> pcts.add(pct) }

        assertEquals(gzFile, outGz)
        assertEquals(payload.size.toLong(), keySystemSize)
        assertTrue(VaultStorageManager.isValidGzipFile(gzFile))
        assertEquals(100, pcts.last())

        val roundTrip = GZIPInputStream(FileInputStream(gzFile)).use { it.readBytes() }
        assertTrue(roundTrip.contentEquals(payload))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
    }

    @Test
    fun detectLogicalSystemSizeReadsAndroidSparseHeader() {
        val dir = tempFolder.newFolder("profile_sparse")
        val sparseFile = File(dir, "system_sparse.img")
        val header = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0xed26ff3a.toInt()) // sparse magic
            putShort(1) // major
            putShort(0) // minor
            putShort(28) // file hdr size
            putShort(12) // chunk hdr size
            putInt(4096) // block size
            putInt(1024) // total blocks -> 4 MiB logical
            putInt(0) // total chunks
        }.array()
        sparseFile.writeBytes(header)

        assertEquals(4096L * 1024L, VaultStorageManager.detectLogicalSystemSize(sparseFile))
    }

    @Test
    fun verificationCmdlineMatchesDsuSideloaderContract() {
        val cmd = GsiCommandBuilder.buildVerificationCmdline(
            uriString = "file:///data/local/tmp/mooddsu/staging/evox/system.img.gz",
            userdataSizeBytes = 12L * 1024 * 1024 * 1024,
            uncompressedSystemSizeBytes = 3_942_645_760L,
        )
        assertEquals(
            "am start-activity " +
                "-n com.android.dynsystem/com.android.dynsystem.VerificationActivity " +
                "-a android.os.image.action.START_INSTALL " +
                "-d file:///data/local/tmp/mooddsu/staging/evox/system.img.gz " +
                "--el KEY_USERDATA_SIZE 12884901888 " +
                "--el KEY_SYSTEM_SIZE 3942645760",
            cmd,
        )
        assertTrue(GsiCommandBuilder.isSupportedDsuPayloadFile("system.img.gz"))
        assertTrue(GsiCommandBuilder.isSupportedDsuPayloadFile("dsu.zip"))
        assertFalse(GsiCommandBuilder.isSupportedDsuPayloadFile("system_gsi.img"))
        assertFalse(GsiCommandBuilder.isSupportedDsuPayloadFile("system.img.xz"))
    }
}
