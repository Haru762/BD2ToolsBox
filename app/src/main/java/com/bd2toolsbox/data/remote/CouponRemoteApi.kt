package com.bd2toolsbox.data.remote

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 多源兑换码聚合的轻量 HTTP 读取层。
 * 沿用项目统一的 `HttpURLConnection` 规范，单路超时短、任一源不可达均独立返回 `null`。
 */
@Singleton
class CouponRemoteApi @Inject constructor() {

    fun getText(
        url: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
        userAgent: String = UA,
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "application/json, text/html, */*")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "HTTP ${conn.responseCode}: $url")
                return null
            }
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                .takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.w(TAG, "Fetch failed: $url (${e.message})")
            null
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        private const val TAG = "CouponRemoteApi"
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 8_000
        const val UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
