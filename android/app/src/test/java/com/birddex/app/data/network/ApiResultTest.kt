package com.birddex.app.data.network

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class ApiResultTest {

    private val json = ApiClients.json
    private val jsonType = "application/json".toMediaType()

    private fun errorResponse(code: Int, body: String): Response<Unit> =
        Response.error(code, body.toResponseBody(jsonType))

    @Test fun mapTransformsSuccessAndPreservesFailure() {
        val ok: ApiResult<Int> = ApiResult.Success(21)
        assertEquals(ApiResult.Success("42"), ok.map { (it * 2).toString() })

        val fail: ApiResult<Int> = ApiResult.Failure(ApiError.Network)
        assertEquals(fail, fail.map { it * 2 })
    }

    @Test fun apiCallReturnsSuccess() = runTest {
        assertEquals(ApiResult.Success("ok"), apiCall(json) { "ok" })
    }

    @Test fun apiCallMapsHttpException() = runTest {
        val badRequest = apiCall(json) {
            throw HttpException(errorResponse(400, """{"error":"Bad input"}"""))
        }
        assertEquals(ApiResult.Failure(ApiError.Http(400, "Bad input")), badRequest)

        val unauthorized = apiCall(json) {
            throw HttpException(errorResponse(401, """{"error":"Unauthorized"}"""))
        }
        assertEquals(ApiResult.Failure(ApiError.Unauthorized), unauthorized)
    }

    @Test fun apiCallMapsNetworkAndParsingErrors() = runTest {
        assertEquals(
            ApiResult.Failure(ApiError.Network),
            apiCall(json) { throw IOException("offline") },
        )

        val html = apiCall(json) {
            throw UnexpectedHtmlResponseException("https://birddex.fun/api/birds".toHttpUrl())
        }
        assertTrue(html is ApiResult.Failure && html.error is ApiError.Unexpected)

        val ser = apiCall(json) { throw SerializationException("bad json") }
        assertEquals(ApiResult.Failure(ApiError.Unexpected("bad json")), ser)

        val arg = apiCall(json) { throw IllegalArgumentException("bad arg") }
        assertEquals(ApiResult.Failure(ApiError.Unexpected("bad arg")), arg)
    }

    @Test fun apiCallRethrowsCancellationException() = runTest {
        var caught = false
        try {
            apiCall(json) { throw CancellationException("cancelled") }
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
    }

    @Test fun httpErrorParsesErrorAndMessageFields() {
        assertEquals(
            ApiError.Http(400, "Invalid birdId"),
            httpError(errorResponse(400, """{"error":"Invalid birdId"}"""), json),
        )
        assertEquals(
            ApiError.Http(429, "Too many requests"),
            httpError(errorResponse(429, """{"message":"Too many requests"}"""), json),
        )
        assertEquals(
            ApiError.Http(400, "Primary"),
            httpError(errorResponse(400, """{"error":"Primary","message":"Secondary"}"""), json),
        )
    }

    @Test fun httpErrorDoesNotTurnJsonNullIntoLiteralNullString() {
        val errorNull = httpError(errorResponse(500, """{"error":null}"""), json) as ApiError.Http
        assertEquals(500, errorNull.code)
        assertNull(errorNull.message)

        val messageNull = httpError(errorResponse(500, """{"message":null}"""), json) as ApiError.Http
        assertNull(messageNull.message)

        val fallback = httpError(errorResponse(500, """{"error":null,"message":"Fallback"}"""), json)
        assertEquals(ApiError.Http(500, "Fallback"), fallback)

        val topLevelNull = httpError(errorResponse(500, "null"), json) as ApiError.Http
        assertNull(topLevelNull.message)
    }

    @Test fun httpErrorHandlesBrokenErrorBodyStreamWithoutCrashing() {
        val failingBody = object : ResponseBody() {
            override fun contentType() = jsonType
            override fun contentLength() = -1L
            override fun source(): BufferedSource = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("stream reset")
                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()
        }
        val response = Response.error<Unit>(502, failingBody)

        assertEquals(ApiError.Http(502, null), httpError(response, json))
    }

    @Test fun httpErrorHandlesNullResponseAndNonJsonBody() {
        assertTrue(httpError(null, json) is ApiError.Unexpected)
        assertEquals(ApiError.Http(503, null), httpError(errorResponse(503, "Service Unavailable"), json))
    }
}
