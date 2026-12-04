package cn.sanchuang.jianqu.device

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** No default credential interceptor, cookie jar, redirect, or retry. Only the fixed device route. */
internal class DeviceHttpsClient(private val binding: DeviceBinding) {
    private val client = OkHttpClient.Builder()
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
                        val rb = r.body ?: return@use EnrollmentResult.Uncertain(EnrollmentFailure.RESPONSE)
                        val source = rb.source()
                        // A bounded decompressed body, including error bodies.
                        if (source.request(65537L)) return@use EnrollmentResult.Uncertain(EnrollmentFailure.RESPONSE)
                        val bytes = source.readByteArray()
                        val text = try {
                            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                        } finally { bytes.fill(0) }
                        val type = rb.contentType()
                        EnrollmentWire.decode(binding, r.code, r.headers.values("X-Request-Id").singleOrNull(),
                            r.cacheControl.noStore, type?.type == "application" && type.subtype == "json" &&
                                type.charset(Charsets.UTF_8) == Charsets.UTF_8,
                            r.headers.values("Retry-After").singleOrNull(), text)
                    }
                } catch (_: InterruptedIOException) { EnrollmentResult.Uncertain(EnrollmentFailure.TIMEOUT) }
                catch (_: Exception) { EnrollmentResult.Uncertain(EnrollmentFailure.RESPONSE) }
                completed(result)
            }
        })
        return call
    }

    fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
