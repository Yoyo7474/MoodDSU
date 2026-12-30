package com.mooddsu.app.data.local

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.mooddsu.app.core.SpaceGuard
import com.mooddsu.app.data.model.DsuProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import com.mooddsu.app.core.SparseInputStream

/**
 * Manages isolated guest OS vault folders:
 *   Primary target: /data/local/tmp/mooddsu/vault/<profile_id>/
 *   Fallback when unprivileged SELinux blocks /data/local/tmp writes:
 *     <app external files dir>/mooddsu/vault/<profile_id>/
 *
 * Inside each profile directory:
 *   - system.img.xz (downloaded/imported compressed GSI) OR system_gsi.img (extracted raw image)
 *   - userdata_gsi.img (ready/active sparse image) OR userdata_gsi.img.zst (cold-storage archive)
 *   - metadata.json (optional human-readable backup note)
 *
 * Every mutating file operation validates its target through [PathSafety].
 */
class VaultStorageManager(
    private val context: Context,
    private val spaceGuard: SpaceGuard,
) {
    private val tag = "VaultStorageManager"
    private val extractionLocks = ConcurrentHashMap<String, Mutex>()

    private fun lockFor(profileId: String): Mutex =
        extractionLocks.getOrPut(profileId) { Mutex() }

    val primaryVaultRoot: File = File(PathSafety.PRIMARY_VAULT_ROOT, PathSafety.VAULT_SUBDIR)
    val privateExternalVaultRoot: File = File(
        context.getExternalFilesDir(null) ?: context.filesDir,
        "mooddsu/${PathSafety.VAULT_SUBDIR}",
    )
    val internalVaultRoot: File = File(context.filesDir, "mooddsu/${PathSafety.VAULT_SUBDIR}")

    val allowedRoots: List<File>
        get() = listOf(
            File(PathSafety.PRIMARY_VAULT_ROOT),
            File(context.getExternalFilesDir(null) ?: context.filesDir, "mooddsu"),
            File(context.filesDir, "mooddsu"),
        )

    /**
     * Resolves the writable vault root. Prefers /data/local/tmp/mooddsu/vault/ if accessible;
     * otherwise falls back cleanly to app-private external storage.
     */
    fun resolveWritableVaultRoot(): File {
        if (canUseDirectory(primaryVaultRoot)) {
            return primaryVaultRoot
        }
        if (canUseDirectory(privateExternalVaultRoot)) {
            return privateExternalVaultRoot
        }
        internalVaultRoot.mkdirs()
        return internalVaultRoot
    }

    private fun canUseDirectory(dir: File): Boolean {
        return try {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            if (!dir.isDirectory || !dir.canWrite()) return false
            val probe = File(dir, ".mooddsu_probe")
            probe.writeText("ok")
            probe.delete()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun profileDir(profileId: String, existingPath: String? = null): File {
        require(PathSafety.isValidProfileId(profileId)) {
            "Invalid profile ID: $profileId"
        }
        val dir = if (!existingPath.isNullOrBlank()) {
            File(existingPath)
        } else {
            File(resolveWritableVaultRoot(), profileId)
        }
        return PathSafety.assertAllowedWritePath(dir, allowedRoots).apply { mkdirs() }
    }

    fun systemArchiveFile(profile: DsuProfile): File =
        PathSafety.assertAllowedWritePath(
            File(profileDir(profile.id, profile.vaultDirPath), SYSTEM_XZ_NAME),
            allowedRoots,
        )

    fun systemRawFile(profile: DsuProfile): File =
        PathSafety.assertAllowedWritePath(
            File(profileDir(profile.id, profile.vaultDirPath), SYSTEM_RAW_NAME),
            allowedRoots,
        )

    fun systemGzFile(profile: DsuProfile): File =
        PathSafety.assertAllowedWritePath(
            File(profileDir(profile.id, profile.vaultDirPath), SYSTEM_GZ_NAME),
            allowedRoots,
        )

    fun systemRawSizeFile(profile: DsuProfile): File =
        PathSafety.assertAllowedWritePath(
            File(profileDir(profile.id, profile.vaultDirPath), SYSTEM_RAW_SIZE_NAME),
            allowedRoots,
        )

    fun readSavedLogicalSystemSize(profile: DsuProfile): Long {
        val sizeFile = systemRawSizeFile(profile)
        return runCatching {
            if (sizeFile.exists()) sizeFile.readText().trim().toLongOrNull() ?: 0L else 0L
        }.getOrDefault(0L)
    }

    fun saveLogicalSystemSize(profile: DsuProfile, sizeBytes: Long) {
        if (sizeBytes <= 0L) return
        val sizeFile = systemRawSizeFile(profile)
        runCatching { sizeFile.writeText(sizeBytes.toString()) }
            .onFailure { Log.w(tag, "Could not persist system logical size: ${it.message}") }
    }

    /**
     * Packs an uncompressed/sparse `system_gsi.img` into `system.img.gz` (GZIP, `BEST_SPEED`)
     * to satisfy AOSP `com.android.dynsystem.DynamicSystemInstallationService`'s intent contract
     * (matching VegaBobo/DSU-Sideloader's `prepareImage()` behavior).
     *
     * Returns Pair(gzipFile, exactUncompressedLogicalBytesForKeySystemSize).
     */
    suspend fun packSystemToGzip(
        rawSystemFile: File,
        profile: DsuProfile,
        force: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onProgress: (percent: Int, bytesProcessed: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
    ): Pair<File, Long> = withContext(Dispatchers.IO) {
        lockFor(profile.id).withLock {
            val gzFile = systemGzFile(profile)
            val savedLogicalSize = readSavedLogicalSystemSize(profile)
            if (!force && isValidGzipFile(gzFile) && savedLogicalSize > 0L) {
                Log.i(tag, "Reusing existing valid ${gzFile.absolutePath} (${gzFile.length()} B, raw=$savedLogicalSize B)")
                onProgress(100, savedLogicalSize, savedLogicalSize)
                return@withLock gzFile to savedLogicalSize
            }

            if (!rawSystemFile.exists() || !rawSystemFile.canRead() || rawSystemFile.length() <= 0L) {
                throw IOException("Raw system image missing or unreadable: ${rawSystemFile.absolutePath}")
            }

            val parentDir = gzFile.parentFile
                ?: throw IOException("No parent dir for ${gzFile.absolutePath}")
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException("Could not create vault directory: ${parentDir.absolutePath}")
            }
            parentDir.listFiles { f -> f.isFile && f.name.endsWith(".gz.part") }
                ?.forEach { cleanupTempFile(it) }

            // Level-1 gzip shrinks ext4/sparse GSIs to ~40-60%; reserve 50% headroom (>= 1 GiB) above 15 GiB floor.
            val estimatedGzBytes = maxOf(rawSystemFile.length() / 2L, 1024L * 1024L * 1024L)
            val check = spaceGuard.checkCanAllocate(estimatedGzBytes)
            if (!check.allowed) {
                throw InsufficientSpaceException(check.message)
            }

            val result = packFileToGzip(
                rawSystemFile = rawSystemFile,
                gzOutFile = gzFile,
                allowedRoots = allowedRoots,
                spaceGuard = spaceGuard,
                force = force,
                isCancelled = isCancelled,
                onProgress = onProgress,
            )
            saveLogicalSystemSize(profile, result.second)
            result
        }
    }

    fun userdataRawFile(profile: DsuProfile): File =
        PathSafety.assertAllowedWritePath(
            File(profileDir(profile.id, profile.vaultDirPath), USERDATA_RAW_NAME),
            allowedRoots,
        )

    fun userdataZstFile(profile: DsuProfile): File =
        PathSafety.assertAllowedWritePath(
            File(profileDir(profile.id, profile.vaultDirPath), USERDATA_ZST_NAME),
            allowedRoots,
        )

    fun resolveSystemFile(profile: DsuProfile): File? {
        val dir = profileDir(profile.id, profile.vaultDirPath)
        if (profile.systemImageName.isNotBlank()) {
            val named = File(dir, profile.systemImageName)
            if (named.exists()) return named
        }
        val raw = File(dir, SYSTEM_RAW_NAME)
        if (raw.exists()) return raw
        val xz = File(dir, SYSTEM_XZ_NAME)
        if (xz.exists()) return xz
        return dir.listFiles()?.firstOrNull {
            it.name.endsWith(".img") && it.name != USERDATA_RAW_NAME ||
                it.name.endsWith(".img.xz")
        }
    }

    fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun queryDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx) ?: "imported_gsi.img"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "imported_gsi.img"
    }

    fun queryFileSize(uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && !cursor.isNull(idx)) return cursor.getLong(idx)
            }
        }
        return 0L
    }

    /**
     * Imports a local .img or .img.xz file via Android Storage Access Framework into a new
     * isolated vault profile folder after verifying the 15 GB host reserve.
     */
    suspend fun importLocalImage(
        uri: Uri,
        profileId: String,
        targetName: String,
        onProgress: (Int) -> Unit = {},
    ): ImportedFileResult = withContext(Dispatchers.IO) {
        val estimatedBytes = queryFileSize(uri).coerceAtLeast(1L)
        val check = spaceGuard.checkCanAllocate(estimatedBytes)
        if (!check.allowed) {
            throw InsufficientSpaceException(check.message)
        }

        val dir = profileDir(profileId)
        val destFile = PathSafety.assertAllowedWritePath(File(dir, targetName), allowedRoots)
        val tempFile = PathSafety.assertAllowedWritePath(File(dir, "$targetName.part"), allowedRoots)

        if (tempFile.exists()) {
            tempFile.delete()
        }

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 16)
                    var totalRead = 0L
                    var lastPct = -1
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        totalRead += read
                        if (estimatedBytes > 1L) {
                            val pct = ((totalRead * 100L) / estimatedBytes).toInt().coerceIn(0, 99)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            } ?: throw IOException("Unable to open selected file stream for $uri")

            finalizeTempFile(
                tempFile = tempFile,
                destFile = destFile,
                label = "imported file $targetName",
                spaceGuard = spaceGuard,
            )
            onProgress(100)
        } catch (e: Exception) {
            Log.e(tag, "Failed to import $targetName into ${dir.absolutePath}", e)
            cleanupTempFile(tempFile)
            throw e
        }

        ImportedFileResult(
            vaultDir = dir,
            file = destFile,
            sizeBytes = destFile.length(),
        )
    }

    /**
     * Allocates a sparse userdata_gsi.img file in the profile vault after verifying SpaceGuard.
     * Sparse allocation reserves logical size without filling physical zero blocks.
     */
    suspend fun allocateSparseUserdata(
        profile: DsuProfile,
        sizeGb: Int = profile.userdataSizeGb,
    ): File = withContext(Dispatchers.IO) {
        val targetBytes = sizeGb.toLong() * DsuProfile.GIB_BYTES
        val guardResult = spaceGuard.checkCanAllocate(targetBytes)
        if (!guardResult.allowed) {
            throw InsufficientSpaceException(guardResult.message)
        }
        val targetFile = userdataRawFile(profile)
        RandomAccessFile(targetFile, "rw").use { raf ->
            raf.setLength(targetBytes)
        }
        targetFile
    }

    /**
     * Streams an .img.xz archive into system_gsi.img inside the profile vault.
     * - Serialized per profile via [Mutex] so replaced/retried workers can never unlink each other's .part file.
     * - Skips re-extraction if a non-empty valid `system_gsi.img` already exists (unless [force] = true).
     * - Enforces SpaceGuard against an estimated 4x expansion factor (minimum 4 GiB).
     * - Checks [isCancelled] on every read chunk so cancelled workers stop immediately without corrupting state.
     */
    suspend fun extractSystemXz(
        archiveFile: File,
        profile: DsuProfile,
        force: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onProgress: (percent: Int, compressedRead: Long, totalArchiveBytes: Long, rawWritten: Long) -> Unit =
            { _, _, _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        lockFor(profile.id).withLock {
            val outFile = systemRawFile(profile)
            val parentDir = outFile.parentFile
                ?: throw IOException("Extracted image has no parent directory: ${outFile.absolutePath}")
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException("Could not create vault directory: ${parentDir.absolutePath}")
            }

            // Skip re-extracting if a previous run already extracted a valid non-empty system_gsi.img
            if (!force && outFile.exists() && outFile.length() > 0L) {
                Log.i(tag, "Reusing existing valid ${outFile.absolutePath} (${outFile.length()} B); skipping XZ extraction.")
                onProgress(100, archiveFile.length(), archiveFile.length(), outFile.length())
                return@withLock outFile
            }

            if (!archiveFile.exists() || !archiveFile.canRead() || archiveFile.length() <= 0L) {
                throw IOException(
                    "Source archive missing, unreadable, or empty: ${archiveFile.absolutePath} " +
                        "(exists=${archiveFile.exists()}, canRead=${archiveFile.canRead()}, size=${archiveFile.length()})",
                )
            }

            // Safe to clean leftover *.part files now that we hold this profile's extraction Mutex.
            parentDir.listFiles { f -> f.isFile && f.name.endsWith(".part") }
                ?.forEach { cleanupTempFile(it) }

            val estimatedRawBytes = maxOf(archiveFile.length() * 4L, 4L * DsuProfile.GIB_BYTES)
            val guardResult = spaceGuard.checkCanAllocate(estimatedRawBytes)
            if (!guardResult.allowed) {
                throw InsufficientSpaceException(guardResult.message)
            }

            extractXzToFile(
                archiveFile = archiveFile,
                outFile = outFile,
                allowedRoots = allowedRoots,
                spaceGuard = spaceGuard,
                force = force,
                isCancelled = isCancelled,
                onProgress = onProgress,
            )
        }
    }

    /**
     * Atomically moves [tempFile] into [destFile], with robust logging, parent directory creation,
     * replacement handling, and a space-guarded copy-then-delete fallback for FUSE/cross-mount paths.
     */
    fun finalizeTempFile(
        tempFile: File,
        destFile: File,
        label: String,
    ) {
        finalizeTempFile(tempFile, destFile, label, spaceGuard)
    }

    suspend fun deleteProfileVault(profile: DsuProfile): Boolean = withContext(Dispatchers.IO) {
        val dir = profileDir(profile.id, profile.vaultDirPath)
        PathSafety.assertAllowedWritePath(dir, allowedRoots)
        dir.deleteRecursively()
    }

    private class CountingInputStream(private val delegate: BufferedInputStream) : java.io.InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val value = delegate.read()
            if (value >= 0) bytesRead++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = delegate.read(b, off, len)
            if (count > 0) bytesRead += count
            return count
        }

        override fun close() = delegate.close()
    }

    companion object {
        const val SYSTEM_XZ_NAME = "system.img.xz"
        const val SYSTEM_RAW_NAME = "system_gsi.img"
        const val SYSTEM_GZ_NAME = "system.img.gz"
        const val SYSTEM_RAW_SIZE_NAME = "system_gsi.size"
        const val USERDATA_RAW_NAME = "userdata_gsi.img"
        const val USERDATA_ZST_NAME = "userdata_gsi.img.zst"
        private const val TAG = "VaultStorageManager"

        /**
         * Returns the exact logical partition size for `KEY_SYSTEM_SIZE`:
         * - Android sparse image (`0xed26ff3a`): unsparse size from header (`blockSize * totalBlocks`).
         * - Raw image (ext4/erofs): exact file byte length.
         */
        fun detectLogicalSystemSize(systemImageFile: File): Long {
            val fileLen = systemImageFile.length()
            if (fileLen <= 0L) return 0L
            return try {
                BufferedInputStream(FileInputStream(systemImageFile), 128).use { bis ->
                    val sis = SparseInputStream(bis)
                    if (sis.unsparseSize > 0L) sis.unsparseSize else fileLen
                }
            } catch (_: Throwable) {
                fileLen
            }
        }

        fun isValidGzipFile(file: File): Boolean {
            if (!file.exists() || file.length() <= 18L || !file.canRead()) return false
            return try {
                FileInputStream(file).use { input ->
                    val b0 = input.read()
                    val b1 = input.read()
                    b0 == 0x1F && b1 == 0x8B
                }
            } catch (_: Throwable) {
                false
            }
        }

        /**
         * Streams [rawSystemFile] into [gzOutFile] using single-pass GZIP (`Deflater.BEST_SPEED`),
         * matching the exact `.img.gz` format expected by AOSP's `DynamicSystemInstallationService`
         * and VegaBobo/DSU-Sideloader.
         */
        fun packFileToGzip(
            rawSystemFile: File,
            gzOutFile: File,
            allowedRoots: List<File>? = null,
            spaceGuard: SpaceGuard? = null,
            force: Boolean = false,
            isCancelled: () -> Boolean = { false },
            onProgress: (percent: Int, bytesProcessed: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
        ): Pair<File, Long> {
            val parentDir = gzOutFile.parentFile
                ?: throw IOException("No parent directory for ${gzOutFile.absolutePath}")
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException("Could not create directory: ${parentDir.absolutePath}")
            }
            if (!rawSystemFile.exists() || !rawSystemFile.canRead() || rawSystemFile.length() <= 0L) {
                throw IOException("Raw system image missing or unreadable: ${rawSystemFile.absolutePath}")
            }

            val logicalSize = detectLogicalSystemSize(rawSystemFile)
            val totalRawBytes = rawSystemFile.length().coerceAtLeast(1L)
            if (!force && isValidGzipFile(gzOutFile)) {
                onProgress(100, totalRawBytes, totalRawBytes)
                return gzOutFile to logicalSize
            }

            val rawTemp = File(parentDir, "${gzOutFile.name}.${System.nanoTime()}.gz.part")
            val tempFile = if (allowedRoots != null) {
                PathSafety.assertAllowedWritePath(rawTemp, allowedRoots)
            } else {
                rawTemp
            }

            var bytesRead = 0L
            var lastPct = -1
            Log.i(TAG, "Packing ${rawSystemFile.absolutePath} ($totalRawBytes B, logical=$logicalSize B) -> ${gzOutFile.absolutePath}")
            try {
                BufferedInputStream(FileInputStream(rawSystemFile), 1 shl 18).use { input ->
                    FileOutputStream(tempFile, false).use { rawOut ->
                        val gzipOut = object : GZIPOutputStream(rawOut, 1 shl 18) {
                            init {
                                def.setLevel(Deflater.BEST_SPEED)
                            }
                        }
                        gzipOut.use { gz ->
                            val buffer = ByteArray(1 shl 18)
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                if (isCancelled()) {
                                    throw CancellationException("GZIP packing cancelled")
                                }
                                gz.write(buffer, 0, read)
                                bytesRead += read
                                val pct = ((bytesRead * 100L) / totalRawBytes).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct, bytesRead, totalRawBytes)
                                }
                            }
                            gz.finish()
                            gz.flush()
                        }
                        runCatching { rawOut.fd.sync() }
                    }
                }
                if (!isValidGzipFile(tempFile)) {
                    throw IOException("Generated GZIP archive invalid or empty: ${tempFile.absolutePath} (size=${tempFile.length()})")
                }
                finalizeTempFile(tempFile, gzOutFile, "packed ${gzOutFile.name}", spaceGuard)
                Log.i(TAG, "Packed ${gzOutFile.name} (${gzOutFile.length()} B, KEY_SYSTEM_SIZE=$logicalSize)")
                onProgress(100, totalRawBytes, totalRawBytes)
                return gzOutFile to logicalSize
            } catch (e: CancellationException) {
                cleanupTempFile(tempFile)
                throw e
            } catch (e: Exception) {
                cleanupTempFile(tempFile)
                throw IOException("Failed to pack ${gzOutFile.name} after $bytesRead B: ${e.javaClass.simpleName}: ${e.message}", e)
            }
        }

        fun cleanupTempFile(tempFile: File) {
            try {
                if (tempFile.exists() && !tempFile.delete()) {
                    Log.w(TAG, "Failed to delete leftover temp file: ${tempFile.absolutePath}")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Exception deleting temp file ${tempFile.absolutePath}: ${t.message}")
            }
        }

        /**
         * Core XZ extraction routine shared by [VaultStorageManager.extractSystemXz] and JVM unit tests.
         * Writes strictly to a unique `.part` temp file, tracks compressed + uncompressed byte counts,
         * checks [isCancelled], validates EOF/bytesWritten > 0 and temp existence BEFORE finalizing,
         * and always cleans up the temp file on failure/cancellation.
         */
        fun extractXzToFile(
            archiveFile: File,
            outFile: File,
            allowedRoots: List<File>? = null,
            spaceGuard: SpaceGuard? = null,
            force: Boolean = false,
            isCancelled: () -> Boolean = { false },
            onProgress: (percent: Int, compressedRead: Long, totalArchiveBytes: Long, rawWritten: Long) -> Unit =
                { _, _, _, _ -> },
        ): File {
            val parentDir = outFile.parentFile
                ?: throw IOException("Extracted image has no parent directory: ${outFile.absolutePath}")
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException("Could not create directory: ${parentDir.absolutePath}")
            }

            if (!force && outFile.exists() && outFile.length() > 0L) {
                Log.i(TAG, "Skipping extraction; existing ${outFile.absolutePath} is valid (${outFile.length()} B)")
                onProgress(100, archiveFile.length(), archiveFile.length(), outFile.length())
                return outFile
            }

            if (!archiveFile.exists() || !archiveFile.canRead() || archiveFile.length() <= 0L) {
                throw IOException(
                    "Source archive missing, unreadable, or empty: ${archiveFile.absolutePath} " +
                        "(exists=${archiveFile.exists()}, canRead=${archiveFile.canRead()}, size=${archiveFile.length()})",
                )
            }

            // Use a per-invocation temp file so even if a previous run is unwinding, it cannot unlink our file.
            val rawTempFile = File(parentDir, "${outFile.name}.${System.nanoTime()}.part")
            val activeTempFile = if (allowedRoots != null) {
                PathSafety.assertAllowedWritePath(rawTempFile, allowedRoots)
            } else {
                rawTempFile
            }

            val totalArchiveBytes = archiveFile.length().coerceAtLeast(1L)
            var bytesWritten = 0L
            var compressedRead = 0L
            var lastPct = -1
            var lastLoggedPct = -10
            Log.i(TAG, "Extracting ${archiveFile.absolutePath} ($totalArchiveBytes B) -> ${activeTempFile.absolutePath}")

            try {
                CountingInputStream(BufferedInputStream(FileInputStream(archiveFile), 1 shl 16)).use { counting ->
                    XZInputStream(counting).use { xz ->
                        FileOutputStream(activeTempFile, false).use { output ->
                            val buffer = ByteArray(1 shl 17)
                            var read: Int
                            while (xz.read(buffer).also { read = it } != -1) {
                                if (isCancelled()) {
                                    throw CancellationException("Extraction cancelled by user or replaced task")
                                }
                                if (read > 0) {
                                    output.write(buffer, 0, read)
                                    bytesWritten += read
                                }
                                compressedRead = counting.bytesRead
                                val pct = ((compressedRead * 100L) / totalArchiveBytes).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct, compressedRead, totalArchiveBytes, bytesWritten)
                                    if (pct >= lastLoggedPct + 10) {
                                        lastLoggedPct = pct
                                        Log.i(
                                            TAG,
                                            "Extracting ${outFile.name}: $pct% (compressed=$compressedRead/$totalArchiveBytes B, written=$bytesWritten B)",
                                        )
                                    }
                                }
                            }
                            compressedRead = counting.bytesRead
                            output.flush()
                            runCatching { output.fd.sync() }
                                .onFailure { Log.w(TAG, "fsync warning for ${activeTempFile.name}: ${it.message}") }
                        }
                    }
                }

                if (bytesWritten <= 0L) {
                    throw IOException(
                        "XZ decompression finished with 0 bytes written from ${archiveFile.name} " +
                            "(archiveSize=$totalArchiveBytes B, compressedRead=$compressedRead B)",
                    )
                }
                if (!activeTempFile.exists() || activeTempFile.length() <= 0L) {
                    throw IOException(
                        "Extraction temp file disappeared or is empty after writing $bytesWritten B " +
                            "(path=${activeTempFile.absolutePath}, exists=${activeTempFile.exists()}, " +
                            "size=${activeTempFile.length()}, parentExists=${parentDir.exists()}, parentCanWrite=${parentDir.canWrite()})",
                    )
                }
                if (activeTempFile.length() != bytesWritten) {
                    throw IOException(
                        "Extraction temp file size mismatch: diskSize=${activeTempFile.length()} B != bytesWritten=$bytesWritten B",
                    )
                }

                finalizeTempFile(
                    tempFile = activeTempFile,
                    destFile = outFile,
                    label = "extracted ${outFile.name}",
                    spaceGuard = spaceGuard,
                )
                Log.i(TAG, "Extracted ${outFile.name} ready (${outFile.length()} B) from $compressedRead compressed B")
                onProgress(100, totalArchiveBytes, totalArchiveBytes, outFile.length())
                return outFile
            } catch (e: CancellationException) {
                Log.w(TAG, "Extraction cancelled for ${archiveFile.name} after $bytesWritten B written")
                cleanupTempFile(activeTempFile)
                throw e
            } catch (e: Exception) {
                val rootCause = generateSequence<Throwable>(e) { it.cause }.last()
                fun describe(t: Throwable): String {
                    val m = t.message?.takeIf { it.isNotBlank() } ?: when (t) {
                        is java.io.EOFException -> "unexpected end of XZ stream"
                        else -> t.javaClass.simpleName
                    }
                    return "${t.javaClass.simpleName}: $m"
                }
                val detail = if (rootCause !== e) {
                    "${describe(e)} (cause: ${describe(rootCause)})"
                } else {
                    describe(e)
                }
                Log.e(
                    TAG,
                    "extractXzToFile failed after $bytesWritten B written ($compressedRead/$totalArchiveBytes compressed B): $detail",
                    e,
                )
                cleanupTempFile(activeTempFile)
                throw IOException("Extraction failed after $bytesWritten B: $detail", e)
            }
        }

        /**
         * Shared finalization helper usable from workers and unit tests.
         * Order:
         *   1. Verify temp exists and is non-empty.
         *   2. Ensure dest parent directory exists and is writable.
         *   3. Try Files.move(ATOMIC_MOVE, REPLACE_EXISTING).
         *   4. Try Files.move(REPLACE_EXISTING).
         *   5. Delete dest (logging failure) and try File.renameTo().
         *   6. Copy-then-verify-then-delete fallback (space-guarded when [spaceGuard] is provided).
         */
        fun finalizeTempFile(
            tempFile: File,
            destFile: File,
            label: String,
            spaceGuard: SpaceGuard? = null,
        ) {
            val tempLen = tempFile.length()
            if (!tempFile.exists() || tempLen <= 0L) {
                throw IOException(
                    "Failed to finalize $label: temp file missing or empty " +
                        "(${tempFile.absolutePath}, exists=${tempFile.exists()}, size=$tempLen)",
                )
            }

            val parentDir = destFile.parentFile
                ?: throw IOException("Failed to finalize $label: no parent directory for ${destFile.absolutePath}")
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException(
                    "Failed to finalize $label: could not create parent directory ${parentDir.absolutePath}",
                )
            }
            if (!parentDir.isDirectory || !parentDir.canWrite()) {
                throw IOException(
                    "Failed to finalize $label: parent directory not writable " +
                        "(${parentDir.absolutePath}, isDir=${parentDir.isDirectory}, canWrite=${parentDir.canWrite()})",
                )
            }

            val moveErrors = mutableListOf<String>()

            // Attempt 1: Atomic NIO move
            try {
                Files.move(
                    tempFile.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                if (destFile.exists() && destFile.length() == tempLen) return
                moveErrors.add("ATOMIC_MOVE reported success but dest size mismatch (${destFile.length()} != $tempLen)")
            } catch (e: AtomicMoveNotSupportedException) {
                moveErrors.add("ATOMIC_MOVE unsupported: ${e.message}")
            } catch (e: IOException) {
                moveErrors.add("ATOMIC_MOVE failed (${e.javaClass.simpleName}): ${e.message}")
                Log.w(TAG, "ATOMIC_MOVE failed for $label (${tempFile.name} -> ${destFile.name}): ${e.message}")
            }

            // Attempt 2: Non-atomic NIO move replacing existing file
            if (tempFile.exists()) {
                try {
                    Files.move(
                        tempFile.toPath(),
                        destFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    if (destFile.exists() && destFile.length() == tempLen) return
                    moveErrors.add("Files.move reported success but dest size mismatch (${destFile.length()} != $tempLen)")
                } catch (e: IOException) {
                    moveErrors.add("Files.move failed (${e.javaClass.simpleName}): ${e.message}")
                    Log.w(TAG, "Files.move failed for $label: ${e.message}")
                }
            }

            // Attempt 3: Classic delete + renameTo
            if (destFile.exists()) {
                val deleted = destFile.delete()
                if (!deleted) {
                    val msg = "delete() returned false for existing ${destFile.absolutePath}"
                    moveErrors.add(msg)
                    Log.w(TAG, msg)
                }
            }
            if (tempFile.exists() && tempFile.renameTo(destFile)) {
                if (destFile.exists() && destFile.length() == tempLen) return
                moveErrors.add("renameTo returned true but dest size mismatch (${destFile.length()} != $tempLen)")
            } else {
                moveErrors.add(
                    "renameTo returned false (tempExists=${tempFile.exists()}, destExists=${destFile.exists()}, " +
                        "parentCanWrite=${parentDir.canWrite()})",
                )
            }

            // Attempt 4: Copy-then-verify-then-delete fallback (e.g., cross-mount or quirky FUSE)
            if (spaceGuard != null) {
                val check = spaceGuard.checkCanAllocate(tempLen)
                if (!check.allowed) {
                    val details = moveErrors.joinToString("; ")
                    throw IOException(
                        "Failed to finalize $label (move attempts: $details); copy fallback blocked: ${check.message}",
                    )
                }
            }

            Log.w(TAG, "Falling back to copy-then-delete for $label: ${moveErrors.joinToString("; ")}")
            try {
                FileInputStream(tempFile).use { input ->
                    FileOutputStream(destFile, false).use { output ->
                        val buffer = ByteArray(1 shl 17)
                        var copied = 0L
                        var n: Int
                        while (input.read(buffer).also { n = it } != -1) {
                            output.write(buffer, 0, n)
                            copied += n
                        }
                        output.flush()
                        runCatching { output.fd.sync() }
                        if (copied != tempLen) {
                            throw IOException("Copy fallback byte count mismatch: copied=$copied expected=$tempLen")
                        }
                    }
                }
                if (!destFile.exists() || destFile.length() != tempLen) {
                    throw IOException("Copy fallback verification failed: destSize=${destFile.length()} expected=$tempLen")
                }
                cleanupTempFile(tempFile)
            } catch (copyErr: Exception) {
                cleanupTempFile(destFile)
                val details = moveErrors.joinToString("; ")
                val errMsg = "Failed to finalize $label: copy fallback failed " +
                    "(${copyErr.javaClass.simpleName}: ${copyErr.message}); prior move errors: $details"
                Log.e(TAG, errMsg, copyErr)
                throw IOException(errMsg, copyErr)
            }
        }
    }
}

data class ImportedFileResult(
    val vaultDir: File,
    val file: File,
    val sizeBytes: Long,
)

class InsufficientSpaceException(message: String) : IllegalStateException(message)
