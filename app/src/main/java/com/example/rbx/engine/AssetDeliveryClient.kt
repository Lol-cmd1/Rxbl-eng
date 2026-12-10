package com.example.rbx.engine

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets

enum class AssetAuthMode {
    API_KEY,
    COOKIE,
    NONE
}

data class AssetFetchResult(
    val bytes: ByteArray? = null,
    val failureReason: String? = null,
    val failureKind: FailureKind? = null,
    val retryAfterMs: Long? = null,
    val skippedNoAuth: Boolean = false
)

data class ConnectionTestResult(
    val ok: Boolean,
    val authMode: AssetAuthMode,
    val statusCode: Int? = null,
    val message: String
)

/**
 * Single HTTP client for downloading Roblox assets.
 *
 * Auth modes in priority order:
 * 1. Open Cloud API Key (`x-api-key`):
 *    Uses `GET https://apis.roblox.com/asset-delivery-api/v1/assetId/<id>` with header `x-api-key`.
 *    Roblox Open Cloud documentation notes that Asset Delivery API keys require the
 *    `legacy-asset:read` (Asset Delivery / Assets Read) permission on Creator Hub and are
 *    rate-limited per key/IP (returning HTTP 429 + `Retry-After` when exceeded).
 *    The JSON response returns a signed `location` URL, which is downloaded in a second plain
 *    request carrying NO `x-api-key` and NO `Cookie`.
 * 2. Cookie only (`.ROBLOSECURITY`):
 *    Uses legacy `GET https://assetdelivery.roblox.com/v1/asset/?id=<id>` with the
 *    `.ROBLOSECURITY` cookie header. Never sends `x-api-key` to the legacy host.
 * 3. None:
 *    Makes zero network requests (when [skipUnauthenticatedDownloads] is true) so the app
 *    does not flood Roblox with doomed 401 calls.
 */
class AssetDeliveryClient(
    internal val httpClient: OkHttpClient,
    private val maxTransientRetries: Int = 3,
    private val baseRetryDelayMs: Long = 350L,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) }
) {
    internal var openCloudBaseUrl: String = DEFAULT_OPEN_CLOUD_BASE_URL
    internal var legacyBaseUrl: String = DEFAULT_LEGACY_BASE_URL
    internal var skipUnauthenticatedDownloads: Boolean = true

    @Volatile var robloxCookie: String = ""
    @Volatile var openCloudApiKey: String = ""

    fun authMode(): AssetAuthMode = when {
        openCloudApiKey.isNotBlank() -> AssetAuthMode.API_KEY
        robloxCookie.isNotBlank() -> AssetAuthMode.COOKIE
        else -> AssetAuthMode.NONE
    }

    fun hasCredentials(): Boolean = authMode() != AssetAuthMode.NONE

    /**
     * Optional legacy batch prefetch (used only in COOKIE mode when enabled).
     * Never marks assets as permanently failed on batch failure.
     */
    internal fun prefetchBatchLocations(
        assetIds: List<String>,
        preResolvedLocations: MutableMap<String, String>
    ) {
        if (authMode() != AssetAuthMode.COOKIE) return
        val chunks = assetIds.chunked(BATCH_CHUNK_SIZE)
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        for (chunk in chunks) {
            val entries = ArrayList<String>(chunk.size)
            chunk.forEachIndexed { idx, id ->
                val numericId = id.toLongOrNull() ?: return@forEachIndexed
                entries.add("""{"requestId":"$idx","assetId":$numericId}""")
            }
            if (entries.isEmpty()) continue
            val payloadStr = entries.joinToString(prefix = "[", postfix = "]")

            val reqBuilder = Request.Builder()
                .url("${legacyBaseUrl.trimEnd('/')}/v1/assets/batch")
                .header("User-Agent", ROBLOX_UA)
                .post(payloadStr.toRequestBody(jsonMedia))
            applyCookieHeader(reqBuilder)

            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string()?.trim() ?: return@use
                    if (!body.startsWith("[")) return@use
                    val objMatches = JSON_OBJECT_REGEX.findAll(body).toList()
                    objMatches.forEachIndexed { i, match ->
                        val itemStr = match.value
                        val reqIdx = extractJsonStringField(itemStr, "requestId")?.toIntOrNull() ?: i
                        val assetId = chunk.getOrNull(reqIdx) ?: return@forEachIndexed
                        val loc = extractJsonStringField(itemStr, "location")
                        if (loc != null && loc.startsWith("http")) {
                            preResolvedLocations[assetId] = loc
                        }
                    }
                }
            }.onFailure { err ->
                DiagLog.logRateLimited(
                    "batch_prefetch",
                    DiagLog.Severity.WARN,
                    "AssetDelivery",
                    "Batch prefetch failed, falling back to single requests",
                    err
                )
            }
        }
    }

    fun fetchAssetWithRetry(
        assetId: String,
        preResolvedCdnUrl: String? = null
    ): AssetFetchResult {
        val mode = authMode()
        if (mode == AssetAuthMode.NONE && skipUnauthenticatedDownloads) {
            return AssetFetchResult(
                failureReason = "No Roblox credentials",
                failureKind = FailureKind.TRANSIENT,
                skippedNoAuth = true
            )
        }

        val firstRes = fetchSingleWithRetry(assetId, mode, preResolvedCdnUrl)
        val rawBytes = firstRes.bytes ?: return firstRes

        // Follow one Decal/Texture wrapper hop if present
        val innerId = extractDecalTargetId(rawBytes)
        if (innerId != null && innerId != assetId) {
            val innerRes = fetchSingleWithRetry(innerId, mode, preResolvedCdnUrl = null)
            if (innerRes.bytes != null && innerRes.bytes.isNotEmpty()) {
                return innerRes
            }
            return AssetFetchResult(
                failureReason = innerRes.failureReason ?: "Decal target $innerId failed",
                failureKind = innerRes.failureKind ?: FailureKind.PERMANENT
            )
        }

        return firstRes
    }

    fun testConnection(testAssetId: String = DEFAULT_TEST_ASSET_ID): ConnectionTestResult {
        val mode = authMode()
        if (mode == AssetAuthMode.NONE) {
            return ConnectionTestResult(
                ok = false,
                authMode = mode,
                statusCode = 401,
                message = "No credentials configured. Add an Open Cloud API key (or cookie) first."
            )
        }
        val res = try {
            when (mode) {
                AssetAuthMode.API_KEY -> fetchViaOpenCloudApiKey(testAssetId)
                AssetAuthMode.COOKIE -> fetchViaLegacyCookie(testAssetId)
                AssetAuthMode.NONE -> AssetFetchResult(skippedNoAuth = true)
            }
        } catch (t: Throwable) {
            AssetFetchResult(failureReason = "Network error: ${t.message ?: t::class.java.simpleName}")
        }
        return if (res.bytes != null && res.bytes.isNotEmpty()) {
            ConnectionTestResult(
                ok = true,
                authMode = mode,
                statusCode = 200,
                message = "OK (${mode.name}): downloaded ${res.bytes.size} bytes for asset $testAssetId"
            )
        } else {
            val reason = res.failureReason ?: "Unknown error"
            val code = Regex("HTTP (\\d{3})").find(reason)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ConnectionTestResult(
                ok = false,
                authMode = mode,
                statusCode = code,
                message = reason
            )
        }
    }

    private fun fetchSingleWithRetry(
        assetId: String,
        mode: AssetAuthMode,
        preResolvedCdnUrl: String?
    ): AssetFetchResult {
        var attempt = 0
        var lastResult = AssetFetchResult()
        while (attempt <= maxTransientRetries) {
            if (attempt > 0) {
                val backoff = lastResult.retryAfterMs ?: (baseRetryDelayMs * (1L shl (attempt - 1)))
                if (backoff > 0L) {
                    runCatching { sleeper(backoff.coerceAtMost(MAX_RETRY_DELAY_MS)) }
                }
            }

            val res = if (attempt == 0 && !preResolvedCdnUrl.isNullOrBlank()) {
                fetchPlainCdnUrl(preResolvedCdnUrl).let { cdnRes ->
                    if (cdnRes.bytes != null) cdnRes else fetchByMode(assetId, mode)
                }
            } else {
                fetchByMode(assetId, mode)
            }

            if (res.bytes != null) return res
            lastResult = res
            if (res.failureKind != FailureKind.TRANSIENT) {
                return res
            }
            attempt++
        }
        return lastResult
    }

    private fun fetchByMode(assetId: String, mode: AssetAuthMode): AssetFetchResult = when (mode) {
        AssetAuthMode.API_KEY -> fetchViaOpenCloudApiKey(assetId)
        AssetAuthMode.COOKIE -> fetchViaLegacyCookie(assetId)
        AssetAuthMode.NONE -> fetchViaLegacyCookie(assetId) // only reached when skipUnauthenticatedDownloads == false
    }

    private fun fetchViaOpenCloudApiKey(assetId: String): AssetFetchResult {
        val key = openCloudApiKey.trim()
        val url = "${openCloudBaseUrl.trimEnd('/')}/asset-delivery-api/v1/assetId/$assetId"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ROBLOX_UA)
            .header("x-api-key", key)
            .build()

        return executeAndFollowLocation(req, hasCredentials = true)
    }

    private fun fetchViaLegacyCookie(assetId: String): AssetFetchResult {
        val url = "${legacyBaseUrl.trimEnd('/')}/v1/asset/?id=$assetId"
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", ROBLOX_UA)
        applyCookieHeader(builder)
        return executeAndFollowLocation(builder.build(), hasCredentials = robloxCookie.isNotBlank())
    }

    private fun applyCookieHeader(builder: Request.Builder) {
        val cookie = robloxCookie.trim()
        if (cookie.isNotEmpty()) {
            val cookieHdr = if (cookie.startsWith(".ROBLOSECURITY=")) cookie else ".ROBLOSECURITY=$cookie"
            builder.header("Cookie", cookieHdr)
        }
    }

    private fun executeAndFollowLocation(req: Request, hasCredentials: Boolean): AssetFetchResult {
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return AssetFetchResult(
                        failureReason = mapHttpFailureReason(resp.code, hasCredentials),
                        failureKind = classifyHttpStatus(resp.code),
                        retryAfterMs = parseRetryAfterMs(resp.header("Retry-After"))
                    )
                }
                val bodyBytes = resp.body?.bytes()
                if (bodyBytes == null || bodyBytes.isEmpty()) {
                    return AssetFetchResult(failureReason = "Empty body", failureKind = FailureKind.PERMANENT)
                }
                if (bodyBytes[0] == '{'.code.toByte()) {
                    val jsonStr = String(bodyBytes, StandardCharsets.UTF_8)
                    val loc = extractJsonStringField(jsonStr, "location").orEmpty()
                    if (loc.startsWith("http")) {
                        // Second request to CDN location must carry NO x-api-key and NO Cookie
                        return fetchPlainCdnUrl(loc)
                    }
                    val errCode = extractJsonIntField(jsonStr, "code") ?: -1
                    val errMsg = extractJsonStringField(jsonStr, "message").orEmpty()
                        .ifBlank { extractJsonStringField(jsonStr, "error").orEmpty() }
                    return AssetFetchResult(
                        failureReason = when {
                            errCode >= 0 -> "API error $errCode"
                            errMsg.isNotBlank() -> errMsg.take(64)
                            else -> "No redirect location"
                        },
                        failureKind = FailureKind.PERMANENT
                    )
                }
                AssetFetchResult(bytes = bodyBytes)
            }
        } catch (_: java.net.SocketTimeoutException) {
            AssetFetchResult(failureReason = "Timeout", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.net.UnknownHostException) {
            AssetFetchResult(failureReason = "Offline / DNS", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.io.IOException) {
            AssetFetchResult(failureReason = "Network error", failureKind = FailureKind.TRANSIENT)
        } catch (e: Exception) {
            DiagLog.logRateLimited("asset_fetch_exc", DiagLog.Severity.WARN, "AssetDelivery", "Unexpected fetch error", e)
            AssetFetchResult(failureReason = "Fetch error", failureKind = FailureKind.PERMANENT)
        }
    }

    /**
     * Plain CDN request — deliberately sends NO x-api-key and NO Cookie.
     */
    private fun fetchPlainCdnUrl(cdnUrl: String): AssetFetchResult {
        return try {
            val cdnReq = Request.Builder()
                .url(cdnUrl)
                .header("User-Agent", ROBLOX_UA)
                .build()
            httpClient.newCall(cdnReq).execute().use { cdnResp ->
                if (!cdnResp.isSuccessful) {
                    return AssetFetchResult(
                        failureReason = mapHttpFailureReason(cdnResp.code, hasCredentials = true, isCdn = true),
                        failureKind = classifyHttpStatus(cdnResp.code),
                        retryAfterMs = parseRetryAfterMs(cdnResp.header("Retry-After"))
                    )
                }
                val cdnBytes = cdnResp.body?.bytes()
                if (cdnBytes == null || cdnBytes.isEmpty()) {
                    return AssetFetchResult(failureReason = "Empty CDN body", failureKind = FailureKind.PERMANENT)
                }
                AssetFetchResult(bytes = cdnBytes)
            }
        } catch (_: java.net.SocketTimeoutException) {
            AssetFetchResult(failureReason = "Timeout", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.net.UnknownHostException) {
            AssetFetchResult(failureReason = "Offline / DNS", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.io.IOException) {
            AssetFetchResult(failureReason = "Network error", failureKind = FailureKind.TRANSIENT)
        } catch (e: Exception) {
            DiagLog.logRateLimited("cdn_fetch_exc", DiagLog.Severity.WARN, "AssetDelivery", "Unexpected CDN error", e)
            AssetFetchResult(failureReason = "Fetch error", failureKind = FailureKind.PERMANENT)
        }
    }

    companion object {
        const val DEFAULT_OPEN_CLOUD_BASE_URL = "https://apis.roblox.com"
        const val DEFAULT_LEGACY_BASE_URL = "https://assetdelivery.roblox.com"
        const val DEFAULT_TEST_ASSET_ID = "1818"
        internal const val ROBLOX_UA = "Roblox/WinInet"
        private const val MAX_RETRY_DELAY_MS = 10_000L
        private const val BATCH_CHUNK_SIZE = 50
        private const val MAX_DECAL_WRAPPER_BYTES = 200_000

        private val DECAL_ID_REGEX = Regex("(?:rbxassetid://|[?&]id=|/asset/\\?id=)(\\d{3,})", RegexOption.IGNORE_CASE)
        private val JSON_OBJECT_REGEX = Regex("\\{[^{}]*\\}")

        private fun extractJsonStringField(json: String, field: String): String? {
            val regex = Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            val raw = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
            return raw.replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\")
        }

        private fun extractJsonIntField(json: String, field: String): Int? {
            val regex = Regex("\"${Regex.escape(field)}\"\\s*:\\s*(-?\\d+)")
            return regex.find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

        fun mapHttpFailureReason(code: Int, hasCredentials: Boolean, isCdn: Boolean = false): String {
            val prefix = if (isCdn) "CDN HTTP $code" else "HTTP $code"
            return when (code) {
                401 -> if (!hasCredentials) "$prefix (no auth)" else "$prefix (missing or invalid credentials)"
                403 -> if (!hasCredentials) "$prefix (no auth)" else "$prefix (no permission or private asset)"
                404 -> "$prefix (not found)"
                429 -> "$prefix (rate limited)"
                else -> prefix
            }
        }

        fun classifyHttpStatus(code: Int): FailureKind = when {
            code == 408 || code == 429 || code in 500..599 -> FailureKind.TRANSIENT
            else -> FailureKind.PERMANENT
        }

        fun parseRetryAfterMs(headerVal: String?): Long? {
            val secs = headerVal?.trim()?.toLongOrNull() ?: return null
            return (secs * 1000L).coerceIn(0L, MAX_RETRY_DELAY_MS)
        }

        /**
         * If [bytes] is a small XML or binary RBXM Decal/Texture wrapper referencing an image ID,
         * returns that referenced numeric asset ID so the caller can perform one hop.
         */
        fun extractDecalTargetId(bytes: ByteArray): String? {
            if (bytes.size < 16 || bytes.size > MAX_DECAL_WRAPPER_BYTES) return null
            val headerProbe = String(bytes, 0, minOf(bytes.size, 32), StandardCharsets.US_ASCII)
                .trimStart()
                .lowercase()
            val looksLikeRbxWrapper = headerProbe.startsWith("<roblox")
            if (!looksLikeRbxWrapper) return null
            val text = String(bytes, StandardCharsets.UTF_8)
            val isDecalOrTexture = text.contains("Decal", ignoreCase = true) ||
                text.contains("Texture", ignoreCase = true) ||
                text.contains("Shirt", ignoreCase = true) ||
                text.contains("Pants", ignoreCase = true) ||
                text.contains("<url>", ignoreCase = true) ||
                text.contains("PROP", ignoreCase = false)
            if (!isDecalOrTexture) return null
            return DECAL_ID_REGEX.find(text)?.groupValues?.getOrNull(1)
        }
    }
}
