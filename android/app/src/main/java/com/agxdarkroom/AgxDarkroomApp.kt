package com.agxdarkroom

import android.app.Application
import android.content.ComponentCallbacks2
import com.agxdarkroom.data.DarkroomDatabase
import com.agxdarkroom.data.NegativeVaultRepository
import com.agxdarkroom.data.VaultPreferences
import com.agxdarkroom.nativebridge.AgxPipelineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.Executors

class AgxDarkroomApp : Application() {
    lateinit var database: DarkroomDatabase
        private set
    lateinit var preferences: VaultPreferences
        private set
    lateinit var vaultRepository: NegativeVaultRepository
        private set
    lateinit var pipelineManager: AgxPipelineManager
        private set
    lateinit var backgroundPipelineManager: AgxPipelineManager
        private set

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val trimExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AgxVramTrim").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        database = DarkroomDatabase.getInstance(this)
        preferences = VaultPreferences(this)
        vaultRepository = NegativeVaultRepository(this, database.negativeDao(), preferences)
        pipelineManager = AgxPipelineManager()
        backgroundPipelineManager = AgxPipelineManager()
        vaultRepository.schedulePeriodicAutoPurge()
    }

    fun setForegroundDarkroomActive(active: Boolean) {
        pipelineManager.setForegroundActive(active)
        backgroundPipelineManager.setForegroundActive(active)
        if (active) {
            backgroundPipelineManager.cancelCurrentRender()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            trimExecutor.execute {
                backgroundPipelineManager.releaseIdleWorkingMemory()
            }
        }
    }
}
