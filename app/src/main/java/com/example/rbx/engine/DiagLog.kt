package com.example.rbx.engine

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight 200-line diagnostic ring buffer + rate-limited logger.
 * Safe to call in plain-JVM unit tests (guards android.util.Log calls).
 */
object DiagLog {
    enum class Severity { INFO, WARN, ERROR }

    private const val MAX_LINES = 200
    private val lock = Any()
    private val ring = ArrayDeque<String>(MAX_LINES)
    private val rateLimitMap = ConcurrentHashMap<String, RateState>()

    private data class RateState(
        var lastLoggedMs: Long = 0L,
        var count: Int = 0
    )

    private fun timePrefix(): String = synchronized(lock) {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
    }

    fun log(severity: Severity, tag: String, message: String, throwable: Throwable? = null) {
        val line = buildString {
            append(timePrefix())
            append(' ')
            append(severity.name.first())
            append('/')
            append(tag)
            append(": ")
            append(message)
            if (throwable != null) {
                append(" [")
                append(throwable::class.java.simpleName)
                append(": ")
                append(throwable.message ?: "")
                append(']')
            }
        }
        synchronized(lock) {
            if (ring.size >= MAX_LINES) {
                ring.removeFirst()
            }
            ring.addLast(line)
        }
        runCatching {
            when (severity) {
                Severity.INFO -> Log.i("BloxForge/$tag", message, throwable)
                Severity.WARN -> Log.w("BloxForge/$tag", message, throwable)
                Severity.ERROR -> Log.e("BloxForge/$tag", message, throwable)
            }
        }
    }

    fun info(tag: String, message: String) = log(Severity.INFO, tag, message)

    fun warn(tag: String, message: String, throwable: Throwable? = null) =
        log(Severity.WARN, tag, message, throwable)

    fun error(tag: String, message: String, throwable: Throwable? = null) =
        log(Severity.ERROR, tag, message, throwable)

    /**
     * Logs the first occurrence of [signatureKey] immediately, then at most once per [intervalMs].
     */
    fun logRateLimited(
        signatureKey: String,
        severity: Severity,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        intervalMs: Long = 5_000L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val state = rateLimitMap.computeIfAbsent(signatureKey) { RateState() }
        var shouldLog = false
        var totalCount = 0
        synchronized(state) {
            state.count++
            totalCount = state.count
            if (state.lastLoggedMs == 0L || (nowMs - state.lastLoggedMs) >= intervalMs) {
                state.lastLoggedMs = nowMs
                shouldLog = true
            }
        }
        if (shouldLog) {
            val suffix = if (totalCount > 1) " (occurrence #$totalCount)" else ""
            log(severity, tag, "$message$suffix", throwable)
        }
        return shouldLog
    }

    fun dumpLast(maxLines: Int = 100): List<String> = synchronized(lock) {
        if (ring.isEmpty()) return emptyList()
        val takeCount = maxLines.coerceIn(1, ring.size)
        val start = ring.size - takeCount
        ring.drop(start)
    }

    fun dumpText(maxLines: Int = 200): String = dumpLast(maxLines).joinToString("\n")

    fun clear() {
        synchronized(lock) { ring.clear() }
        rateLimitMap.clear()
    }
}
