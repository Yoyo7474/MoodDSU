package com.mooddsu.app.service

import android.app.IActivityManager
import android.content.Intent
import android.gsi.GsiProgress
import android.gsi.IGsiService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemProperties
import android.os.image.IDynamicSystemService
import android.util.Log
import com.mooddsu.app.BuildConfig
import com.mooddsu.app.IPrivilegedService
import com.mooddsu.app.data.local.PathSafety
import com.mooddsu.app.data.local.VaultStorageManager
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.system.exitProcess

/**
 * Privileged binder service shared by both libsu RootService (uid 0) and
 * Shizuku UserService (uid 2000 shell or uid 0 root).
 *
 * SAFETY CONTRACT:
 * - Only allowlisted `gsi_tool` subcommands are accepted.
 * - No `dd`, `fastboot`, `blockdev`, `sgdisk`, or `/metadata` / `/system` / `/vendor` writes.
 * - Directory creation is strictly restricted under /data/local/tmp/mooddsu/.
 */
class PrivilegedService : IPrivilegedService.Stub() {

    private val tag = "MoodDsuPrivilegedSvc"

    private val allowedGsiToolCommands = setOf(
        "status",
        "enable -s", // One-shot / single-boot (SAFE DEFAULT in AOSP gsi_tool)
        "enable",    // Sticky mode (persists across reboots until disabled)
        "disable",
        "wipe",
    )

    override fun exit() {
        destroy()
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    private fun getBinder(service: String): IBinder {
        val serviceManager = Class.forName("android.os.ServiceManager")
        return HiddenApiBypass.invoke(serviceManager, null, "getService", service) as IBinder
    }

    override fun setDynProp() {
        runCatching {
            SystemProperties.set("persist.sys.fflag.override.settings_dynamic_system", "true")
        }.onFailure {
            Log.w(tag, "Unable to set dynamic_system fflag: ${it.message}")
        }
    }

    private var activityManager: IActivityManager? = null

    private fun requireActivityManager(): IActivityManager {
        return activityManager ?: IActivityManager.Stub.asInterface(getBinder("activity")).also {
            activityManager = it
        }
    }

    override fun startActivity(intent: Intent?) {
        if (intent == null) return
        val am = requireActivityManager()
        val callerPackage = if (uid == 2000 || uid == 0) "com.android.shell" else BuildConfig.APPLICATION_ID
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            am.startActivityAsUserWithFeature(
                null,
                callerPackage,
                null,
                intent,
                null,
                null,
                null,
                0,
                0,
                null,
                null,
                0,
            )
        } else {
            am.startActivityAsUser(
                null,
                callerPackage,
                intent,
                null,
                null,
                null,
                0,
                0,
                null,
                null,
                0,
            )
        }
    }

    override fun forceStopPackage(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        requireActivityManager().forceStopPackage(packageName, 0)
    }

    override fun execGsiTool(args: String?): String {
        val normalized = args?.trim().orEmpty()
        require(normalized in allowedGsiToolCommands) {
            "Rejected disallowed gsi_tool arguments: '$normalized'"
        }
        val argv = listOf("gsi_tool") + normalized.split(" ").filter { it.isNotBlank() }
        return try {
            val process = ProcessBuilder(argv).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val code = process.waitFor()
            if (code == 0) output else "EXIT($code): $output"
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }

    override fun execReboot(): String {
        return try {
            val svcProc = ProcessBuilder("svc", "power", "reboot").redirectErrorStream(true).start()
            val svcOut = svcProc.inputStream.bufferedReader().use { it.readText() }.trim()
            val svcCode = svcProc.waitFor()
            if (svcCode == 0) return "OK"

            val rebootProc = ProcessBuilder("reboot").redirectErrorStream(true).start()
            val rebootOut = rebootProc.inputStream.bufferedReader().use { it.readText() }.trim()
            val rebootCode = rebootProc.waitFor()
            if (rebootCode == 0) "OK"
            else "EXIT($svcCode/$rebootCode): ${listOf(svcOut, rebootOut).filter { it.isNotBlank() }.joinToString(" | ")}"
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }

    override fun ensureVaultDirectory(relativePath: String?): Boolean {
        val rel = relativePath?.trim()?.trimStart('/') ?: ""
        if (rel.contains("..")) return false
        val root = File(PathSafety.PRIMARY_VAULT_ROOT)
        val target = if (rel.isEmpty()) root else File(root, rel)
        return try {
            val checked = PathSafety.assertAllowedWritePath(target, listOf(root))
            val ok = checked.exists() || checked.mkdirs()
            if (ok) {
                checked.setReadable(true, false)
                checked.setExecutable(true, false)
            }
            ok
        } catch (e: Exception) {
            Log.w(tag, "ensureVaultDirectory rejected: ${e.message}")
            false
        }
    }

    override fun findZstdBinary(): String {
        val candidates = listOf(
            "/system/bin/zstd",
            "/system/xbin/zstd",
            "/vendor/bin/zstd",
            "/data/adb/ksu/bin/zstd",
            "/data/adb/ap/bin/zstd",
            "/data/adb/magisk/zstd",
        )
        return candidates.firstOrNull { File(it).let { f -> f.exists() && f.canExecute() } }.orEmpty()
    }

    override fun stageSystemImageFromFd(
        profileId: String?,
        fileName: String?,
        sourceFd: ParcelFileDescriptor?,
        expectedSize: Long,
    ): Boolean {
        val allowedNames = setOf(
            VaultStorageManager.SYSTEM_GZ_NAME,
            VaultStorageManager.SYSTEM_RAW_NAME,
            "system.zip",
        )
        val safeName = fileName?.trim().orEmpty()
        if (profileId.isNullOrBlank() ||
            !PathSafety.isValidProfileId(profileId) ||
            safeName !in allowedNames ||
            sourceFd == null
        ) {
            Log.e(
                tag,
                "stageSystemImageFromFd rejected invalid args (profileId=$profileId, fileName=$safeName, fdNull=${sourceFd == null})",
            )
            return false
        }
        val root = File(PathSafety.PRIMARY_VAULT_ROOT)
        val stageDir = PathSafety.assertAllowedWritePath(File(root, "staging/$profileId"), listOf(root))
        val destFile = PathSafety.assertAllowedWritePath(File(stageDir, safeName), listOf(root))
        val tempFile = PathSafety.assertAllowedWritePath(File(stageDir, "$safeName.${System.nanoTime()}.part"), listOf(root))
        return try {
            ensureWorldTraversable(root)
            ensureWorldTraversable(File(root, "staging"))
            ensureWorldTraversable(stageDir)
            stageDir.listFiles { f -> f.isFile && f.name.endsWith(".part") }
                ?.forEach { VaultStorageManager.cleanupTempFile(it) }

            ParcelFileDescriptor.AutoCloseInputStream(sourceFd).use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(1 shl 17)
                    var copied = 0L
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        copied += read
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                    if (expectedSize > 0L && copied != expectedSize) {
                        throw IOException("Staged image size mismatch: copied=$copied expected=$expectedSize")
                    }
                }
            }
            VaultStorageManager.finalizeTempFile(tempFile, destFile, "staged $safeName", spaceGuard = null)
            applyReadableFileMode(destFile)
            Log.i(tag, "Staged ${destFile.absolutePath} (${destFile.length()} B) with mode 0644")
            true
        } catch (e: Exception) {
            Log.e(tag, "stageSystemImageFromFd failed for $profileId/$safeName: ${e.javaClass.simpleName}: ${e.message}", e)
            VaultStorageManager.cleanupTempFile(tempFile)
            false
        }
    }

    override fun ensureReadableStagingFile(relativePath: String?): Boolean {
        val rel = relativePath?.trim()?.trimStart('/') ?: return false
        if (rel.isEmpty() || rel.contains("..")) return false
        val root = File(PathSafety.PRIMARY_VAULT_ROOT)
        return try {
            val target = PathSafety.assertAllowedWritePath(File(root, rel), listOf(root))
            if (!target.exists() || !target.isFile) return false
            var dir: File? = target.parentFile
            while (dir != null && dir.canonicalPath.startsWith(root.canonicalPath)) {
                ensureWorldTraversable(dir)
                if (dir.canonicalPath == root.canonicalPath) break
                dir = dir.parentFile
            }
            applyReadableFileMode(target)
            true
        } catch (e: Exception) {
            Log.w(tag, "ensureReadableStagingFile failed for $rel: ${e.message}")
            false
        }
    }

    override fun clearStagedImage(profileId: String?): Boolean {
        if (profileId.isNullOrBlank() || !PathSafety.isValidProfileId(profileId)) return false
        val root = File(PathSafety.PRIMARY_VAULT_ROOT)
        return try {
            val stageDir = PathSafety.assertAllowedWritePath(File(root, "staging/$profileId"), listOf(root))
            !stageDir.exists() || stageDir.deleteRecursively()
        } catch (e: Exception) {
            Log.w(tag, "clearStagedImage failed for $profileId: ${e.message}")
            false
        }
    }

    override fun getReadableFileSize(relativePath: String?): Long {
        val rel = relativePath?.trim()?.trimStart('/') ?: return -1L
        if (rel.isEmpty() || rel.contains("..")) return -1L
        val root = File(PathSafety.PRIMARY_VAULT_ROOT)
        return try {
            val target = PathSafety.assertAllowedWritePath(File(root, rel), listOf(root))
            if (target.exists() && target.isFile && target.canRead()) target.length() else -1L
        } catch (e: Exception) {
            Log.w(tag, "getReadableFileSize failed for $rel: ${e.message}")
            -1L
        }
    }

    private fun ensureWorldTraversable(dir: File) {
        if (!dir.exists()) dir.mkdirs()
        dir.setReadable(true, false)
        dir.setExecutable(true, false)
        runCatching { ProcessBuilder("chmod", "755", dir.absolutePath).start().waitFor() }
    }

    private fun applyReadableFileMode(file: File) {
        file.setReadable(true, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
        runCatching { ProcessBuilder("chmod", "644", file.absolutePath).start().waitFor() }
    }

    private var dynamicSystem: IDynamicSystemService? = null

    private fun requireDynamicSystem(): IDynamicSystemService {
        return dynamicSystem ?: IDynamicSystemService.Stub.asInterface(getBinder("dynamic_system")).also {
            dynamicSystem = it
        }
    }

    override fun getInstallationProgress(): GsiProgress? = requireDynamicSystem().installationProgress

    override fun abort(): Boolean = requireDynamicSystem().abort()

    override fun isInUse(): Boolean = requireDynamicSystem().isInUse

    override fun isInstalled(): Boolean = requireDynamicSystem().isInstalled

    override fun isEnabled(): Boolean = requireDynamicSystem().isEnabled

    override fun remove(): Boolean = requireDynamicSystem().remove()

    override fun setEnable(enable: Boolean, oneShot: Boolean): Boolean =
        requireDynamicSystem().setEnable(enable, oneShot)

    override fun finishInstallation(): Boolean = requireDynamicSystem().finishInstallation()

    override fun startInstallation(dsuSlot: String?): Boolean =
        requireDynamicSystem().startInstallation(dsuSlot ?: "dsu")

    override fun createPartition(name: String?, size: Long, readOnly: Boolean): Int {
        if (name.isNullOrBlank()) return IGsiService.INSTALL_ERROR_GENERIC
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val result = HiddenApiBypass.invoke(
                requireDynamicSystem().javaClass,
                requireDynamicSystem(),
                "createPartition",
                name,
                size,
                readOnly,
            )
            if (result as? Boolean == true) IGsiService.INSTALL_OK else IGsiService.INSTALL_ERROR_GENERIC
        } else {
            requireDynamicSystem().createPartition(name, size, readOnly)
        }
    }

    override fun closePartition(): Boolean {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) return true
        return requireDynamicSystem().closePartition()
    }

    override fun setAshmem(fd: ParcelFileDescriptor?, size: Long): Boolean {
        if (fd == null) return false
        return requireDynamicSystem().setAshmem(fd, size)
    }

    override fun submitFromAshmem(bytes: Long): Boolean =
        requireDynamicSystem().submitFromAshmem(bytes)

    override fun suggestScratchSize(): Long = requireDynamicSystem().suggestScratchSize()
}
