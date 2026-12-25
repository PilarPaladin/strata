package com.agxdarkroom.crash

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import com.agxdarkroom.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.system.exitProcess

/**
 * Global uncaught exception safeguard for Strata.
 * Writes a concise diagnostic crash report to app-private storage (`filesDir/crash_reports/`)
 * and launches an isolated [CrashActivity] in a clean process (`:crash_recovery`) so users
 * always see a readable recovery screen instead of silent app termination.
 */
object StrataCrashReporter {
    private const val PREFS_NAME = "strata_crash_guard"
    private const val KEY_LAST_CRASH_MS = "last_crash_timestamp_ms"
    private const val KEY_CACHED_GPU_NAME = "cached_gpu_name"
    private const val CRASH_LOOP_WINDOW_MS = 3_000L
    private const val MAX_STACK_LINES = 45
    private const val MAX_STORED_REPORTS = 5

    const val EXTRA_SUMMARY = "strata_crash_summary"
    const val EXTRA_CAUSE = "strata_crash_cause"
    const val EXTRA_REPORT_TEXT = "strata_crash_report_text"
    const val EXTRA_REPORT_PATH = "strata_crash_report_path"

    @Volatile
    private var installed = false

    @Volatile
    private var cachedGpuName: String = "Unknown"

    fun updateCachedGpuInfo(context: Context, gpuName: String) {
        if (gpuName.isBlank() || gpuName == "Vulkan Unavailable") return
        cachedGpuName = gpuName
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CACHED_GPU_NAME, gpuName)
                .apply()
        }
    }

    fun install(applicationContext: Context) {
        if (installed) return
        installed = true

        runCatching {
            val savedGpu = applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_CACHED_GPU_NAME, null)
            if (!savedGpu.isNullOrBlank()) {
                cachedGpuName = savedGpu
            }
        }

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val handled = handleUncaughtException(applicationContext, thread, throwable)
            if (handled) {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } else {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun handleUncaughtException(
        context: Context,
        thread: Thread,
        throwable: Throwable
    ): Boolean {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val nowMs = System.currentTimeMillis()
            val lastMs = prefs.getLong(KEY_LAST_CRASH_MS, 0L)
            if (nowMs - lastMs in 0 until CRASH_LOOP_WINDOW_MS) {
                // Avoid infinite crash-recovery loops
                return false
            }
            prefs.edit().putLong(KEY_LAST_CRASH_MS, nowMs).commit()

            val report = buildDiagnosticReport(thread, throwable, nowMs)
            val reportFile = writeCrashReport(context, report, nowMs)
            val readableCause = buildReadableCause(throwable)
            val summary = buildPlainEnglishSummary(throwable)

            val intent = Intent(context, CrashActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(EXTRA_SUMMARY, summary)
                putExtra(EXTRA_CAUSE, readableCause)
                putExtra(EXTRA_REPORT_TEXT, report)
                putExtra(EXTRA_REPORT_PATH, reportFile?.absolutePath ?: "")
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    internal fun buildPlainEnglishSummary(throwable: Throwable): String {
        val root = rootCause(throwable)
        return when (root) {
            is OutOfMemoryError ->
                "Strata ran out of available memory while decoding or rendering a high-resolution RAW image."
            is SecurityException ->
                "Strata lost permission to access the camera or file storage."
            is UnsatisfiedLinkError ->
                "The native Vulkan film engine library failed to load on this device."
            else ->
                "Strata ran into an unexpected error and closed safely to protect your Film Roll."
        }
    }

    internal fun buildReadableCause(throwable: Throwable): String {
        val root = rootCause(throwable)
        val cls = root.javaClass.simpleName.ifBlank { "Error" }
        val msg = root.message?.trim()?.take(180)
        return if (msg.isNullOrBlank()) cls else "$cls: $msg"
    }

    internal fun buildDiagnosticReport(
        thread: Thread,
        throwable: Throwable,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val ts = runCatching {
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.US)
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(timestampMs))
        }.getOrDefault(timestampMs.toString())

        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val trimmedTrace = sw.toString()
            .lineSequence()
            .take(MAX_STACK_LINES)
            .joinToString("\n")

        return buildString {
            appendLine("=== Strata Crash Diagnostic Report ===")
            appendLine("Timestamp: $ts")
            appendLine("App: Strata v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("GPU/Vulkan: $cachedGpuName")
            appendLine("Thread: ${thread.name}")
            appendLine("Exception: ${buildReadableCause(throwable)}")
            appendLine()
            appendLine("--- Stack Trace (trimmed) ---")
            append(trimmedTrace)
        }
    }

    private fun writeCrashReport(context: Context, report: String, timestampMs: Long): File? {
        return runCatching {
            val dir = File(context.filesDir, "crash_reports").apply { mkdirs() }
            val latest = File(dir, "last_crash.txt")
            latest.writeText(report)
            val archived = File(dir, "crash_$timestampMs.txt")
            archived.writeText(report)

            // Prune oldest archived crash logs beyond MAX_STORED_REPORTS
            val archives = dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
            archives.drop(MAX_STORED_REPORTS).forEach { runCatching { it.delete() } }
            latest
        }.getOrNull()
    }

    private fun rootCause(t: Throwable): Throwable {
        var cur: Throwable = t
        var depth = 0
        while (cur.cause != null && cur.cause !== cur && depth < 12) {
            cur = cur.cause!!
            depth++
        }
        return cur
    }

    /**
     * Converts a non-fatal [Throwable] caught around DNG I/O, EXIF parsing, or Vulkan rendering
     * into a concise, human-readable message safe to show in a One UI error banner.
     */
    fun formatNonFatalMessage(action: String, throwable: Throwable): String {
        val root = rootCause(throwable)
        val detail = when (root) {
            is OutOfMemoryError -> "Out of memory — try closing other apps or retrying"
            is SecurityException -> "Storage permission denied"
            else -> root.message?.trim()?.take(110)?.takeIf { it.isNotBlank() }
                ?: root.javaClass.simpleName
        }
        return "$action: $detail"
    }
}
