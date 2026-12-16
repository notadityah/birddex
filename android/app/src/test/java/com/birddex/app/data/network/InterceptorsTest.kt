package com.birddex.app.data.network

import java.util.concurrent.atomic.AtomicLong
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InterceptorsTest {

    private val apiServer = MockWebServer()
    private val otherServer = MockWebServer()

    @Before fun setUp() {
        apiServer.start()
        otherServer.start()
    }

    @After fun tearDown() {
        apiServer.close()
        otherServer.close()
    }

    @Test fun authOriginInterceptorScopesToApiOriginAndAuthPath() {
        val baseUrl = apiServer.url("/")
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthOriginInterceptor(baseUrl))
            .build()

        apiServer.enqueue(MockResponse.Builder().code(200).body("{}").build())
        apiServer.enqueue(MockResponse.Builder().code(200).body("{}").build())
        apiServer.enqueue(MockResponse.Builder().code(200).body("{}").build())
        otherServer.enqueue(MockResponse.Builder().code(200).body("{}").build())

        client.newCall(Request.Builder().url(apiServer.url("/api/auth/sign-out")).build()).execute().close()
        assertEquals(ApiClients.originOf(baseUrl), apiServer.takeRequest().headers["Origin"])

        // Existing Origin header is preserved.
        client.newCall(
            Request.Builder().url(apiServer.url("/api/auth/sign-out")).header("Origin", "https://custom.example").build(),
        ).execute().close()
        assertEquals("https://custom.example", apiServer.takeRequest().headers["Origin"])

        // Non-auth API calls do not receive Origin.
        client.newCall(Request.Builder().url(apiServer.url("/api/birds")).build()).execute().close()
        assertNull(apiServer.takeRequest().headers["Origin"])

        // Different origin (different port) does not receive BirdDex's Origin even on /api/auth/.
        client.newCall(Request.Builder().url(otherServer.url("/api/auth/sign-out")).build()).execute().close()
        assertNull(otherServer.takeRequest().headers["Origin"])
    }

    @Test fun htmlErrorPageInterceptorScopesToApiOriginAndApiPath() {
        val baseUrl = apiServer.url("/")
        val client = OkHttpClient.Builder()
            .addInterceptor(HtmlErrorPageInterceptor(baseUrl))
            .build()

        apiServer.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "text/html; charset=utf-8").body("<html/>").build(),
        )
        var threw = false
        try {
            client.newCall(Request.Builder().url(apiServer.url("/api/birds")).build()).execute().close()
        } catch (_: UnexpectedHtmlResponseException) {
            threw = true
        }
        assertTrue(threw)

        // Non-2xx HTML passes through as a normal HTTP error.
        apiServer.enqueue(
            MockResponse.Builder().code(502).addHeader("Content-Type", "text/html").body("<html>502</html>").build(),
        )
        client.newCall(Request.Builder().url(apiServer.url("/api/birds")).build()).execute().use { response ->
            assertEquals(502, response.code)
        }

        // HTML from a different origin is ignored even if its path starts with /api/.
        otherServer.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<html/>").build(),
        )
        client.newCall(Request.Builder().url(otherServer.url("/api/birds")).build()).execute().use { response ->
            assertEquals(200, response.code)
        }
    }

    @Test fun unauthorizedInterceptorCapturesGenerationBeforeProceedAndScopesToApiOrigin() {
        val baseUrl = apiServer.url("/")
        val generation = AtomicLong(7L)
        val reported = mutableListOf<Long>()

        apiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Simulate a new session starting while this request is in flight.
                if (request.url.encodedPath == "/api/sightings") {
                    generation.set(99L)
                }
                return MockResponse.Builder().code(401).body("""{"error":"Unauthorized"}""").build()
            }
        }
        otherServer.enqueue(MockResponse.Builder().code(401).body("denied").build())

        val client = OkHttpClient.Builder()
            .addInterceptor(UnauthorizedInterceptor(baseUrl, generation::get, reported::add))
            .build()

        // Same-origin /api/ 401 reports the generation captured BEFORE the request went out (7, not 99).
        client.newCall(Request.Builder().url(apiServer.url("/api/sightings")).build()).execute().close()
        assertEquals(listOf(7L), reported)

        // /api/auth/ 401 is ignored.
        client.newCall(Request.Builder().url(apiServer.url("/api/auth/sign-in/email")).build()).execute().close()
        assertEquals(listOf(7L), reported)

        // Third-party host 401 is ignored even on an /api/ path.
        client.newCall(Request.Builder().url(otherServer.url("/api/sightings")).build()).execute().close()
        assertEquals(listOf(7L), reported)
    }
}
