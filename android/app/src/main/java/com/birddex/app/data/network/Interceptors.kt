package com.birddex.app.data.network

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/** True when [this] and [other] share scheme, host (case-insensitive), and port. */
internal fun HttpUrl.sameOriginAs(other: HttpUrl): Boolean =
    scheme == other.scheme &&
        host.equals(other.host, ignoreCase = true) &&
        port == other.port

/**
 * Adds the website's `Origin` to better-auth calls on the BirdDex API origin. better-auth
 * rejects any auth request that carries a session cookie without one (403 MISSING_OR_NULL_ORIGIN),
 * which would break sign-out and every call made while signed in.
 */
class AuthOriginInterceptor(
    private val apiBaseUrl: HttpUrl,
    private val origin: String = ApiClients.originOf(apiBaseUrl),
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val needsOrigin = request.url.sameOriginAs(apiBaseUrl) &&
            request.url.encodedPath.startsWith("/api/auth/") &&
            request.header("Origin") == null
        return chain.proceed(if (needsOrigin) request.newBuilder().header("Origin", origin).build() else request)
    }
}

/**
 * Turns a "successful" HTML page from a BirdDex `/api/` path into an error. CloudFront used to
 * answer API 403/404s with the website's index.html and status 200 (since fixed in production);
 * this keeps such a page from ever being read as success if it comes back.
 */
class HtmlErrorPageInterceptor(private val apiBaseUrl: HttpUrl) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        val isHtml = response.header("Content-Type").orEmpty().startsWith("text/html", ignoreCase = true)
        if (request.url.sameOriginAs(apiBaseUrl) &&
            request.url.encodedPath.startsWith("/api/") &&
            response.isSuccessful &&
            isHtml
        ) {
            response.close()
            throw UnexpectedHtmlResponseException(request.url)
        }
        return response
    }
}

/**
 * Reports a `401` from the BirdDex API (session expired or revoked) via [onSessionExpired],
 * passing the session generation captured before the request started so a stale in-flight 401
 * cannot sign out a newer session. better-auth's own `/api/auth/` calls are skipped: there a
 * 401 means e.g. a wrong password, not that the current session is gone.
 */
class UnauthorizedInterceptor(
    private val apiBaseUrl: HttpUrl,
    private val currentGeneration: () -> Long = { 0L },
    private val onSessionExpired: (Long) -> Unit,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val generation = currentGeneration()
        val response = chain.proceed(request)
        val path = request.url.encodedPath
        if (response.code == 401 &&
            request.url.sameOriginAs(apiBaseUrl) &&
            path.startsWith("/api/") &&
            !path.startsWith("/api/auth/")
        ) {
            onSessionExpired(generation)
        }
        return response
    }
}

class UnexpectedHtmlResponseException(url: HttpUrl) :
    IOException("Expected JSON from ${url.encodedPath} but got an HTML page")
