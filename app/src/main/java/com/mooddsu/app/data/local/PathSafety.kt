package com.mooddsu.app.data.local

import java.io.File

/**
 * Runtime hard-boundary guard enforcing MoodDSU's critical safety constraint:
 * All file writes and deletions must stay strictly under /data/local/tmp/mooddsu/
 * or the app's own private storage directory. Never allow writes to /system,
 * /vendor, /boot, /super, /metadata, /data/gsi, or arbitrary host paths.
 */
object PathSafety {
    const val PRIMARY_VAULT_ROOT = "/data/local/tmp/mooddsu"
    const val VAULT_SUBDIR = "vault"

    private val FORBIDDEN_PREFIXES = listOf(
        "/system",
        "/vendor",
        "/product",
        "/system_ext",
        "/odm",
        "/boot",
        "/super",
        "/metadata",
        "/dev/block",
        "/data/gsi",
        "/data/system",
        "/data/misc",
        "/data/property",
    )

    private val SAFE_PROFILE_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$")

    fun sanitizeProfileId(raw: String): String {
        val cleaned = raw.lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-', '_')
            .take(48)
        return cleaned.ifBlank { "profile-${System.currentTimeMillis()}" }
    }

    fun isValidProfileId(id: String): Boolean = SAFE_PROFILE_ID_REGEX.matches(id)

    fun assertAllowedWritePath(candidate: File, allowedRoots: List<File>): File {
        val canonical = candidate.canonicalPath
        require(!candidate.path.contains("..")) {
            "Rejected path containing traversal sequence: ${candidate.path}"
        }
        FORBIDDEN_PREFIXES.forEach { prefix ->
            require(canonical != prefix && !canonical.startsWith("$prefix/")) {
                "Safety violation: refusing write/delete to protected path $canonical"
            }
        }
        val insideAllowedRoot = allowedRoots.any { root ->
            val rootCanonical = root.canonicalPath
            canonical == rootCanonical || canonical.startsWith("$rootCanonical/")
        }
        require(insideAllowedRoot) {
            "Safety violation: path $canonical is outside allowed MoodDSU vault roots"
        }
        return candidate
    }
}
