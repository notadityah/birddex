package com.birddex.app.data.network

import android.util.Log
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Builds the HTTP stack. NetworkModule uses these for the app and the unit tests use them
 * against a fake server, so tests exercise the same interceptors the app runs.
 */
object ApiClients {

    val json: Json = Json {
        ignoreUnknownKeys = true // the API can add fields without breaking the app
        explicitNulls = false
    }

    private val SENSITIVE_QUERY_PARAM = Regex(
        pattern = """([?&]|\\u0026)(X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token|token)=([^&\s"'#<>\\]+)""",
        option = RegexOption.IGNORE_CASE,
    )

    fun okHttpClient(
        baseUrl: String,
        cookieJar: CookieJar,
        userAgent: String,
        debugLogging: Boolean,
        /** Reads the active session generation before an API call goes out. */
        currentSessionGeneration: () -> Long = { 0L },
        /** Called (on an OkHttp thread) when the API says that generation's session is gone. */
        onSessionExpired: (Long) -> Unit = {},
    ): OkHttpClient {
        val apiBaseUrl = baseUrl.toHttpUrl()
        return OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
            }
            .addInterceptor(AuthOriginInterceptor(apiBaseUrl, originOf(apiBaseUrl)))
            .addInterceptor(HtmlErrorPageInterceptor(apiBaseUrl))
            .addInterceptor(UnauthorizedInterceptor(apiBaseUrl, currentSessionGeneration, onSessionExpired))
            // Lambda cold starts can take several seconds (detect is slowest).
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            // Added last so it logs exactly what goes on the wire (including Origin).
            .apply { if (debugLogging) addInterceptor(debugHttpLogger(apiBaseUrl)) }
            .build()
    }

    fun retrofit(baseUrl: String, client: OkHttpClient): Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl.trimEnd('/') + "/")
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    /** `https://birddex.fun/anything` → `https://birddex.fun` (port kept if non-default). */
    fun originOf(baseUrl: String): String = originOf(baseUrl.toHttpUrl())

    internal fun originOf(url: HttpUrl): String {
        val defaultPort = if (url.scheme == "https") 443 else 80
        return "${url.scheme}://${url.host}" + if (url.port != defaultPort) ":${url.port}" else ""
    }

    internal fun redactSensitiveQueryParams(message: String): String =
        SENSITIVE_QUERY_PARAM.replace(message) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}=REDACTED"
        }

    /**
     * Debug-only HTTP log (logcat tag BirdDexHttp). Never prints credentials: cookie and auth
     * headers are redacted everywhere, /api/auth/ calls log headers only (their bodies carry
     * passwords and session tokens), /api/detect logs headers only (base64 photo payload),
     * non-API hosts (e.g. presigned S3 PUT uploads) log headers only, and sensitive query
     * parameters are redacted in both request lines and logged response bodies.
     */
    internal fun debugHttpLogger(
        apiBaseUrl: HttpUrl,
        log: (String) -> Unit = { Log.d("BirdDexHttp", it) },
    ): Interceptor {
        fun logger(level: HttpLoggingInterceptor.Level) =
            HttpLoggingInterceptor { message -> log(redactSensitiveQueryParams(message).replace(Regex("/api/uploads/[a-fA-F0-9-]+"), "/api/uploads/…")) }.apply {
                this.level = level
                redactHeader("Cookie")
                redactHeader("Set-Cookie")
                redactHeader("Authorization")
                // Presigned S3 links (photo uploads) work for anyone holding them until they
                // expire, and so does an email-verification token (GET verify-email?token=).
                redactQueryParams("X-Amz-Signature", "X-Amz-Credential", "X-Amz-Security-Token", "token")
            }
        val withBodies = logger(HttpLoggingInterceptor.Level.BODY)
        val headersOnly = logger(HttpLoggingInterceptor.Level.HEADERS)
        return Interceptor { chain ->
            val url = chain.request().url
            val path = url.encodedPath
            val headersOnlyCall = !url.sameOriginAs(apiBaseUrl) ||
                !path.startsWith("/api/") ||
                path.startsWith("/api/auth/") ||
                path.startsWith("/api/uploads/") || path == "/api/detect"
            (if (headersOnlyCall) headersOnly else withBodies).intercept(chain)
        }
    }
}
