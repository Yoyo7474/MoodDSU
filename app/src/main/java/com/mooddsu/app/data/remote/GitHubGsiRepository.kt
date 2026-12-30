package com.mooddsu.app.data.remote

import android.content.Context
import android.util.Log
import com.mooddsu.app.data.local.AppPreferences
import com.mooddsu.app.data.local.CustomSourceDao
import com.mooddsu.app.data.local.CustomSourceEntity
import com.mooddsu.app.data.local.HttpEtagDao
import com.mooddsu.app.data.local.HttpEtagEntity
import com.mooddsu.app.data.local.StoreCacheDao
import com.mooddsu.app.data.local.StoreReleaseCacheEntity
import com.mooddsu.app.data.model.StoreRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

data class StoreRefreshResult(
    val fetchedRepos: Int,
    val notModifiedRepos: Int,
    val fallbackAtomRepos: Int,
    val failedRepos: List<String>,
    val rateLimitRemaining: Int?,
    val totalCachedAssets: Int,
    val hitRateLimit: Boolean = false,
)

/**
 * Retrofit + OkHttp GitHub Releases repository with:
 * - Room-backed ETag conditional caching (`If-None-Match` -> HTTP 304)
 * - OkHttp disk HTTP cache (10 MB)
 * - Optional GitHub PAT Bearer token (lifts 60 req/hr -> 5,000 req/hr)
 * - Rate-limit-immune Atom feed + expanded_assets fallback (pattern from Dsu-Multi-sideloader)
 */
class GitHubGsiRepository(
    context: Context,
    private val storeCacheDao: StoreCacheDao,
    private val httpEtagDao: HttpEtagDao,
    private val customSourceDao: CustomSourceDao,
    private val preferences: AppPreferences,
) {
    private val tag = "GitHubGsiRepository"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "github_http_cache"), 10L * 1024L * 1024L))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val requestBuilder = chain.request().newBuilder()
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "MoodDSU-Android/0.1.0")
            val pat = cachedPat
            if (pat.isNotBlank() && chain.request().url.host == "api.github.com") {
                requestBuilder.header("Authorization", "Bearer $pat")
            }
            chain.proceed(requestBuilder.build())
        }
        .build()

    @Volatile
    private var cachedPat: String = ""

    private val api: GitHubApiService = Retrofit.Builder()
        .baseUrl("https://api.github.com/")
        .client(okHttpClient)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(GitHubApiService::class.java)

    val releasesFlow: Flow<List<StoreRelease>> =
        storeCacheDao.observeAll().map { entities -> entities.map { it.toDomain() } }

    val sourcesFlow: Flow<List<StoreSource>> =
        customSourceDao.observeAll().map { customEntities ->
            val custom = customEntities.map { entity ->
                val kind = if (entity.repo.contains("/")) {
                    StoreSourceKind.GITHUB_REPO
                } else {
                    StoreSourceKind.GITHUB_USER_OR_ORG
                }
                StoreSource(
                    id = entity.repo,
                    displayName = entity.displayName,
                    kind = kind,
                    description = "Custom repository source",
                    isCustom = true,
                )
            }
            (StoreSources.PRE_SEEDED + custom).distinctBy { it.id.lowercase(Locale.ROOT) }
        }

    val rateLimitInfoFlow: Flow<Int?> =
        httpEtagDao.observeAll().map { rows ->
            rows.filter { it.rateLimitRemaining >= 0 }
                .minByOrNull { it.lastFetchedAt.let { t -> -t } }
                ?.rateLimitRemaining
        }

    fun observeSourcesWithStats(): Flow<Pair<List<StoreSource>, Int?>> =
        combine(sourcesFlow, rateLimitInfoFlow) { sources, rl -> sources to rl }

    suspend fun addCustomSource(rawInput: String, displayName: String? = null): Result<StoreSource> =
        withContext(Dispatchers.IO) {
            val normalized = StoreSources.normalizeInput(rawInput)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Enter a valid GitHub owner/repo, owner name, or URL"),
                )
            val (id, kind) = normalized
            val label = displayName?.trim()?.takeIf { it.isNotBlank() } ?: id
            customSourceDao.upsert(CustomSourceEntity(repo = id, displayName = label))
            Result.success(
                StoreSource(
                    id = id,
                    displayName = label,
                    kind = kind,
                    description = "Custom repository source",
                    isCustom = true,
                ),
            )
        }

    suspend fun removeCustomSource(repoId: String) = withContext(Dispatchers.IO) {
        customSourceDao.delete(repoId)
        storeCacheDao.deleteByRepo(repoId)
        httpEtagDao.delete(repoId)
    }

    suspend fun refreshAll(forceIgnoreEtag: Boolean = false): StoreRefreshResult =
        withContext(Dispatchers.IO) {
            cachedPat = preferences.current().githubPat
            val allSources = resolveConcreteRepoSources()
            var fetchedCount = 0
            var notModifiedCount = 0
            var atomFallbackCount = 0
            var lowestRateLimit: Int? = null
            var hitRateLimit = false
            val failures = mutableListOf<String>()

            val outcomes = coroutineScope {
                allSources.map { repoId ->
                    async { fetchRepoWithEtag(repoId, forceIgnoreEtag) }
                }.awaitAll()
            }

            for (outcome in outcomes) {
                outcome.rateLimitRemaining?.let { remaining ->
                    lowestRateLimit = if (lowestRateLimit == null) remaining else minOf(lowestRateLimit, remaining)
                    if (remaining == 0) hitRateLimit = true
                }
                if (outcome.hitRateLimit) hitRateLimit = true
                when (outcome.kind) {
                    FetchOutcomeKind.FETCHED_API -> fetchedCount++
                    FetchOutcomeKind.NOT_MODIFIED -> notModifiedCount++
                    FetchOutcomeKind.FETCHED_ATOM_FALLBACK -> atomFallbackCount++
                    FetchOutcomeKind.FAILED -> failures.add(outcome.repoId)
                }
            }

            val totalCached = allSources.sumOf { storeCacheDao.getByRepo(it).size }

            StoreRefreshResult(
                fetchedRepos = fetchedCount,
                notModifiedRepos = notModifiedCount,
                fallbackAtomRepos = atomFallbackCount,
                failedRepos = failures,
                rateLimitRemaining = lowestRateLimit,
                totalCachedAssets = totalCached,
                hitRateLimit = hitRateLimit,
            )
        }

    private suspend fun resolveConcreteRepoSources(): List<String> {
        val result = linkedSetOf<String>()
        StoreSources.PRE_SEEDED.forEach { result.add(it.id) }
        for (custom in customSourceDao.getAll()) {
            if (custom.repo.contains("/")) {
                result.add(custom.repo)
            } else {
                discoverOwnerRepos(custom.repo).forEach { result.add(it) }
            }
        }
        return result.toList()
    }

    private suspend fun discoverOwnerRepos(owner: String): List<String> {
        val repos = try {
            val orgResp = api.getOrgRepos(owner)
            if (orgResp.isSuccessful) {
                orgResp.body().orEmpty()
            } else {
                val userResp = api.getUserRepos(owner)
                if (userResp.isSuccessful) userResp.body().orEmpty() else emptyList()
            }
        } catch (e: Exception) {
            Log.w(tag, "Failed to list repos for $owner: ${e.message}")
            emptyList()
        }
        return repos
            .filter { !it.archived }
            .filter {
                val n = it.name.lowercase(Locale.ROOT)
                n.contains("gsi") || n.contains("treble") || n.contains("aosp")
            }
            .map { it.fullName }
            .take(12)
    }

    private enum class FetchOutcomeKind {
        FETCHED_API,
        NOT_MODIFIED,
        FETCHED_ATOM_FALLBACK,
        FAILED,
    }

    private data class RepoFetchOutcome(
        val repoId: String,
        val kind: FetchOutcomeKind,
        val rateLimitRemaining: Int?,
        val hitRateLimit: Boolean = false,
    )

    private suspend fun fetchRepoWithEtag(
        repoId: String,
        forceIgnoreEtag: Boolean,
    ): RepoFetchOutcome {
        val owner = repoId.substringBefore("/")
        val repo = repoId.substringAfter("/")
        val savedEtag = if (forceIgnoreEtag) null else httpEtagDao.get(repoId)?.etag
        val now = System.currentTimeMillis()

        return try {
            val response = api.getRepoReleases(
                owner = owner,
                repo = repo,
                perPage = 15,
                ifNoneMatch = savedEtag,
            )
            val remaining = response.headers()["X-RateLimit-Remaining"]?.toIntOrNull()
            val resetSec = response.headers()["X-RateLimit-Reset"]?.toLongOrNull() ?: 0L
            val newEtag = response.headers()["ETag"]

            when {
                response.code() == 304 -> {
                    httpEtagDao.upsert(
                        HttpEtagEntity(
                            repo = repoId,
                            etag = savedEtag.orEmpty(),
                            lastFetchedAt = now,
                            rateLimitRemaining = remaining ?: -1,
                            rateLimitResetEpochSec = resetSec,
                        ),
                    )
                    RepoFetchOutcome(repoId, FetchOutcomeKind.NOT_MODIFIED, remaining)
                }

                response.isSuccessful -> {
                    val dtos = response.body().orEmpty()
                    val parsed = parseReleaseDtos(repoId, dtos)
                    storeCacheDao.deleteByRepo(repoId)
                    if (parsed.isNotEmpty()) {
                        storeCacheDao.insertAll(
                            parsed.map { StoreReleaseCacheEntity.fromDomain(it, now) },
                        )
                    }
                    if (!newEtag.isNullOrBlank()) {
                        httpEtagDao.upsert(
                            HttpEtagEntity(
                                repo = repoId,
                                etag = newEtag,
                                lastFetchedAt = now,
                                rateLimitRemaining = remaining ?: -1,
                                rateLimitResetEpochSec = resetSec,
                            ),
                        )
                    }
                    RepoFetchOutcome(repoId, FetchOutcomeKind.FETCHED_API, remaining)
                }

                response.code() == 403 || response.code() == 429 -> {
                    Log.w(tag, "GitHub rate-limit (${response.code()}) on $repoId; using Atom fallback")
                    val atomItems = fetchViaAtomFallback(repoId)
                    if (atomItems.isNotEmpty()) {
                        storeCacheDao.deleteByRepo(repoId)
                        storeCacheDao.insertAll(
                            atomItems.map { StoreReleaseCacheEntity.fromDomain(it, now) },
                        )
                        RepoFetchOutcome(repoId, FetchOutcomeKind.FETCHED_ATOM_FALLBACK, remaining ?: 0, hitRateLimit = true)
                    } else {
                        RepoFetchOutcome(repoId, FetchOutcomeKind.FAILED, remaining ?: 0, hitRateLimit = true)
                    }
                }

                else -> {
                    Log.w(tag, "HTTP ${response.code()} for $repoId")
                    RepoFetchOutcome(repoId, FetchOutcomeKind.FAILED, remaining)
                }
            }
        } catch (e: Exception) {
            Log.w(tag, "Network error for $repoId: ${e.message}")
            val cached = storeCacheDao.getByRepo(repoId)
            if (cached.isNotEmpty()) {
                RepoFetchOutcome(repoId, FetchOutcomeKind.NOT_MODIFIED, null)
            } else {
                val atomItems = runCatching { fetchViaAtomFallback(repoId) }.getOrDefault(emptyList())
                if (atomItems.isNotEmpty()) {
                    storeCacheDao.insertAll(
                        atomItems.map { StoreReleaseCacheEntity.fromDomain(it, now) },
                    )
                    RepoFetchOutcome(repoId, FetchOutcomeKind.FETCHED_ATOM_FALLBACK, null)
                } else {
                    RepoFetchOutcome(repoId, FetchOutcomeKind.FAILED, null)
                }
            }
        }
    }

    private fun parseReleaseDtos(repoId: String, dtos: List<GitHubReleaseDto>): List<StoreRelease> {
        val result = mutableListOf<StoreRelease>()
        for (dto in dtos) {
            if (dto.draft) continue
            val title = dto.name?.takeIf { it.isNotBlank() } ?: dto.tagName
            val body = dto.body.orEmpty().trim()
            val published = dto.publishedAt.orEmpty()
            for (asset in dto.assets) {
                if (!GsiAssetParser.isDownloadableGsiAsset(asset.name)) continue
                if (asset.browserDownloadUrl.isBlank()) continue
                val meta = GsiAssetParser.parse(
                    assetName = asset.name,
                    releaseTitle = title,
                    tagName = dto.tagName,
                    body = body,
                )
                result.add(
                    StoreRelease(
                        id = "${repoId}_${dto.tagName}_${asset.name}",
                        repo = repoId,
                        tagName = dto.tagName,
                        releaseTitle = title,
                        assetName = asset.name,
                        downloadUrl = asset.browserDownloadUrl,
                        sizeBytes = asset.size,
                        androidVersion = meta.androidVersion,
                        androidApiMajor = meta.androidApiMajor,
                        variant = meta.variant,
                        filesystem = meta.filesystem,
                        architecture = meta.architecture,
                        isAb = meta.isAb,
                        isVndkLite = meta.isVndkLite,
                        isOfficial = meta.isOfficial,
                        publishedAt = published,
                        changelog = body,
                    ),
                )
            }
        }
        return result
    }

    /**
     * Rate-limit-immune Atom feed + expanded_assets HTML fallback inspired by Dsu-Multi-sideloader.
     */
    private fun fetchViaAtomFallback(repoId: String): List<StoreRelease> {
        val atomXml = httpGetText("https://github.com/$repoId/releases.atom") ?: return emptyList()
        val entryRegex = Regex("<entry>([\\s\\S]*?)</entry>")
        val titleRegex = Regex("<title>([\\s\\S]*?)</title>")
        val updatedRegex = Regex("<updated>([\\s\\S]*?)</updated>")
        val tagRegex = Regex("releases/tag/([^\"'\\s<]+)")
        val contentRegex = Regex("<content type=\"html\">([\\s\\S]*?)</content>")
        val assetRegex = Regex(
            "href=\"(/[^\"\\s]+/releases/download/[^\"\\s]+/([^\"\\s]+))\"[\\s\\S]*?<span[^>]*class=\"[^\"]*color-fg-muted[^\"]*\"[^>]*>\\s*([0-9.]+\\s*[KMGT]?B)\\s*</span>",
        )

        val releases = mutableListOf<StoreRelease>()
        for (match in entryRegex.findAll(atomXml).take(3)) {
            val xml = match.groupValues[1]
            val title = titleRegex.find(xml)?.groupValues?.get(1)?.trim().orEmpty()
            val updated = updatedRegex.find(xml)?.groupValues?.get(1)?.trim().orEmpty()
            val tagName = tagRegex.find(xml)?.groupValues?.get(1)?.trim().orEmpty()
            val rawHtml = contentRegex.find(xml)?.groupValues?.get(1)?.trim().orEmpty()
            if (tagName.isBlank()) continue

            val changelog = stripHtml(rawHtml)
            val assetsHtml = httpGetText("https://github.com/$repoId/releases/expanded_assets/$tagName")
                ?: continue
            for (assetMatch in assetRegex.findAll(assetsHtml)) {
                val relPath = assetMatch.groupValues[1]
                val name = assetMatch.groupValues[2]
                val sizeStr = assetMatch.groupValues[3]
                if (!GsiAssetParser.isDownloadableGsiAsset(name)) continue
                val meta = GsiAssetParser.parse(name, title, tagName, changelog)
                releases.add(
                    StoreRelease(
                        id = "${repoId}_${tagName}_$name",
                        repo = repoId,
                        tagName = tagName,
                        releaseTitle = title.ifBlank { tagName },
                        assetName = name,
                        downloadUrl = "https://github.com$relPath",
                        sizeBytes = parseHumanSize(sizeStr),
                        androidVersion = meta.androidVersion,
                        androidApiMajor = meta.androidApiMajor,
                        variant = meta.variant,
                        filesystem = meta.filesystem,
                        architecture = meta.architecture,
                        isAb = meta.isAb,
                        isVndkLite = meta.isVndkLite,
                        isOfficial = meta.isOfficial,
                        publishedAt = updated,
                        changelog = changelog,
                    ),
                )
            }
        }
        return releases
    }

    private fun httpGetText(url: String): String? {
        val req = Request.Builder().url(url).get().build()
        return okHttpClient.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }

    private fun stripHtml(html: String): String = html
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("</li>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "• ")
        .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n\n")
        .replace(Regex("<[^>]+>"), "")
        .trim()

    private fun parseHumanSize(str: String): Long {
        val clean = str.trim().uppercase(Locale.ROOT)
        val number = clean.replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: return 0L
        return when {
            clean.contains("GB") -> (number * 1024 * 1024 * 1024).toLong()
            clean.contains("MB") -> (number * 1024 * 1024).toLong()
            clean.contains("KB") -> (number * 1024).toLong()
            else -> number.toLong()
        }
    }
}
