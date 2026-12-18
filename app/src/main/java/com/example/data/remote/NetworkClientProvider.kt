package com.example.data.remote

import android.util.Log
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLException

/**
 * Diagnostic categorization for network and connectivity events.
 * Provides clear, actionable insights for cellular operator issues (e.g. Hamrah Aval / MCI)
 * without ever leaking sensitive tokens or phone numbers.
 */
enum class NetworkErrorCategory(val code: String, val titlePersian: String) {
    DNS_RESOLUTION_FAILURE("DNS_ERROR", "خطای تحلیل آدرس سرور (DNS)"),
    TIMEOUT_FAILURE("TIMEOUT_ERROR", "پایان مهلت زمانی ارتباط (Timeout)"),
    TLS_HANDSHAKE_FAILURE("TLS_ERROR", "خطای دست‌دهی امن TLS/گواهی امنیتی"),
    TCP_CONNECT_FAILURE("CONNECT_ERROR", "عدم امکان برقراری ارتباط TCP با سرور"),
    HTTP_CLIENT_ERROR("HTTP_4XX", "خطای سمت کلاینت یا احراز هویت"),
    HTTP_SERVER_ERROR("HTTP_5XX", "خطای سمت سرور اصلی"),
    GENERAL_NETWORK_ERROR("NET_UNKNOWN", "خطای عمومی شبکه")
}

data class ClassifiedNetworkError(
    val category: NetworkErrorCategory,
    val technicalMessage: String,
    val userFacingMessage: String,
    val recommendedAction: String
)

/**
 * Custom DNS implementation that prioritizes IPv4 over IPv6 and recovers from broken,
 * stale, or blocked mobile-carrier DNS resolvers using direct-IP DoH and verified ArvanCloud edges.
 */
class ResilientDns(
    private val systemDns: Dns = Dns.SYSTEM,
    private val dohResolver: (String) -> List<InetAddress> = { host -> resolveViaDirectIpDoH(host) }
) : Dns {
    private data class CachedEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    companion object {
        private const val TAG = "ResilientDns"
        private const val CACHE_TTL_MS = 5 * 60 * 1000L

        private val ARVAN_KALAMET_HOSTS = setOf(
            "api.kalametgame.ir",
            "kalametgame.ir",
            "www.kalametgame.ir"
        )

        private val ARVAN_ANYCAST_IPV4_BYTES = listOf(
            byteArrayOf(185.toByte(), 143.toByte(), 233.toByte(), 235.toByte()),
            byteArrayOf(185.toByte(), 143.toByte(), 234.toByte(), 235.toByte())
        )

        private val IP_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        private val cache = ConcurrentHashMap<String, CachedEntry>()

        internal fun clearCache() {
            cache.clear()
        }

        private val literalIpDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val bytes = parseIpv4Bytes(hostname)
                    ?: throw UnknownHostException("Literal IP required for DoH endpoint: $hostname")
                return listOf(InetAddress.getByAddress(hostname, bytes))
            }
        }

        private val dohClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.SECONDS)
                .dns(literalIpDns)
                .build()
        }

        internal fun parseIpv4Bytes(ip: String): ByteArray? {
            val trimmed = ip.trim()
            if (!IP_LITERAL_REGEX.matches(trimmed)) return null
            val parts = trimmed.split(".")
            if (parts.size != 4) return null
            val out = ByteArray(4)
            for (i in 0 until 4) {
                val n = parts[i].toIntOrNull() ?: return null
                if (n !in 0..255) return null
                out[i] = n.toByte()
            }
            return out
        }

        internal fun verifiedEdgeFallbackFor(hostname: String): List<InetAddress> {
            val lower = hostname.trim().lowercase()
            if (lower !in ARVAN_KALAMET_HOSTS) return emptyList()
            return ARVAN_ANYCAST_IPV4_BYTES.map { ipBytes ->
                InetAddress.getByAddress(hostname, ipBytes)
            }
        }

        internal fun resolveViaDirectIpDoH(hostname: String): List<InetAddress> {
            val endpoints = listOf(
                "https://1.1.1.1/dns-query?name=$hostname&type=A",
                "https://8.8.8.8/resolve?name=$hostname&type=A",
                "https://1.0.0.1/dns-query?name=$hostname&type=A"
            )
            for (endpoint in endpoints) {
                try {
                    val req = Request.Builder()
                        .url(endpoint)
                        .header("Accept", "application/dns-json")
                        .get()
                        .build()
                    dohClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) return@use
                        val json = JSONObject(body)
                        val answers = json.optJSONArray("Answer") ?: return@use
                        val out = mutableListOf<InetAddress>()
                        for (i in 0 until answers.length()) {
                            val ans = answers.optJSONObject(i) ?: continue
                            if (ans.optInt("type", -1) != 1) continue
                            val data = ans.optString("data", "").trim()
                            val bytes = parseIpv4Bytes(data) ?: continue
                            out.add(InetAddress.getByAddress(hostname, bytes))
                        }
                        if (out.isNotEmpty()) {
                            return out
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Direct-IP DoH failed via $endpoint for $hostname: ${e.javaClass.simpleName}")
                }
            }
            return emptyList()
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val cleanHost = hostname.trim()
        if (cleanHost.equals("localhost", ignoreCase = true) ||
            cleanHost == "127.0.0.1" ||
            cleanHost == "::1" ||
            parseIpv4Bytes(cleanHost) != null
        ) {
            return systemDns.lookup(cleanHost)
        }

        val systemResolved = try {
            systemDns.lookup(cleanHost)
                .filter { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                .sortedWith(compareBy { it !is Inet4Address })
        } catch (e: Exception) {
            Log.w(TAG, "System DNS lookup failed for $cleanHost (${e.javaClass.simpleName})")
            emptyList()
        }
        if (systemResolved.isNotEmpty()) {
            return systemResolved
        }

        val now = System.currentTimeMillis()
        val cached = cache[cleanHost.lowercase()]
        if (cached != null && cached.expiresAtMs > now && cached.addresses.isNotEmpty()) {
            return cached.addresses
        }

        val dohResolved = try {
            dohResolver(cleanHost)
                .filter { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                .sortedWith(compareBy { it !is Inet4Address })
        } catch (e: Exception) {
            Log.w(TAG, "DoH lookup failed for $cleanHost (${e.javaClass.simpleName})")
            emptyList()
        }
        if (dohResolved.isNotEmpty()) {
            cache[cleanHost.lowercase()] = CachedEntry(dohResolved, now + CACHE_TTL_MS)
            return dohResolved
        }

        val edgeFallback = verifiedEdgeFallbackFor(cleanHost)
        if (edgeFallback.isNotEmpty()) {
            Log.w(TAG, "Using verified ArvanCloud edge fallback IPs for $cleanHost")
            return edgeFallback
        }

        throw UnknownHostException("Unable to resolve host \"$cleanHost\": system DNS and DoH failed")
    }
}

/**
 * Sanitizing interceptor: Logs network diagnostics (URL path, response code, latency)
 * while strictly omitting request/response bodies, query parameters with secrets, and authorization tokens.
 */
class SafeLoggingInterceptor : Interceptor {
    companion object {
        private const val TAG = "NetworkDiagnostics"
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.isHttps && !ApiConfig.isLocalTestUrl(request.url.toString())) {
            throw SSLHandshakeException("Cleartext HTTP is prohibited; HTTPS is required.")
        }
        val path = request.url.encodedPath
        val host = request.url.host
        val method = request.method
        val startTime = System.currentTimeMillis()

        Log.d(TAG, "-> $method ${request.url.scheme}://$host$path")

        val response: Response
        try {
            response = chain.proceed(request)
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            val classified = classifyNetworkException(e)
            Log.w(TAG, "<- FAILED $method https://$host$path in ${duration}ms [${classified.category.code}] ${e.javaClass.simpleName}")
            throw e
        }

        val duration = System.currentTimeMillis() - startTime
        Log.d(TAG, "<- ${response.code} $method https://$host$path (${duration}ms)")
        return response
    }
}

/**
 * Analyzes exceptions to identify whether the root cause is DNS, Timeout, TLS Handshake, or Connection drop.
 * Contains tailored Persian advice for Hamrah Aval (MCI) users.
 */
fun classifyNetworkException(e: Throwable): ClassifiedNetworkError {
    return when (e) {
        is UnknownHostException -> ClassifiedNetworkError(
            category = NetworkErrorCategory.DNS_RESOLUTION_FAILURE,
            technicalMessage = "DNS lookup failed for remote host: ${e.message?.take(60)}",
            userFacingMessage = "خطا در پیدا کردن آدرس سرور (DNS). ارتباط شبکه اینترنت شما برقرار نیست یا دامنه مسدود است.",
            recommendedAction = "در همراه اول: اتصال داده را خاموش و روشن کنید یا از یک DNS معتبر (مانند 1.1.1.1 یا 8.8.8.8) یا VPN پایدار استفاده نمایید."
        )
        is SocketTimeoutException -> ClassifiedNetworkError(
            category = NetworkErrorCategory.TIMEOUT_FAILURE,
            technicalMessage = "Socket timeout during connection/read: ${e.message?.take(60)}",
            userFacingMessage = "مهلت زمانی اتصال به پایان رسید (Timeout). سرور در زمان مقرر پاسخ نداد.",
            recommendedAction = "پایداری اتصال اینترنت خود را بررسی کنید و چند لحظه بعد دوباره تلاش نمایید."
        )
        is SSLHandshakeException,
        is SSLException -> ClassifiedNetworkError(
            category = NetworkErrorCategory.TLS_HANDSHAKE_FAILURE,
            technicalMessage = "TLS/SSL Handshake failure: ${e.message?.take(60)}",
            userFacingMessage = "خطا در برقراری ارتباط امن با سرور (TLS Handshake).",
            recommendedAction = "ارتباط امن TLS با سرور ${ApiConfig.activeHost()} با خطا مواجه شد. لطفاً پایداری اینترنت را بررسی نموده یا از اتصال مطمئن استفاده کنید."
        )
        is ConnectException -> ClassifiedNetworkError(
            category = NetworkErrorCategory.TCP_CONNECT_FAILURE,
            technicalMessage = "TCP Connection refused or unreachable: ${e.message?.take(60)}",
            userFacingMessage = "سرور در دسترس نیست یا اتصال توسط شبکه قطع شد.",
            recommendedAction = "پایداری اینترنت سیم‌کارت خود را بررسی کنید یا حالت پرواز را برای چند ثانیه فعال و غیرفعال کنید."
        )
        else -> ClassifiedNetworkError(
            category = NetworkErrorCategory.GENERAL_NETWORK_ERROR,
            technicalMessage = "${e.javaClass.simpleName}: ${e.message?.take(60)}",
            userFacingMessage = "خطای غیرمنتظره در ارتباط با سرور رخ داد.",
            recommendedAction = "اتصال اینترنت را بررسی و مجدداً تلاش کنید."
        )
    }
}

/**
 * Provides a resilient OkHttpClient configured for cellular networks and standard system TLS.
 */
object NetworkClientProvider {

    fun createResilientClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            // Enable retry on connection drop/reset
            .retryOnConnectionFailure(true)
            // Support both modern TLS and compatible TLS specifications
            .connectionSpecs(
                listOf(
                    ConnectionSpec.MODERN_TLS,
                    ConnectionSpec.COMPATIBLE_TLS,
                    ConnectionSpec.CLEARTEXT
                )
            )
            // Support HTTP/2 with transparent HTTP/1.1 fallback
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            // Prioritize IPv4 over IPv6 to avoid Hamrah Aval IPv6 packet drops
            .dns(ResilientDns())
            // Safe logging without leaking sensitive data
            .addInterceptor(SafeLoggingInterceptor())
            .build()
    }
}
