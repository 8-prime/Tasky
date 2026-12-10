package dev.tasky.android.api

import dev.tasky.api.AuthResponse
import dev.tasky.api.CreateHouseholdRequest
import dev.tasky.api.CreateMealShareRequest
import dev.tasky.api.DeleteAccountRequest
import dev.tasky.api.ErrorBody
import dev.tasky.api.ErrorCode
import dev.tasky.api.HouseholdDetails
import dev.tasky.api.InviteResponse
import dev.tasky.api.JoinHouseholdRequest
import dev.tasky.api.LoginRequest
import dev.tasky.api.MealShareResponse
import dev.tasky.api.MeResponse
import dev.tasky.api.ParseRecipeRequest
import dev.tasky.api.ReceiptDraft
import dev.tasky.api.ReceiptModel
import dev.tasky.api.ReceiptProviderSettings
import dev.tasky.api.ReceiptProviderTestResult
import dev.tasky.api.RecipeDraft
import dev.tasky.api.RedeemMealShareRequest
import dev.tasky.api.RedeemMealShareResponse
import dev.tasky.api.ServerInfo
import dev.tasky.api.SyncRequest
import dev.tasky.api.SyncResponse
import dev.tasky.api.UpdateHouseholdRequest
import dev.tasky.api.UpdateMeRequest
import dev.tasky.api.UpdateReceiptProviderRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A non-2xx answer from the server. Network problems are plain [IOException]s. */
class ApiException(
    val status: Int,
    val code: ErrorCode?,
    message: String,
) : IOException(message) {
    val isUnauthorized: Boolean get() = status == 401 && code != ErrorCode.InvalidCredentials
}

/** What the sync engine needs from the server; faked in tests. */
fun interface SyncApi {
    suspend fun sync(householdId: String, request: SyncRequest): SyncResponse
}

/** Recipe import (docs/API.md, "Importing recipes"); faked in tests. */
fun interface RecipeApi {
    suspend fun parseRecipe(url: String): RecipeDraft
}

/** Receipt scanning (docs/API.md, "Receipt scanning"); faked in tests. */
interface ReceiptApi {
    suspend fun receiptProvider(householdId: String): ReceiptProviderSettings
    suspend fun setReceiptProvider(householdId: String, req: UpdateReceiptProviderRequest): ReceiptProviderSettings
    suspend fun removeReceiptProvider(householdId: String)
    suspend fun receiptModels(householdId: String): List<ReceiptModel>
    suspend fun testReceiptProvider(householdId: String): ReceiptProviderTestResult

    /**
     * Reads a receipt photo ([jpeg]) into a draft; nothing is saved. Takes seconds, up to about three
     * minutes. [onUpload] gets the share of the photo sent so far (0..1).
     */
    suspend fun parseReceipt(householdId: String, jpeg: ByteArray, onUpload: (Float) -> Unit = {}): ReceiptDraft
}

/**
 * REST client for one server. [token] is sent as a bearer token when present.
 * [onUnauthorized] runs when an authenticated request gets a 401 (session revoked).
 * [gate] checks the server's API version before the first request and after every response;
 * requests to a server this app can't work with fail with [IncompatibleVersionException].
 */
class ApiClient(
    private val http: OkHttpClient,
    baseUrl: String,
    private val token: String? = null,
    private val gate: VersionGate = VersionGate(),
    private val onUnauthorized: () -> Unit = {},
) : SyncApi, RecipeApi, ReceiptApi {
    val serverUrl: String = ServerUrl.normalize(baseUrl)
    private val api = "$serverUrl/api/v1"

    suspend fun serverInfo(): ServerInfo = get(SERVER_INFO)
    suspend fun createHousehold(req: CreateHouseholdRequest): AuthResponse = post("/auth/create-household", req)
    suspend fun join(req: JoinHouseholdRequest): AuthResponse = post("/auth/join", req)
    suspend fun login(req: LoginRequest): AuthResponse = post("/auth/login", req)
    suspend fun logout() { send<Unit>("POST", "/auth/logout", "{}", null) }
    suspend fun me(): MeResponse = get("/me")
    suspend fun updateMe(req: UpdateMeRequest): MeResponse = send("PATCH", "/me", req)
    suspend fun deleteAccount(req: DeleteAccountRequest) {
        send<Unit>("POST", "/me/delete", TaskyJson.encodeToString(DeleteAccountRequest.serializer(), req), null)
    }
    suspend fun household(id: String): HouseholdDetails = get("/households/$id")
    suspend fun updateHousehold(id: String, req: UpdateHouseholdRequest): HouseholdDetails =
        send("PATCH", "/households/$id", req)
    suspend fun createInvite(householdId: String): InviteResponse =
        send("POST", "/households/$householdId/invites", "{}", serializer<InviteResponse>())
    suspend fun shareMeal(householdId: String, req: CreateMealShareRequest): MealShareResponse =
        post("/households/$householdId/meal-shares", req)
    suspend fun redeemMealShare(householdId: String, req: RedeemMealShareRequest): RedeemMealShareResponse =
        post("/households/$householdId/meal-shares/redeem", req)

    /** Reads a recipe page into a draft; nothing is saved. */
    override suspend fun parseRecipe(url: String): RecipeDraft = post("/recipes/parse", ParseRecipeRequest(url))

    /** The recipe as a cookbook-style PDF, scaled to [servings]. */
    suspend fun mealPdf(householdId: String, mealId: String, servings: Int): ByteArray =
        withContext(Dispatchers.IO) { execute("GET", "/households/$householdId/meals/$mealId/pdf?servings=$servings", null) { it } }

    override suspend fun receiptProvider(householdId: String): ReceiptProviderSettings =
        get("/households/$householdId/receipt-provider")
    override suspend fun setReceiptProvider(householdId: String, req: UpdateReceiptProviderRequest): ReceiptProviderSettings =
        send("PUT", "/households/$householdId/receipt-provider", req)
    override suspend fun removeReceiptProvider(householdId: String) {
        send<Unit>("DELETE", "/households/$householdId/receipt-provider", null, null)
    }
    override suspend fun receiptModels(householdId: String): List<ReceiptModel> =
        get("/households/$householdId/receipt-provider/models")

    /** Reads the server's sample receipt: up to 90 s per try, so it gets the long timeout. */
    override suspend fun testReceiptProvider(householdId: String): ReceiptProviderTestResult =
        withContext(Dispatchers.IO) {
            execute("POST", "/households/$householdId/receipt-provider/test", ByteArray(0).toRequestBody(null), slow = true) {
                decode(serializer<ReceiptProviderTestResult>(), it)
            }
        }

    override suspend fun parseReceipt(householdId: String, jpeg: ByteArray, onUpload: (Float) -> Unit): ReceiptDraft =
        withContext(Dispatchers.IO) {
            val body = ProgressBody(jpeg.toRequestBody(JPEG), onUpload)
            execute("POST", "/households/$householdId/receipts/parse", body, slow = true) { decode(serializer<ReceiptDraft>(), it) }
        }

    override suspend fun sync(householdId: String, request: SyncRequest): SyncResponse =
        post("/households/$householdId/sync", request)

    private suspend inline fun <reified R> get(path: String): R = send("GET", path, null, serializer<R>())

    private suspend inline fun <reified B, reified R> post(path: String, body: B): R =
        send("POST", path, body)

    private suspend inline fun <reified B, reified R> send(method: String, path: String, body: B): R =
        send(method, path, TaskyJson.encodeToString(serializer<B>(), body), serializer<R>())

    /** Runs on the IO dispatcher: the response body is read (blocking) here. */
    private suspend fun <R> send(method: String, path: String, json: String?, out: KSerializer<R>?): R =
        withContext(Dispatchers.IO) {
            execute(method, path, json?.toRequestBody(JSON)) { body ->
                @Suppress("UNCHECKED_CAST")
                if (out == null) return@execute Unit as R
                decode(out, body)
            }
        }

    private fun <R> decode(out: KSerializer<R>, body: ByteArray): R = try {
        TaskyJson.decodeFromString(out, body.decodeToString())
    } catch (e: IllegalArgumentException) {
        throw IOException("Unexpected response from server", e)
    }

    /**
     * Sends the request; a successful response's body goes to [decode], errors throw.
     * [slow]: the server may take minutes to answer (receipt scanning), so the read timeout is longer.
     */
    private suspend fun <R> execute(
        method: String,
        path: String,
        requestBody: RequestBody?,
        slow: Boolean = false,
        decode: (ByteArray) -> R,
    ): R {
        val versionCheck = path != SERVER_INFO
        if (versionCheck) gate.ensureCompatible { send("GET", SERVER_INFO, null, serializer<ServerInfo>()) }
        val builder = Request.Builder().url(api + path).header(ApiVersions.REQUEST_HEADER, ApiVersions.APP.toString())
        token?.let { builder.header("Authorization", "Bearer $it") }
        builder.method(method, requestBody)
        val client = if (slow) http.newBuilder().readTimeout(SLOW_READ_TIMEOUT_S, TimeUnit.SECONDS).build() else http
        client.newCall(builder.build()).await().use { response ->
            val body = response.body.bytes()
            // Proxies' own error pages have no version headers: only real server answers count.
            response.header(ApiVersions.SERVER_HEADER)?.toIntOrNull()?.let { serverApi ->
                gate.record(ApiVersions.evaluate(serverApi, response.header(ApiVersions.MIN_CLIENT_HEADER)?.toIntOrNull()))
            }
            if (response.code == 426) {
                gate.record(Compatibility.AppOutdated)
                throw IncompatibleVersionException(Compatibility.AppOutdated)
            }
            gate.status.value.let { if (versionCheck && it != Compatibility.Ok) throw IncompatibleVersionException(it) }
            if (!response.isSuccessful) {
                val error = runCatching { TaskyJson.decodeFromString<ErrorBody>(body.decodeToString()) }.getOrNull()
                val ex = ApiException(response.code, error?.error, error?.message ?: "HTTP ${response.code}")
                if (token != null && ex.isUnauthorized) onUnauthorized()
                throw ex
            }
            return decode(body)
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val JPEG = "image/jpeg".toMediaType()
        /** Receipt scans: 90 s per try on the server, one retry, plus the upload. */
        private const val SLOW_READ_TIMEOUT_S = 240L
        private const val SERVER_INFO = "/server-info"
    }
}

/** Reports how much of [body] was written, as a share from 0 to 1. */
internal class ProgressBody(private val body: RequestBody, private val onProgress: (Float) -> Unit) : RequestBody() {
    override fun contentType(): MediaType? = body.contentType()
    override fun contentLength(): Long = body.contentLength()

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength().coerceAtLeast(1)
        var written = 0L
        val counting = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                written += byteCount
                onProgress((written.toFloat() / total).coerceAtMost(1f))
            }
        }.buffer()
        body.writeTo(counting)
        counting.flush()
    }
}

/** Runs the call asynchronously and cancels it with the coroutine. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
