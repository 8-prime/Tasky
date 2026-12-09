package dev.tasky.android.api

import dev.tasky.api.ErrorCode
import dev.tasky.api.UpdateReceiptProviderRequest
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The receipt endpoints of [ApiClient] against a fake server (docs/API.md, "Receipt scanning"). */
class ReceiptApiTest {
    private class Sent(val request: Request, val body: ByteArray?)

    private val sent = mutableListOf<Sent>()
    private var answer: (Request) -> Pair<Int, String> = { 200 to "{}" }

    private val http = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> Buffer().also(b::writeTo).readByteArray() }
            sent += Sent(req, body)
            val (code, text) = if (req.url.encodedPath.endsWith("/server-info")) {
                200 to """{"name":"tasky","version":"x","api_version":${ApiVersions.APP},"server_time_ms":1}"""
            } else {
                answer(req)
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .header(ApiVersions.SERVER_HEADER, ApiVersions.APP.toString())
                .body(text.toResponseBody("application/json".toMediaType()))
                .build()
        },
    ).build()

    private val client = ApiClient(http, "https://tasky.example.com", "token")
    private fun last() = sent.last()

    @Test
    fun parseSendsTheJpegAndReportsTheUpload() = runBlocking {
        answer = {
            200 to """{"merchant":"REWE","date":"2026-11-28","currency":"EUR","total_minor":9865,
                "lines":[{"name":"STEAKHUEFTE","amount_minor":1016},{"name":"LEERGUT EINWEG","amount_minor":-125}],
                "sum_mismatch_minor":null}"""
        }
        val jpeg = ByteArray(20_000) { it.toByte() }
        val progress = mutableListOf<Float>()
        val draft = client.parseReceipt("h1", jpeg) { progress += it }
        assertEquals("POST", last().request.method)
        assertEquals("/api/v1/households/h1/receipts/parse", last().request.url.encodedPath)
        assertEquals("image/jpeg", last().request.body!!.contentType().toString())
        assertEquals(ApiVersions.APP.toString(), last().request.header(ApiVersions.REQUEST_HEADER))
        assertArrayEquals(jpeg, last().body)
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })
        assertEquals(9865L, draft.total_minor)
        assertEquals(-125L, draft.lines.last().amount_minor)
        assertNull(draft.sum_mismatch_minor)
    }

    @Test
    fun receiptErrorsArriveWithTheirCodes() = runBlocking {
        for ((status, code) in listOf(
            409 to ErrorCode.ReceiptScanningNotConfigured, 422 to ErrorCode.ProviderKeyInvalid,
            422 to ErrorCode.ProviderCreditsExhausted, 422 to ErrorCode.ModelUnavailable, 503 to ErrorCode.ProviderUnavailable,
            422 to ErrorCode.ReceiptUnreadable, 409 to ErrorCode.Busy, 429 to ErrorCode.RateLimited, 413 to ErrorCode.PayloadTooLarge,
        )) {
            answer = { status to """{"error":"${code.string}","message":"m"}""" }
            try {
                client.parseReceipt("h1", ByteArray(10))
                fail("expected $code")
            } catch (e: ApiException) {
                assertEquals(status, e.status)
                assertEquals(code, e.code)
            }
        }
    }

    @Test
    fun providerSetupCallsTheRightRoutes() = runBlocking {
        answer = { 200 to """{"configured":true,"model":"anthropic/claude-haiku-5.5","key_hint":"sk-or-…one"}""" }
        assertEquals("sk-or-…one", client.receiptProvider("h1").key_hint)
        assertEquals("GET", last().request.method)
        assertEquals("/api/v1/households/h1/receipt-provider", last().request.url.encodedPath)

        client.setReceiptProvider("h1", UpdateReceiptProviderRequest(model = "anthropic/claude-haiku-5.5"))
        assertEquals("PUT", last().request.method)
        // Without a key the stored one is kept: the field is left out.
        assertEquals("""{"model":"anthropic/claude-haiku-5.5"}""", last().body!!.decodeToString())

        answer = { 204 to "" }
        client.removeReceiptProvider("h1")
        assertEquals("DELETE", last().request.method)
        assertEquals("/api/v1/households/h1/receipt-provider", last().request.url.encodedPath)

        answer = { 200 to """[{"id":"a/b","name":"B","recommended":true,"suggested_fallback":"c/d","cost_per_receipt_usd":0.004}]""" }
        assertEquals("c/d", client.receiptModels("h1").single().suggested_fallback)
        assertEquals("/api/v1/households/h1/receipt-provider/models", last().request.url.encodedPath)

        answer = { 200 to """{"ok":true,"lines_matched":44,"lines_expected":44,"seconds":8.1}""" }
        assertEquals(44, client.testReceiptProvider("h1").lines_matched)
        assertEquals("POST", last().request.method)
        assertEquals("/api/v1/households/h1/receipt-provider/test", last().request.url.encodedPath)
        assertEquals(0, last().body!!.size)
    }
}
