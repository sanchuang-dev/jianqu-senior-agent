package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.admission.RentalOrderView
import cn.sanchuang.jianqu.admission.RentalPlanView
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** No default credential interceptor, cookie jar, redirect, or retry. Only the fixed device route. */
internal class DeviceHttpsClient(private val binding: DeviceBinding) {
    private fun newClient() = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    private var client = newClient()
    private val cleanup = Executors.newSingleThreadExecutor { action ->
        Thread(action, "jianqu-http-cleanup").apply { isDaemon = true }
    }
    private var closed = false

    /** A live TLS socket may write during close. Dispose transports off Android's
     * main thread even when an Activity closes its provider. */
    private fun retire(previous: OkHttpClient) {
        cleanup.execute {
            try {
                previous.dispatcher.cancelAll()
                previous.connectionPool.evictAll()
            } finally {
                previous.dispatcher.executorService.shutdown()
            }
        }
    }

    /** Discard sockets and worker state tied to the previous Android default network.
     * Canceled enrollment writes remain uncertain; this never replays them. */
    fun networkChanged() {
        if (closed) return
        val previous = client
        client = newClient()
        retire(previous)
    }

    private class OneShotJson(private val bytes: ByteArray) : RequestBody() {
        override fun contentType() = "application/json; charset=utf-8".toMediaType()
        override fun contentLength() = bytes.size.toLong()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        fun clear() { bytes.fill(0) }
    }

    internal fun enrollmentRequest(code: String, installationId: String): Request =
        Request.Builder().url(binding.origin + "/api/device/v1/enroll")
            .header("X-Jianqu-Environment", binding.environment.name)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .post(OneShotJson(EnrollmentWire.body(code, installationId).toByteArray(Charsets.UTF_8))).build()

    private class WireResponse(
        val status: Int, val requestId: String?, val noStore: Boolean,
        val isJson: Boolean, val retryAfter: String?, val body: String
    )

    private fun readResponse(r: Response): WireResponse {
        val rb = r.body ?: throw IOException("Missing body")
        val source = rb.source()
        if (source.request(65537L)) throw IOException("Oversize response")
        val bytes = source.readByteArray()
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } finally { bytes.fill(0) }
        val type = rb.contentType()
        return WireResponse(r.code, r.headers.values("X-Request-Id").singleOrNull(),
            r.cacheControl.noStore, type?.type == "application" && type.subtype == "json" &&
                type.charset(Charsets.UTF_8) == Charsets.UTF_8,
            r.headers.values("Retry-After").singleOrNull(), text)
    }

    fun enroll(code: String, installationId: String, completed: (EnrollmentResult) -> Unit): Call {
        val request = enrollmentRequest(code, installationId)
        val body = request.body as OneShotJson
        val call = client.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                body.clear()
                completed(EnrollmentResult.Uncertain(when (e) {
                    is SSLException -> EnrollmentFailure.TLS
                    is InterruptedIOException -> EnrollmentFailure.TIMEOUT
                    else -> EnrollmentFailure.NETWORK
                }))
            }
            override fun onResponse(call: Call, response: Response) {
                body.clear()
                val result = try {
                    response.use { r ->
                        val w = readResponse(r)
                        EnrollmentWire.decode(binding, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body)
                    }
                } catch (_: InterruptedIOException) { EnrollmentResult.Uncertain(EnrollmentFailure.TIMEOUT) }
                catch (_: Exception) { EnrollmentResult.Uncertain(EnrollmentFailure.RESPONSE) }
                completed(result)
            }
        })
        return call
    }

    internal fun admissionRequest(credential: DeviceCredential): Request {
        require(credential.binding == binding)
        return Request.Builder().url(binding.origin + "/api/device/v1/admission")
            .header("X-Jianqu-Environment", binding.environment.name)
            .header("Authorization", "Bearer " + credential.token)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .get().build()
    }

    fun admission(credential: DeviceCredential, completed: (AdmissionResult) -> Unit): Call {
        val call = client.newCall(admissionRequest(credential))
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                completed(AdmissionResult.Failed(when (e) {
                    is SSLException -> AdmissionFailure.TLS
                    is InterruptedIOException -> AdmissionFailure.TIMEOUT
                    else -> AdmissionFailure.NETWORK
                }))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { r ->
                        val w = readResponse(r)
                        AdmissionWire.decode(credential, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body)
                    }
                } catch (_: InterruptedIOException) { AdmissionResult.Failed(AdmissionFailure.TIMEOUT) }
                catch (_: Exception) { AdmissionResult.Failed(AdmissionFailure.RESPONSE) }
                completed(result)
            }
        })
        return call
    }


    private fun authenticated(credential: DeviceCredential, path: String): Request.Builder {
        require(credential.binding == binding)
        return Request.Builder().url(binding.origin + "/api/device/v1" + path)
            .header("X-Jianqu-Environment", binding.environment.name)
            .header("Authorization", "Bearer " + credential.token)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
    }

    private fun <T> executeRental(call: Call, completed: (RentalResult<T>) -> Unit, decode: (WireResponse) -> RentalResult<T>) {
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                completed(RentalResult.Failure(when (e) {
                    is SSLException -> RentalFailure.TLS
                    is InterruptedIOException -> RentalFailure.TIMEOUT
                    else -> RentalFailure.NETWORK
                }))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { r -> decode(readResponse(r)) }
                } catch (_: InterruptedIOException) { RentalResult.Failure(RentalFailure.TIMEOUT) }
                catch (_: Exception) { RentalResult.Failure(RentalFailure.RESPONSE) }
                completed(result)
            }
        })
    }

    fun rentalPlans(credential: DeviceCredential, completed: (RentalResult<List<RentalPlanView>>) -> Unit): Call {
        val call = client.newCall(authenticated(credential, "/rental-plans").get().build())
        executeRental(call, completed) { w -> RentalWire.plans(credential, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body) }
        return call
    }

    fun createRentalOrder(credential: DeviceCredential, planId: String, idempotencyKey: String,
                          completed: (RentalResult<RentalOrderView>) -> Unit): Call {
        val body = buildJsonObject { put("planId", planId); put("idempotencyKey", idempotencyKey) }.toString()
        val call = client.newCall(authenticated(credential, "/rental-orders")
            .post(OneShotJson(body.toByteArray(Charsets.UTF_8))).build())
        executeRental(call, completed) { w -> RentalWire.order(credential, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body) }
        return call
    }

    fun rentalOrder(credential: DeviceCredential, orderId: String, completed: (RentalResult<RentalOrderView>) -> Unit): Call {
        val call = client.newCall(authenticated(credential, "/rental-orders/" + orderId).get().build())
        executeRental(call, completed) { w -> RentalWire.order(credential, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body) }
        return call
    }

    fun cancelRentalOrder(credential: DeviceCredential, orderId: String, completed: (RentalResult<RentalOrderView>) -> Unit): Call {
        val call = client.newCall(authenticated(credential, "/rental-orders/" + orderId + "/cancel")
            .post(OneShotJson(ByteArray(0))).build())
        executeRental(call, completed) { w -> RentalWire.order(credential, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body) }
        return call
    }

    fun simulatePayment(credential: DeviceCredential, intentId: String, completed: (RentalResult<RentalOrderView>) -> Unit): Call {
        val call = client.newCall(authenticated(credential, "/payment-intents/" + intentId + "/simulate")
            .post(OneShotJson(ByteArray(0))).build())
        executeRental(call, completed) { w -> RentalWire.order(credential, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body) }
        return call
    }

    /** Called only from the single app-ops worker, never the UI thread.
     * All routes are closed over fixed paths and this credential's origin. */
    fun appOps(credential: DeviceCredential, route: AppOpsWire.Route,
               taskId: String? = null, payload: kotlinx.serialization.json.JsonObject? = null): AppOpsWire.Result {
        val path = when (route) {
            AppOpsWire.Route.CATALOG -> "/app-ops/catalog"
            AppOpsWire.Route.POLL -> "/app-ops/poll"
            AppOpsWire.Route.TASK, AppOpsWire.Route.AUTHORIZE, AppOpsWire.Route.RECEIPT -> {
                require(taskId != null && parseDeviceUuid(taskId) != null)
                "/app-ops/tasks/" + taskId + when(route) {
                    AppOpsWire.Route.AUTHORIZE -> "/authorize"
                    AppOpsWire.Route.RECEIPT -> "/receipts"
                    else -> ""
                }
            }
        }
        // APP-OPS-05 is a non-executing slice. A future executor must add the
        // explicit one-time permit consumption boundary before enabling authorize.
        require(route != AppOpsWire.Route.AUTHORIZE)
        val builder = authenticated(credential, path)
        val body = when(route) {
            AppOpsWire.Route.POLL -> OneShotJson(AppOpsWire.validatePoll(requireNotNull(payload)).toString().toByteArray(Charsets.UTF_8))
            AppOpsWire.Route.RECEIPT -> OneShotJson(AppOpsWire.validateReceipt(requireNotNull(payload)).toString().toByteArray(Charsets.UTF_8))
            else -> { require(payload == null); null }
        }
        return try {
            val request = if(body == null) builder.get().build() else builder.post(body).build()
            client.newCall(request).execute().use { r ->
                val v = readResponse(r)
                AppOpsWire.decode(credential, route, v.status, v.requestId, v.noStore, v.isJson,
                    v.retryAfter, v.body, taskId)
            }
        } catch (_: IOException) { AppOpsWire.Result.Network }
          catch (_: Exception) { AppOpsWire.Result.InvalidResponse }
        finally { body?.clear() }
    }

    fun close() {
        if (closed) return
        closed = true
        retire(client)
        cleanup.shutdown()
    }
}
