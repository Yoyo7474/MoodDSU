package com.mooddsu.app

import android.content.Context
import com.mooddsu.app.core.DeviceInfo
import com.mooddsu.app.core.GsiController
import com.mooddsu.app.core.OperationProgressTracker
import com.mooddsu.app.core.PrivilegeManager
import com.mooddsu.app.core.SpaceGuard
import com.mooddsu.app.data.local.AppPreferences
import com.mooddsu.app.data.local.MoodDsuDatabase
import com.mooddsu.app.data.local.VaultStorageManager
import com.mooddsu.app.data.remote.GitHubGsiRepository

/**
 * Lightweight manual dependency container for MoodDSU.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: MoodDsuDatabase = MoodDsuDatabase.getInstance(appContext)
    val preferences: AppPreferences = AppPreferences(appContext)
    val spaceGuard: SpaceGuard = SpaceGuard(appContext)
    val deviceInfo: DeviceInfo = DeviceInfo.detect()
    val progressTracker: OperationProgressTracker = OperationProgressTracker()
    val vaultStorageManager: VaultStorageManager = VaultStorageManager(appContext, spaceGuard)
    val privilegeManager: PrivilegeManager = PrivilegeManager(appContext)
    val gsiController: GsiController = GsiController(
        context = appContext,
        privilegeManager = privilegeManager,
        vaultStorageManager = vaultStorageManager,
        spaceGuard = spaceGuard,
        profileDao = database.profileDao(),
        progressTracker = progressTracker,
        preferences = preferences,
    )
    val gitHubRepository: GitHubGsiRepository = GitHubGsiRepository(
        context = appContext,
        storeCacheDao = database.storeCacheDao(),
        httpEtagDao = database.httpEtagDao(),
        customSourceDao = database.customSourceDao(),
        preferences = preferences,
    )
}
