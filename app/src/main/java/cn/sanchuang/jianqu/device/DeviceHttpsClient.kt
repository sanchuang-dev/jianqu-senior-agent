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

    internal fun leaseLicenseRequest(credential: DeviceCredential, nonce: String): Request {
        require(parseDeviceUuid(nonce)?.version() == 4)
        return authenticated(credential,"/lease-license").header("X-Jianqu-License-Nonce",nonce).get().build()
    }

    fun leaseLicense(credential: DeviceCredential, nonce: String, completed: (AdmissionResult) -> Unit): Call {
        val call = client.newCall(leaseLicenseRequest(credential,nonce))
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
                        LeaseLicenseWire.decode(credential, nonce, w.status, w.requestId, w.noStore, w.isJson, w.retryAfter, w.body)
                    }
                } catch (_: InterruptedIOException) { AdmissionResult.Failed(AdmissionFailure.TIMEOUT) }
                catch (_: Exception) { AdmissionResult.Failed(AdmissionFailure.RESPONSE) }
                completed(result)
            }
        })
        return call
    }


    fun leaseLicenseBlocking(credential: DeviceCredential, nonce: String): AdmissionResult = try {
        client.newCall(leaseLicenseRequest(credential,nonce)).execute().use { r ->
            val w = readResponse(r)
            LeaseLicenseWire.decode(credential,nonce,w.status,w.requestId,w.noStore,w.isJson,w.retryAfter,w.body)
        }
    } catch (_: SSLException) { AdmissionResult.Failed(AdmissionFailure.TLS) }
      catch (_: InterruptedIOException) { AdmissionResult.Failed(AdmissionFailure.TIMEOUT) }
      catch (_: Exception) { AdmissionResult.Failed(AdmissionFailure.NETWORK) }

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
        require(route != AppOpsWire.Route.AUTHORIZE)
        return performAppOps(credential,route,taskId,payload)
    }

    private fun performAppOps(credential: DeviceCredential, route: AppOpsWire.Route,
                              taskId: String?, payload: kotlinx.serialization.json.JsonObject?): AppOpsWire.Result {
        val path = when (route) {
            AppOpsWire.Route.CATALOG -> "/app-ops/catalog"
            AppOpsWire.Route.CLASSIFIED_CATALOG -> "/app-ops/catalog?view=classified"
            AppOpsWire.Route.DISTRIBUTION -> "/app-ops/distribution"
            AppOpsWire.Route.POLL -> if (taskId == null) "/app-ops/poll" else {
                require(parseDeviceUuid(taskId) != null)
                "/app-ops/poll?distributionId=$taskId"
            }
            AppOpsWire.Route.TASK, AppOpsWire.Route.AUTHORIZE, AppOpsWire.Route.RECEIPT -> {
                require(taskId != null && parseDeviceUuid(taskId) != null)
                "/app-ops/tasks/" + taskId + when(route) {
                    AppOpsWire.Route.AUTHORIZE -> "/authorize"
                    AppOpsWire.Route.RECEIPT -> "/receipts"
                    else -> ""
                }
            }
        }

        val builder = authenticated(credential, path)
        val body = when(route) {
            AppOpsWire.Route.POLL -> OneShotJson(AppOpsWire.validatePoll(requireNotNull(payload)).toString().toByteArray(Charsets.UTF_8))
            AppOpsWire.Route.RECEIPT -> OneShotJson(AppOpsWire.validateReceipt(requireNotNull(payload)).toString().toByteArray(Charsets.UTF_8))
            AppOpsWire.Route.AUTHORIZE -> OneShotJson(requireNotNull(payload).toString().toByteArray(Charsets.UTF_8))
            else -> { require(payload == null); null }
        }
        return try {
            val request = if(body == null) builder.get().build() else builder.post(body).build()
            client.newCall(request).execute().use { r ->
                val v = readResponse(r)
                AppOpsWire.decode(credential, route, v.status, v.requestId, v.noStore, v.isJson,
                    v.retryAfter, v.body, taskId, if(route == AppOpsWire.Route.AUTHORIZE) payload?.get("eventId")?.toString()?.trim('"') else null)
            }
        } catch (_: IOException) { AppOpsWire.Result.Network }
          catch (_: Exception) { AppOpsWire.Result.InvalidResponse }
        finally { body?.clear() }
    }

    /** Dedicated executor boundary; generic polling cannot acquire a permit. */
    fun authorizeAppOps(credential: DeviceCredential, task: kotlinx.serialization.json.JsonObject,
                        current: () -> Boolean): AppOpsAuthorization {
        val payload = AppOpsPermit.request(task)
        if(!current()) return AppOpsAuthorization.Rejected(AppOpsWire.Result.Rejected("identity_changed"))
        val started = android.os.SystemClock.elapsedRealtime()
        val result = performAppOps(credential,AppOpsWire.Route.AUTHORIZE,AppOpsWire.taskId(task),payload)
        if(!current()) return AppOpsAuthorization.Rejected(AppOpsWire.Result.Rejected("identity_changed"))
        if(result !is AppOpsWire.Result.Success) return AppOpsAuthorization.Rejected(result)
        val permit = AppOpsPermit.from(task,payload,result.body,started,android.os.SystemClock.elapsedRealtime())
            ?: return AppOpsAuthorization.Rejected(AppOpsWire.Result.Rejected("permit_expired"))
        return AppOpsAuthorization.Granted(permit)
    }

    /** Download only the current, already validated task's approved APK.
     * Caller owns the private verified file after success; all failed paths delete it. */
    fun downloadAppOpsApk(credential: DeviceCredential, context: android.content.Context, scope: String,
                          task: kotlinx.serialization.json.JsonObject, current: () -> Boolean): AppOpsDownloadResult {
        val target = AppOpsApkTarget.from(task)
        require(credential.binding == binding)
        require(AppOpsWire.status(task) in setOf("CLAIMED","DOWNLOADING","READY"))
        if ((target.packageName == context.packageName) != target.selfUpdate ||
            target.selfUpdate && !LauncherSelfUpdate.isFormalTarget(context,credential,task)) return AppOpsDownloadResult.Rejected("INVALID_APK")
        if (!current()) return AppOpsDownloadResult.Rejected("STOP_REQUESTED")
        var file: java.io.File? = null
        var verified = false

        return try {
            file = AppOpsApkFiles(context,scope).temporary(target)
            val downloadClient = client.newBuilder().callTimeout(15,TimeUnit.MINUTES).build()
            val request = authenticated(credential,"/app-ops/tasks/"+target.taskId+"/apk")
                .header("Accept","application/vnd.android.package-archive")
                .header("Accept-Encoding","identity").get().build()
            downloadClient.newCall(request).execute().use { response ->
                if (response.code != 200) {
                    val w = readResponse(response)
                    return AppOpsDownloadResult.WireFailure(AppOpsWire.decode(credential,AppOpsWire.Route.TASK,
                        w.status,w.requestId,w.noStore,w.isJson,w.retryAfter,w.body,target.taskId))
                }
                val body = response.body ?: throw AppOpsApkRejected("INVALID_APK")
                if (!response.cacheControl.noStore ||
                    response.headers.values("Content-Length").singleOrNull()?.toLongOrNull() != target.sizeBytes ||
                    body.contentLength() != target.sizeBytes ||
                    body.contentType()?.toString() != "application/vnd.android.package-archive" ||
                    response.header("Content-Encoding")?.let { !it.equals("identity",true) } == true)
                    throw AppOpsApkRejected("INVALID_APK")
                val out = try { java.io.FileOutputStream(file) }
                    catch (_: IOException) { throw AppOpsApkRejected("SYSTEM_FAILURE") }
                out.use {
                    val sink = object : java.io.OutputStream() {
                        override fun write(b: Int) {
                            try { out.write(b) } catch (_: IOException) { throw AppOpsApkRejected("SYSTEM_FAILURE") }
                        }
                        override fun write(b: ByteArray, offset: Int, length: Int) {
                            try { out.write(b,offset,length) } catch (_: IOException) { throw AppOpsApkRejected("SYSTEM_FAILURE") }
                        }
                    }
                    AppOpsApkBytes.copyVerified(body.byteStream(),sink,target.sizeBytes,target.sha256,current)
                    try { out.fd.sync() } catch (_: IOException) { throw AppOpsApkRejected("SYSTEM_FAILURE") }
                }
            }
            AppOpsArchive.verify(context,file,target)
            if (!current()) throw AppOpsApkRejected("STOP_REQUESTED")
            verified = true
            AppOpsDownloadResult.Verified(file,target)
        } catch (e: AppOpsApkRejected) {
            AppOpsDownloadResult.Rejected(e.reason)
        } catch (_: IOException) {
            // I/O errors are not proof of an invalid signature or a successful download.
            AppOpsDownloadResult.Rejected("NETWORK")
        } catch (_: Exception) {
            AppOpsDownloadResult.Rejected("INVALID_APK")
        } finally {
            if (!verified) file?.delete()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        retire(client)
        cleanup.shutdown()
    }
}
