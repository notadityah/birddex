package com.birddex.app.data.network

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DebugHttpLoggerTest {

    private val apiServer = MockWebServer()
    private val s3Server = MockWebServer()
    private val logs = mutableListOf<String>()
    private lateinit var client: OkHttpClient

    @Before fun setUp() {
        apiServer.start()
        s3Server.start()
        client = OkHttpClient.Builder()
            .addInterceptor(ApiClients.debugHttpLogger(apiServer.url("/"), log = logs::add))
            .build()
    }

    @After fun tearDown() {
        apiServer.close()
        s3Server.close()
    }

    private fun joinedLogs(): String = logs.joinToString("\n")

    @Test fun redactsCookieAndAuthorizationHeaders() {
        apiServer.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .addHeader("Set-Cookie", "better-auth.session_token=secret-set-cookie; HttpOnly")
                .body("""{"ok":true}""")
                .build(),
        )

        client.newCall(
            Request.Builder()
                .url(apiServer.url("/api/birds"))
                .header("Cookie", "better-auth.session_token=secret-req-cookie")
                .header("Authorization", "Bearer super-secret-jwt")
                .build(),
        ).execute().close()

        val output = joinedLogs()
        assertFalse(output, output.contains("secret-req-cookie"))
        assertFalse(output, output.contains("secret-set-cookie"))
        assertFalse(output, output.contains("super-secret-jwt"))
    }

    @Test fun authCallsLogHeadersOnlyAndRedactTokenQueryParam() {
        apiServer.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .body("""{"token":"response-session-token"}""")
                .build(),
        )

        client.newCall(
            Request.Builder()
                .url(apiServer.url("/api/auth/verify-email?token=verify-secret-token&callbackURL=https://birddex.fun/login"))
                .post("""{"password":"my-plain-password"}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().close()

        val output = joinedLogs()
        assertFalse(output, output.contains("verify-secret-token"))
        assertFalse(output, output.contains("my-plain-password"))
        assertFalse(output, output.contains("response-session-token"))
    }

    @Test fun detectCallLogsHeadersOnly() {
        apiServer.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .body("""{"predictions":[]}""")
                .build(),
        )

        client.newCall(
            Request.Builder()
                .url(apiServer.url("/api/detect"))
                .post("""{"imageBase64":"HUGE_BASE64_PHOTO_MARKER","topN":5}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().close()

        val output = joinedLogs()
        assertFalse(output, output.contains("HUGE_BASE64_PHOTO_MARKER"))
    }

    @Test fun nonApiHostPresignedS3UploadLogsHeadersOnlyAndRedactsAmzParams() {
        s3Server.enqueue(MockResponse.Builder().code(200).body("").build())

        val url = s3Server.url(
            "/images/u1/photo.jpg?X-Amz-Credential=AKIASECRET%2F2026&X-Amz-Security-Token=IQoJSECRET%3D%3D&X-Amz-Signature=deadbeefsecret",
        )
        client.newCall(
            Request.Builder()
                .url(url)
                .put("RAW_UPLOAD_PAYLOAD_MARKER".toRequestBody("image/jpeg".toMediaType()))
                .build(),
        ).execute().close()

        val output = joinedLogs()
        assertFalse(output, output.contains("RAW_UPLOAD_PAYLOAD_MARKER"))
        assertFalse(output, output.contains("AKIASECRET"))
        assertFalse(output, output.contains("IQoJSECRET"))
        assertFalse(output, output.contains("deadbeefsecret"))
    }

    @Test fun sameOriginStaticAssetsLogHeadersOnly() {
        apiServer.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "image/jpeg")
                .body("RAW_BIRD_IMAGE_BYTES_MARKER")
                .build(),
        )

        client.newCall(Request.Builder().url(apiServer.url("/birds/galah.jpg")).build()).execute().close()

        val output = joinedLogs()
        assertFalse(output, output.contains("RAW_BIRD_IMAGE_BYTES_MARKER"))
    }

    @Test fun redactsPresignedS3ParamsAndTokensInsideLoggedResponseBodies() {
        apiServer.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .body(
                    """{"id":"s1","imageUrl":"https://bucket.s3.amazonaws.com/img.jpg?X-Amz-Credential=AKIA_BODY&X-Amz-Security-Token=SEC_BODY%2F1&X-Amz-Signature=SIG_BODY","altUrl":"https://bucket.s3.amazonaws.com/img2.jpg?X-Amz-Signature=UNI_SIG\u0026token=TOK_BODY"}""",
                )
                .build(),
        )

        client.newCall(Request.Builder().url(apiServer.url("/api/sightings")).build()).execute().close()

        val output = joinedLogs()
        assertTrue(output, output.contains("\"id\":\"s1\""))
        assertTrue(output, output.contains("X-Amz-Signature=REDACTED"))
        assertFalse(output, output.contains("AKIA_BODY"))
        assertFalse(output, output.contains("SEC_BODY"))
        assertFalse(output, output.contains("SIG_BODY"))
        assertFalse(output, output.contains("UNI_SIG"))
        assertFalse(output, output.contains("TOK_BODY"))
    }
}
