package com.example.lifeapp.feature.transit.data.sync.fetcher

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class KmbSyncFetcherTest {

    private fun buildErrorResponse(
        code: Int,
        message: String,
        body: String,
        contentType: String = "text/html",
        headers: Map<String, String> = emptyMap()
    ): Response<String> {
        val rawBuilder = okhttp3.Response.Builder()
            .request(Request.Builder().url("https://data.etabus.gov.hk/v1/transport/kmb/route-stop").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(message)
            .header("content-type", contentType)
        headers.forEach { (k, v) -> rawBuilder.header(k, v) }
        return Response.error(body.toResponseBody(contentType.toMediaType()), rawBuilder.build())
    }

    @Test
    fun `formatHttpErrorDiagnostics extracts whitelisted headers collapses body and omits sensitive headers`() {
        val response = buildErrorResponse(
            code = 403,
            message = "Forbidden",
            body = "  <html>\n   <body>\tThe request is blocked.</body>  </html> ",
            contentType = "text/html",
            headers = mapOf(
                "x-azure-ref" to "20261231T150000Z-abc123",
                "x-cache" to "CONFIG_NOCACHE",
                "server" to "Microsoft-Azure-Application-Gateway",
                "set-cookie" to "secret=do-not-log",
                "authorization" to "Bearer secret-token"
            )
        )

        val diagnostics = KmbSyncFetcher.formatHttpErrorDiagnostics(response)

        assertTrue(diagnostics.startsWith("HTTP 403 Forbidden ["))
        assertTrue(diagnostics.contains("x-azure-ref=20261231T150000Z-abc123"))
        assertTrue(diagnostics.contains("x-cache=CONFIG_NOCACHE"))
        assertTrue(diagnostics.contains("content-type=text/html"))
        assertTrue(diagnostics.contains("server=Microsoft-Azure-Application-Gateway"))
        assertTrue(diagnostics.contains("body=\"<html> <body> The request is blocked.</body> </html>\""))
        assertFalse(diagnostics.contains("set-cookie"))
        assertFalse(diagnostics.contains("secret=do-not-log"))
        assertFalse(diagnostics.contains("authorization"))
        assertFalse(diagnostics.contains("Bearer secret-token"))
    }

    @Test
    fun `formatHttpErrorDiagnostics truncates long 403 error body to 200 characters`() {
        val longBody = "X".repeat(500)
        val response = buildErrorResponse(
            code = 403,
            message = "Forbidden",
            body = longBody,
            contentType = "text/plain"
        )

        val diagnostics = KmbSyncFetcher.formatHttpErrorDiagnostics(response)
        val expectedSnippet = "body=\"${"X".repeat(200)}\""
        assertTrue(diagnostics.contains(expectedSnippet))
        assertFalse(diagnostics.contains("X".repeat(201)))
    }

    @Test
    fun `formatHttpErrorDiagnostics captures retry-after on 429`() {
        val response = buildErrorResponse(
            code = 429,
            message = "Too Many Requests",
            body = "rate limited",
            contentType = "application/json",
            headers = mapOf("retry-after" to "60")
        )

        val diagnostics = KmbSyncFetcher.formatHttpErrorDiagnostics(response)

        assertTrue(diagnostics.contains("HTTP 429 Too Many Requests"))
        assertTrue(diagnostics.contains("retry-after=60"))
        assertTrue(diagnostics.contains("body=\"rate limited\""))
    }

    @Test
    fun `formatHttpErrorDiagnostics returns plain status for non-403 non-429 codes`() {
        val response = buildErrorResponse(
            code = 500,
            message = "Internal Server Error",
            body = "stack trace should not be appended",
            headers = mapOf("x-azure-ref" to "ignored-for-500")
        )

        assertEquals("HTTP 500 Internal Server Error", KmbSyncFetcher.formatHttpErrorDiagnostics(response))
    }
}
