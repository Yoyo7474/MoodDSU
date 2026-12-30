package com.mooddsu.app.core

import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Multithreaded Zstandard streaming compression, decompression, and integrity verification
 * powered by bundled native ARM64/multi-ABI `zstd-jni` (no external binary required).
 *
 * Sparse zero blocks in `userdata_gsi.img` compress dramatically with zstd -3/-6 + frame checksums.
 */
object ZstdEngine {

    private const val IO_BUFFER_BYTES = 1 shl 18 // 256 KiB

    fun recommendedWorkers(): Int {
        return Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
    }

    /**
     * Compresses [source] into [destination] using multithreaded zstd with xxHash64 checksums enabled.
     */
    fun compressFile(
        source: File,
        destination: File,
        level: Int = 3,
        workers: Int = recommendedWorkers(),
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ) {
        val total = source.length().coerceAtLeast(1L)
        val clampedLevel = level.coerceIn(1, 19)
        BufferedInputStream(FileInputStream(source), IO_BUFFER_BYTES).use { input ->
            BufferedOutputStream(FileOutputStream(destination), IO_BUFFER_BYTES).use { rawOut ->
                ZstdOutputStream(rawOut, clampedLevel).use { zstdOut ->
                    zstdOut.setChecksum(true)
                    zstdOut.setWorkers(workers.coerceAtLeast(1))
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    var processed = 0L
                    var lastPct = -1
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        if (isCancelled()) {
                            throw InterruptedException("Compression cancelled")
                        }
                        zstdOut.write(buffer, 0, read)
                        processed += read
                        val pct = ((processed * 100L) / total).toInt().coerceIn(0, 99)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                    zstdOut.flush()
                }
            }
        }
        onProgress(100)
    }

    /**
     * Equivalent of `zstd -t`: streams through the entire compressed archive and verifies
     * every frame + xxHash64 checksum without writing uncompressed data to disk.
     */
    fun verifyArchive(
        archive: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ): Boolean {
        val total = archive.length().coerceAtLeast(1L)
        return try {
            CountingStream(BufferedInputStream(FileInputStream(archive), IO_BUFFER_BYTES)).use { counting ->
                ZstdInputStream(counting).use { zstdIn ->
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    var lastPct = -1
                    while (zstdIn.read(buffer) != -1) {
                        if (isCancelled()) return false
                        val pct = ((counting.bytesRead * 100L) / total).toInt().coerceIn(0, 99)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
            onProgress(100)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Decompresses [archive] into [destination] while verifying checksums on the fly.
     */
    fun decompressFile(
        archive: File,
        destination: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ) {
        val total = archive.length().coerceAtLeast(1L)
        CountingStream(BufferedInputStream(FileInputStream(archive), IO_BUFFER_BYTES)).use { counting ->
            ZstdInputStream(counting).use { zstdIn ->
                BufferedOutputStream(FileOutputStream(destination), IO_BUFFER_BYTES).use { out ->
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    var lastPct = -1
                    var read: Int
                    while (zstdIn.read(buffer).also { read = it } != -1) {
                        if (isCancelled()) {
                            throw InterruptedException("Decompression cancelled")
                        }
                        out.write(buffer, 0, read)
                        val pct = ((counting.bytesRead * 100L) / total).toInt().coerceIn(0, 99)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                    out.flush()
                }
            }
        }
        onProgress(100)
    }

    private class CountingStream(private val delegate: BufferedInputStream) : java.io.InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val v = delegate.read()
            if (v >= 0) bytesRead++
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }

        override fun close() = delegate.close()
    }
}
