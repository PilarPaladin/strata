package com.agxdarkroom

import android.app.Application
import android.content.ComponentCallbacks2
import com.agxdarkroom.crash.StrataCrashReporter
import com.agxdarkroom.data.DarkroomDatabase
import com.agxdarkroom.data.NegativeVaultRepository
import com.agxdarkroom.data.PendingMediaStoreTracker
import com.agxdarkroom.data.VaultPreferences
import com.agxdarkroom.nativebridge.AgxPipelineManager
import com.agxdarkroom.ui.filmroll.FilmRollThumbCache
import com.agxdarkroom.ui.filmroll.ViewerPreviewCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    private val darkroomForegroundActive = AtomicBoolean(false)
    private val foregroundExportRefCount = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        // Skip full heavy app initialization inside the isolated :crash_recovery process
        val procName = runCatching { Application.getProcessName() }.getOrDefault("")
        if (procName.endsWith(":crash_recovery")) return

        StrataCrashReporter.install(this)

        database = DarkroomDatabase.getInstance(this)
        preferences = VaultPreferences(this)
        vaultRepository = NegativeVaultRepository(this, database.negativeDao(), preferences)
        pipelineManager = AgxPipelineManager()
        backgroundPipelineManager = AgxPipelineManager()
        vaultRepository.schedulePeriodicAutoPurge()

        // Cache GPU/Vulkan identity quietly in background + run startup storage/IS_PENDING janitor (P1 #15)
        appScope.launch {
            runCatching {
                PendingMediaStoreTracker.sweepStrandedPendingUris(this@AgxDarkroomApp)
                vaultRepository.runStartupStorageJanitor()
            }
            runCatching {
                // Query GPU identity lazily via foreground pipelineManager so cold start never
                // spins up a second VkDevice (backgroundPipelineManager) prematurely (P2 #29).
                val gpu = pipelineManager.getGpuName()
                StrataCrashReporter.updateCachedGpuInfo(this@AgxDarkroomApp, gpu)
            }
        }
    }

    fun setForegroundDarkroomActive(active: Boolean) {
        darkroomForegroundActive.set(active)
        syncForegroundPriorityState()
    }

    fun acquireForegroundExportPriority() {
        foregroundExportRefCount.incrementAndGet()
        syncForegroundPriorityState()
    }

    fun releaseForegroundExportPriority() {
        foregroundExportRefCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        syncForegroundPriorityState()
    }

    private fun syncForegroundPriorityState() {
        val active = darkroomForegroundActive.get() || foregroundExportRefCount.get() > 0
        pipelineManager.setForegroundActive(active)
        backgroundPipelineManager.setForegroundActive(active)
        if (active) {
            backgroundPipelineManager.cancelCurrentRender()
        }
    }

    fun releaseForegroundIdleVramIfNotExporting() {
        if (foregroundExportRefCount.get() > 0) return
        trimExecutor.execute {
            if (foregroundExportRefCount.get() == 0) {
                pipelineManager.releaseIdleWorkingMemory()
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            FilmRollThumbCache.evictAll()
            ViewerPreviewCache.evictAll()
            trimExecutor.execute {
                backgroundPipelineManager.releaseIdleWorkingMemory()
                if (!darkroomForegroundActive.get() && foregroundExportRefCount.get() == 0) {
                    pipelineManager.releaseIdleWorkingMemory()
                }
            }
        }
    }
}
