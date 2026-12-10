package com.example.rbx.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Installs a default uncaught exception handler that writes diagnostic crash reports
 * to `filesDir/crash_logs/crash-<timestamp>.txt` (keeping the latest 5 files)
 * before delegating to the system handler.
 */
object CrashLogger {
    private const val CRASH_DIR_NAME = "crash_logs"
    private const val MAX_CRASH_FILES = 5

    @Volatile private var installed = false
    @Volatile var currentPlaceName: String = "Library"
    @Volatile var currentGraphicsTier: String = GraphicsQuality.HIGH.name

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val appCtx = context.applicationContext ?: context
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    val memoryClassMb = am?.memoryClass ?: 0
                    val isLowRam = am?.isLowRamDevice ?: false
                    writeCrashReport(
                        filesDir = appCtx.filesDir,
                        threadName = thread.name,
                        throwable = throwable,
                        memoryClassMb = memoryClassMb,
                        isLowRam = isLowRam,
                        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
                        androidVersion = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
                    )
                }
                previous?.uncaughtException(thread, throwable)
            }
            installed = true
        }
    }

    fun crashDir(filesDir: File): File =
        File(filesDir, CRASH_DIR_NAME).apply { if (!exists()) mkdirs() }

    fun writeCrashReport(
        filesDir: File,
        threadName: String,
        throwable: Throwable,
        memoryClassMb: Int,
        isLowRam: Boolean,
        deviceModel: String = "Unknown",
        androidVersion: String = "Unknown",
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = crashDir(filesDir)
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(nowMs))
        val outFile = File(dir, "crash-$ts.txt")

        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val diagLines = DiagLog.dumpLast(100)

        val content = buildString {
            appendLine("=== BloxForge Crash Report ===")
            appendLine("Timestamp: $ts")
            appendLine("Thread: $threadName")
            appendLine("Device: $deviceModel")
            appendLine("OS: $androidVersion")
            appendLine("MemoryClass: ${memoryClassMb}MB | LowRamDevice: $isLowRam")
            appendLine("GraphicsTier: $currentGraphicsTier")
            appendLine("CurrentPlace: $currentPlaceName")
            appendLine()
            appendLine("--- Stack Trace ---")
            appendLine(sw.toString().trimEnd())
            appendLine()
            appendLine("--- Last ${diagLines.size} DiagLog Lines ---")
            if (diagLines.isEmpty()) {
                appendLine("(empty)")
            } else {
                diagLines.forEach { appendLine(it) }
            }
        }
        outFile.writeText(content)
        pruneOldCrashFiles(dir)
        return outFile
    }

    private fun pruneOldCrashFiles(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.name }
            ?: return
        if (files.size > MAX_CRASH_FILES) {
            files.drop(MAX_CRASH_FILES).forEach { runCatching { it.delete() } }
        }
    }

    fun latestCrashFile(context: Context): File? =
        latestCrashFileInDir(context.filesDir)

    fun latestCrashFileInDir(filesDir: File): File? {
        val dir = File(filesDir, CRASH_DIR_NAME)
        if (!dir.exists()) return null
        return dir.listFiles { f -> f.isFile && f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            ?.maxByOrNull { it.name }
    }

    fun readLatestCrash(context: Context): String? =
        latestCrashFile(context)?.let { runCatching { it.readText() }.getOrNull() }

    fun deleteAllCrashes(context: Context) {
        val dir = File(context.filesDir, CRASH_DIR_NAME)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    fun buildDiagnosticsReport(
        context: Context,
        assetMissSummary: AssetMissSummary,
        unimplementedApis: List<UnimplementedApiStat>,
        storeStatsText: String
    ): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memClass = am?.memoryClass ?: 0
        val lowRam = am?.isLowRamDevice ?: false
        val diag = DiagLog.dumpLast(150)
        val lastCrash = readLatestCrash(context)

        return buildString {
            appendLine("=== BloxForge Diagnostics ===")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("MemoryClass: ${memClass}MB | LowRam: $lowRam | GraphicsTier: $currentGraphicsTier")
            appendLine("CurrentPlace: $currentPlaceName")
            appendLine("Store: $storeStatsText")
            appendLine()
            appendLine("--- Asset Miss Summary ---")
            appendLine(assetMissSummary.formatSummaryLine())
            if (assetMissSummary.sampleFailures.isNotEmpty()) {
                assetMissSummary.sampleFailures.forEach { appendLine("  - $it") }
            }
            appendLine()
            appendLine("--- Unimplemented APIs (${unimplementedApis.size}) ---")
            if (unimplementedApis.isEmpty()) {
                appendLine("(none recorded)")
            } else {
                unimplementedApis.take(30).forEach {
                    val loc = if (it.sampleLine > 0) "${it.sampleScript}:${it.sampleLine}" else it.sampleScript
                    appendLine("  ${it.apiKey}: ${it.count}x ($loc)")
                }
            }
            appendLine()
            appendLine("--- DiagLog (${diag.size} lines) ---")
            diag.forEach { appendLine(it) }
            if (!lastCrash.isNullOrBlank()) {
                appendLine()
                appendLine("--- Latest Crash ---")
                appendLine(lastCrash)
            }
        }
    }
}
