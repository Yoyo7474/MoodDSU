package com.mooddsu.app.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.mooddsu.app.BuildConfig
import com.mooddsu.app.IPrivilegedService
import com.mooddsu.app.service.PrivilegedRootService
import com.mooddsu.app.service.PrivilegedService
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

enum class PrivilegeMode {
    ROOT,
    SHIZUKU,
    NONE,
}

data class PrivilegeState(
    val mode: PrivilegeMode = PrivilegeMode.NONE,
    val rootSolution: String? = null,
    val isServiceBound: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val zstdBinaryPath: String? = null,
) {
    val label: String
        get() = when (mode) {
            PrivilegeMode.ROOT -> rootSolution?.let { "Root ($it)" } ?: "Root"
            PrivilegeMode.SHIZUKU -> "Shizuku (single-slot)"
            PrivilegeMode.NONE -> "Unprivileged"
        }

    val supportsMultiSlotStashing: Boolean
        get() = mode == PrivilegeMode.ROOT
}

/**
 * Detects and abstracts Root (libsu / KernelSU / Magisk / APatch) vs Shizuku.
 *
 * Root mode binds [PrivilegedRootService] for direct IDynamicSystemService + gsi_tool access
 * and supports multi-slot userdata stashing into /data/local/tmp/mooddsu/vault/.
 *
 * Shizuku mode degrades gracefully to single active DSU slot management via gsi_tool and
 * VerificationActivity handoff.
 */
class PrivilegeManager(private val context: Context) {

    private val tag = "PrivilegeManager"

    private val _state = MutableStateFlow(PrivilegeState())
    val state: StateFlow<PrivilegeState> = _state.asStateFlow()

    @Volatile
    private var boundService: IPrivilegedService? = null

    private val rootConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            boundService = IPrivilegedService.Stub.asInterface(service)
            val zstdPath = runCatching { boundService?.findZstdBinary() }.getOrNull()?.takeIf { it.isNotBlank() }
            _state.value = _state.value.copy(
                mode = PrivilegeMode.ROOT,
                isServiceBound = true,
                zstdBinaryPath = zstdPath,
            )
            runCatching { boundService?.ensureVaultDirectory("vault") }
            Log.i(tag, "RootService connected (uid=${runCatching { boundService?.uid }.getOrNull()})")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            _state.value = _state.value.copy(isServiceBound = false)
        }
    }

    private val shizukuConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            boundService = IPrivilegedService.Stub.asInterface(service)
            val uid = runCatching { boundService?.uid }.getOrDefault(-1)
            val mode = if (uid == 0) PrivilegeMode.ROOT else PrivilegeMode.SHIZUKU
            val zstdPath = runCatching { boundService?.findZstdBinary() }.getOrNull()?.takeIf { it.isNotBlank() }
            _state.value = _state.value.copy(
                mode = mode,
                isServiceBound = true,
                shizukuAvailable = true,
                shizukuPermissionGranted = true,
                zstdBinaryPath = zstdPath,
            )
            runCatching { boundService?.ensureVaultDirectory("vault") }
            Log.i(tag, "Shizuku UserService connected (uid=$uid)")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            _state.value = _state.value.copy(isServiceBound = false)
        }
    }

    private val shizukuArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, PrivilegedService::class.java.name))
            .daemon(false)
            .processNameSuffix("privileged_service")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    fun currentService(): IPrivilegedService? = boundService

    suspend fun refreshPrivilegeState() = withContext(Dispatchers.IO) {
        val isRoot = runCatching {
            val shell = Shell.getShell()
            shell.isRoot
        }.getOrDefault(false)

        val rootSolution = if (isRoot) detectRootSolution() else null
        val shizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val shizukuGranted = if (shizukuRunning) {
            runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else {
            false
        }

        val mode = when {
            isRoot -> PrivilegeMode.ROOT
            shizukuGranted -> PrivilegeMode.SHIZUKU
            else -> PrivilegeMode.NONE
        }

        _state.value = _state.value.copy(
            mode = mode,
            rootSolution = rootSolution,
            shizukuAvailable = shizukuRunning,
            shizukuPermissionGranted = shizukuGranted,
            isServiceBound = boundService != null,
        )

        if (isRoot && boundService == null) {
            bindRootService()
        } else if (shizukuGranted && boundService == null) {
            bindShizukuService()
        }
    }

    fun bindRootService() {
        runCatching {
            val intent = Intent(context, PrivilegedRootService::class.java)
            RootService.bind(intent, rootConnection)
        }.onFailure {
            Log.w(tag, "RootService bind failed: ${it.message}")
        }
    }

    fun bindShizukuService() {
        runCatching {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Shizuku.bindUserService(shizukuArgs, shizukuConnection)
            }
        }.onFailure {
            Log.w(tag, "Shizuku bindUserService failed: ${it.message}")
        }
    }

    fun requestShizukuPermission(requestCode: Int = SHIZUKU_REQUEST_CODE) {
        runCatching {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindShizukuService()
            } else {
                Shizuku.requestPermission(requestCode)
            }
        }
    }

    private fun detectRootSolution(): String {
        return try {
            val out = Shell.cmd(
                "if [ -d /data/adb/ksu ] || command -v ksud >/dev/null 2>&1; then echo KernelSU; " +
                    "elif [ -d /data/adb/ap ] || command -v apd >/dev/null 2>&1; then echo APatch; " +
                    "elif [ -d /data/adb/magisk ] || command -v magisk >/dev/null 2>&1; then echo Magisk; " +
                    "else echo Superuser; fi",
            ).exec().out.firstOrNull()?.trim()
            out?.takeIf { it.isNotBlank() } ?: "Superuser"
        } catch (_: Throwable) {
            "Superuser"
        }
    }

    /**
     * Runs an allowlisted gsi_tool command through Root shell (libsu) or bound Shizuku service.
     */
    suspend fun execGsiTool(args: String): Result<String> = withContext(Dispatchers.IO) {
        val allowed = setOf("status", "enable -s", "enable", "disable", "wipe")
        val normalized = args.trim()
        if (normalized !in allowed) {
            return@withContext Result.failure(
                SecurityException("Disallowed gsi_tool command: $normalized"),
            )
        }
        try {
            val svc = boundService
            if (svc != null) {
                val out = svc.execGsiTool(normalized).orEmpty()
                return@withContext if (out.startsWith("ERROR:") || out.startsWith("EXIT(")) {
                    Result.failure(IllegalStateException(out))
                } else {
                    Result.success(out)
                }
            }
            if (_state.value.mode == PrivilegeMode.ROOT) {
                val res = Shell.cmd("gsi_tool $normalized").exec()
                val out = (res.out + res.err).joinToString("\n").trim()
                return@withContext if (res.isSuccess) {
                    Result.success(out)
                } else {
                    Result.failure(IllegalStateException(out.ifBlank { "gsi_tool exited ${res.code}" }))
                }
            }
            Result.failure(IllegalStateException("Grant Root or Shizuku access to run gsi_tool $normalized"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun requestReboot(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val svc = boundService
            if (svc != null) {
                val out = svc.execReboot().orEmpty()
                return@withContext if (out == "OK") {
                    Result.success(Unit)
                } else {
                    Result.failure(
                        IllegalStateException(
                            "Reboot failed (${out.ifBlank { "no output" }}). You can reboot manually from the power menu to boot the armed DSU.",
                        ),
                    )
                }
            }
            when (_state.value.mode) {
                PrivilegeMode.ROOT -> {
                    val res = Shell.cmd("svc power reboot || reboot").exec()
                    if (res.isSuccess) Result.success(Unit)
                    else Result.failure(IllegalStateException("Reboot command failed (${res.code})"))
                }
                PrivilegeMode.SHIZUKU -> {
                    Result.failure(
                        IllegalStateException(
                            "Shizuku service is not bound yet. Tap Refresh or reboot from the power menu.",
                        ),
                    )
                }
                PrivilegeMode.NONE -> {
                    Result.failure(IllegalStateException("No privileged access available"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        const val SHIZUKU_REQUEST_CODE = 7101
    }
}
