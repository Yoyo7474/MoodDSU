package com.mooddsu.app.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import com.mooddsu.app.data.model.DsuProfile
import com.mooddsu.app.data.model.GsiFilesystem
import com.mooddsu.app.data.model.GsiVariant
import com.mooddsu.app.data.model.ProfileStatus
import com.mooddsu.app.data.model.StoreRelease
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "dsu_profiles")
data class DsuProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sourceRepo: String,
    val assetName: String,
    val userdataSizeGb: Int,
    val compressedSizeBytes: Long,
    val uncompressedSizeBytes: Long,
    val status: String,
    val lastBootedAt: Long?,
    val androidVersion: String,
    val variant: String,
    val filesystem: String,
    val vaultDirPath: String,
    val systemImageName: String,
    val systemSizeBytes: Long,
    val downloadProgress: Int,
    val compressionLevel: Int,
    val isLocalImport: Boolean,
    val errorMessage: String?,
    val createdAt: Long,
) {
    fun toDomain(): DsuProfile = DsuProfile(
        id = id,
        name = name,
        sourceRepo = sourceRepo,
        assetName = assetName,
        userdataSizeGb = userdataSizeGb,
        compressedSizeBytes = compressedSizeBytes,
        uncompressedSizeBytes = uncompressedSizeBytes,
        status = runCatching { ProfileStatus.valueOf(status) }.getOrDefault(ProfileStatus.READY),
        lastBootedAt = lastBootedAt,
        androidVersion = androidVersion,
        variant = variant,
        filesystem = filesystem,
        vaultDirPath = vaultDirPath,
        systemImageName = systemImageName,
        systemSizeBytes = systemSizeBytes,
        downloadProgress = downloadProgress,
        compressionLevel = compressionLevel,
        isLocalImport = isLocalImport,
        errorMessage = errorMessage,
        createdAt = createdAt,
    )

    companion object {
        fun fromDomain(profile: DsuProfile): DsuProfileEntity = DsuProfileEntity(
            id = profile.id,
            name = profile.name,
            sourceRepo = profile.sourceRepo,
            assetName = profile.assetName,
            userdataSizeGb = profile.userdataSizeGb,
            compressedSizeBytes = profile.compressedSizeBytes,
            uncompressedSizeBytes = profile.uncompressedSizeBytes,
            status = profile.status.name,
            lastBootedAt = profile.lastBootedAt,
            androidVersion = profile.androidVersion,
            variant = profile.variant,
            filesystem = profile.filesystem,
            vaultDirPath = profile.vaultDirPath,
            systemImageName = profile.systemImageName,
            systemSizeBytes = profile.systemSizeBytes,
            downloadProgress = profile.downloadProgress,
            compressionLevel = profile.compressionLevel,
            isLocalImport = profile.isLocalImport,
            errorMessage = profile.errorMessage,
            createdAt = profile.createdAt,
        )
    }
}

@Entity(tableName = "store_releases_cache")
data class StoreReleaseCacheEntity(
    @PrimaryKey val id: String,
    val repo: String,
    val tagName: String,
    val releaseTitle: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val androidVersion: String,
    val androidApiMajor: Int,
    val variant: String,
    val filesystem: String,
    val architecture: String,
    val isAb: Boolean,
    val isVndkLite: Boolean,
    val isOfficial: Boolean,
    val publishedAt: String,
    val changelog: String,
    val cachedAt: Long,
) {
    fun toDomain(): StoreRelease = StoreRelease(
        id = id,
        repo = repo,
        tagName = tagName,
        releaseTitle = releaseTitle,
        assetName = assetName,
        downloadUrl = downloadUrl,
        sizeBytes = sizeBytes,
        androidVersion = androidVersion,
        androidApiMajor = androidApiMajor,
        variant = runCatching { GsiVariant.valueOf(variant) }.getOrDefault(GsiVariant.UNKNOWN),
        filesystem = runCatching { GsiFilesystem.valueOf(filesystem) }.getOrDefault(GsiFilesystem.UNKNOWN),
        architecture = architecture,
        isAb = isAb,
        isVndkLite = isVndkLite,
        isOfficial = isOfficial,
        publishedAt = publishedAt,
        changelog = changelog,
    )

    companion object {
        fun fromDomain(r: StoreRelease, cachedAt: Long): StoreReleaseCacheEntity = StoreReleaseCacheEntity(
            id = r.id,
            repo = r.repo,
            tagName = r.tagName,
            releaseTitle = r.releaseTitle,
            assetName = r.assetName,
            downloadUrl = r.downloadUrl,
            sizeBytes = r.sizeBytes,
            androidVersion = r.androidVersion,
            androidApiMajor = r.androidApiMajor,
            variant = r.variant.name,
            filesystem = r.filesystem.name,
            architecture = r.architecture,
            isAb = r.isAb,
            isVndkLite = r.isVndkLite,
            isOfficial = r.isOfficial,
            publishedAt = r.publishedAt,
            changelog = r.changelog,
            cachedAt = cachedAt,
        )
    }
}

@Entity(tableName = "http_etags")
data class HttpEtagEntity(
    @PrimaryKey val repo: String,
    val etag: String,
    val lastFetchedAt: Long,
    val rateLimitRemaining: Int = -1,
    val rateLimitResetEpochSec: Long = 0L,
)

@Entity(tableName = "custom_sources")
data class CustomSourceEntity(
    @PrimaryKey val repo: String,
    val displayName: String,
    val addedAt: Long = System.currentTimeMillis(),
)

@Dao
interface DsuProfileDao {
    @Query("SELECT * FROM dsu_profiles ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DsuProfileEntity>>

    @Query("SELECT * FROM dsu_profiles ORDER BY createdAt DESC")
    suspend fun getAll(): List<DsuProfileEntity>

    @Query("SELECT * FROM dsu_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DsuProfileEntity?

    @Query("SELECT * FROM dsu_profiles WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<DsuProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DsuProfileEntity)

    @Update
    suspend fun update(entity: DsuProfileEntity)

    @Query("UPDATE dsu_profiles SET status = :status, errorMessage = :errorMessage WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, errorMessage: String? = null)

    @Query("UPDATE dsu_profiles SET status = :status, downloadProgress = :progress WHERE id = :id")
    suspend fun updateProgress(id: String, status: String, progress: Int)

    @Query("UPDATE dsu_profiles SET status = 'READY' WHERE status = 'ACTIVE' AND id != :activeId")
    suspend fun clearOtherActive(activeId: String)

    @Query("UPDATE dsu_profiles SET status = 'READY' WHERE status = 'ACTIVE'")
    suspend fun clearAllActive()

    @Query("UPDATE dsu_profiles SET lastBootedAt = :timestamp, status = 'ACTIVE' WHERE id = :id")
    suspend fun markActive(id: String, timestamp: Long)

    @Query("DELETE FROM dsu_profiles WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface StoreCacheDao {
    @Query("SELECT * FROM store_releases_cache ORDER BY publishedAt DESC, cachedAt DESC")
    fun observeAll(): Flow<List<StoreReleaseCacheEntity>>

    @Query("SELECT * FROM store_releases_cache WHERE repo = :repo ORDER BY publishedAt DESC")
    suspend fun getByRepo(repo: String): List<StoreReleaseCacheEntity>

    @Query("DELETE FROM store_releases_cache WHERE repo = :repo")
    suspend fun deleteByRepo(repo: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<StoreReleaseCacheEntity>)
}

@Dao
interface HttpEtagDao {
    @Query("SELECT * FROM http_etags WHERE repo = :repo LIMIT 1")
    suspend fun get(repo: String): HttpEtagEntity?

    @Query("SELECT * FROM http_etags")
    fun observeAll(): Flow<List<HttpEtagEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HttpEtagEntity)

    @Query("DELETE FROM http_etags WHERE repo = :repo")
    suspend fun delete(repo: String)
}

@Dao
interface CustomSourceDao {
    @Query("SELECT * FROM custom_sources ORDER BY addedAt ASC")
    fun observeAll(): Flow<List<CustomSourceEntity>>

    @Query("SELECT * FROM custom_sources ORDER BY addedAt ASC")
    suspend fun getAll(): List<CustomSourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CustomSourceEntity)

    @Query("DELETE FROM custom_sources WHERE repo = :repo")
    suspend fun delete(repo: String)
}

@Database(
    entities = [
        DsuProfileEntity::class,
        StoreReleaseCacheEntity::class,
        HttpEtagEntity::class,
        CustomSourceEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class MoodDsuDatabase : RoomDatabase() {
    abstract fun profileDao(): DsuProfileDao
    abstract fun storeCacheDao(): StoreCacheDao
    abstract fun httpEtagDao(): HttpEtagDao
    abstract fun customSourceDao(): CustomSourceDao

    companion object {
        @Volatile
        private var instance: MoodDsuDatabase? = null

        fun getInstance(context: Context): MoodDsuDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MoodDsuDatabase::class.java,
                    "mooddsu.db",
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
