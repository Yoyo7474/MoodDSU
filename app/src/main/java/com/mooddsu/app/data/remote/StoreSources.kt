package com.mooddsu.app.data.remote

/**
 * Single editable list of GitHub repositories / owners powering the built-in GSI Store.
 *
 * Pre-seeded repository names were verified against GitHub's public REST API:
 * - Doze-off/EvoX_treble (Evolution X 12.4, A17 QPR0)
 * - Doze-off/Derpfest_treble (DerpFest 17.0, A17 QPR0)
 * - Doze-off/crdroid_gsi_treble (crDroid 13.1, A17 QPR0)
 * - Doze-off/ProjectInfinity-X_gsi (Project Infinity X 4.3, A17 QPR0)
 * - phhusson/treble_experimentations (classic Phh AOSP GSIs)
 * - TrebleDroid/treble_experimentations (TrebleDroid CI GSIs)
 */
enum class StoreSourceKind {
    GITHUB_REPO,
    GITHUB_USER_OR_ORG,
}

data class StoreSource(
    val id: String,
    val displayName: String,
    val kind: StoreSourceKind = StoreSourceKind.GITHUB_REPO,
    val description: String = "",
    val isCustom: Boolean = false,
) {
    val owner: String
        get() = id.substringBefore("/")

    val repoName: String?
        get() = if (id.contains("/")) id.substringAfter("/").takeIf { it.isNotBlank() } else null
}

object StoreSources {
    val PRE_SEEDED: List<StoreSource> = listOf(
        StoreSource(
            id = "Doze-off/EvoX_treble",
            displayName = "Evolution X (Doze-off)",
            kind = StoreSourceKind.GITHUB_REPO,
            description = "Evolution X 12.4 / A17 Treble GSI builds",
        ),
        StoreSource(
            id = "Doze-off/Derpfest_treble",
            displayName = "DerpFest (Doze-off)",
            kind = StoreSourceKind.GITHUB_REPO,
            description = "DerpFest 17.0 / A17 Treble GSI builds",
        ),
        StoreSource(
            id = "Doze-off/crdroid_gsi_treble",
            displayName = "crDroid (Doze-off)",
            kind = StoreSourceKind.GITHUB_REPO,
            description = "crDroid 13.1 / A17 Treble GSI builds",
        ),
        StoreSource(
            id = "Doze-off/ProjectInfinity-X_gsi",
            displayName = "Project Infinity X (Doze-off)",
            kind = StoreSourceKind.GITHUB_REPO,
            description = "Infinity X 4.3 / A17 Treble GSI builds",
        ),
        StoreSource(
            id = "phhusson/treble_experimentations",
            displayName = "phhusson AOSP Treble",
            kind = StoreSourceKind.GITHUB_REPO,
            description = "Upstream Phh AOSP reference GSIs",
        ),
        StoreSource(
            id = "TrebleDroid/treble_experimentations",
            displayName = "TrebleDroid CI",
            kind = StoreSourceKind.GITHUB_REPO,
            description = "TrebleDroid AOSP 15/16+ CI GSIs",
        ),
    )

    private val OWNER_REPO_REGEX = Regex("^[a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+$")
    private val OWNER_ONLY_REGEX = Regex("^[a-zA-Z0-9._-]+$")

    /**
     * Accepts "owner/repo", "https://github.com/owner/repo", or "owner".
     * Returns normalized ID or null if invalid.
     */
    fun normalizeInput(raw: String): Pair<String, StoreSourceKind>? {
        val trimmed = raw.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .trim('/')
            .substringBefore("/releases")
            .substringBefore("?")
            .removeSuffix(".git")

        return when {
            OWNER_REPO_REGEX.matches(trimmed) -> trimmed to StoreSourceKind.GITHUB_REPO
            OWNER_ONLY_REGEX.matches(trimmed) -> trimmed to StoreSourceKind.GITHUB_USER_OR_ORG
            else -> null
        }
    }
}
