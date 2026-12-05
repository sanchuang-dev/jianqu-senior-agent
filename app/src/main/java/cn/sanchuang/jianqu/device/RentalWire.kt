package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.admission.RentalLeaseView
import cn.sanchuang.jianqu.admission.RentalOrderView
import cn.sanchuang.jianqu.admission.RentalPaymentView
import cn.sanchuang.jianqu.admission.RentalPlanView
import kotlinx.serialization.json.*

internal enum class RentalFailure { INPUT, ENVIRONMENT, AUTH, LIMITED, NETWORK, TIMEOUT, TLS, RESPONSE, SERVER, NOT_FOUND, CONFLICT, UNAVAILABLE }
internal sealed interface RentalResult<out T> {
    class Success<T>(val value: T) : RentalResult<T>
    class Failure(val reason: RentalFailure, val retrySeconds: Long = 0) : RentalResult<Nothing>
}

internal object RentalWire {
    private val json = Json { isLenient = false }
    private const val MAX_SAFE_INTEGER = 9007199254740991L
    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.integer(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content
        ?.takeIf { it.matches(Regex("0|[1-9][0-9]*")) }?.toLongOrNull()?.takeIf { it in 0..MAX_SAFE_INTEGER }
    private fun JsonObject.boolean(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun invalid() = RentalResult.Failure(RentalFailure.RESPONSE)
    private fun envelope(status: Int, requestId: String?, noStore: Boolean, isJson: Boolean, retryAfter: String?, body: String): JsonObject? {
        if (!noStore || !isJson || requestId == null || parseDeviceUuid(requestId) == null) return null
        return try { json.parseToJsonElement(body) as? JsonObject } catch (_: IllegalArgumentException) { null }
    }

    fun plans(credential: DeviceCredential, status: Int, requestId: String?, noStore: Boolean, isJson: Boolean,
              retryAfter: String?, body: String): RentalResult<List<RentalPlanView>> {
        if (status in 500..599) return RentalResult.Failure(RentalFailure.SERVER)
        val obj = envelope(status, requestId, noStore, isJson, retryAfter, body) ?: return invalid()
        if (status != 200) return failure(status, obj, requestId, retryAfter)
        val array = obj["plans"] as? JsonArray ?: return invalid()
        val plans = array.map { element -> (element as? JsonObject ?: return invalid()).plan(credential) ?: return invalid() }
        return RentalResult.Success(plans)
    }

    private fun JsonObject.plan(credential: DeviceCredential): RentalPlanView? {
        val id = parseDeviceUuid(string("planId") ?: return null) ?: return null
        if (string("currency") != "CNY") return null
        val term = integer("termMonths")?.takeIf { it in 1..24 }?.toInt() ?: return null
        val amount = integer("amountCents")?.takeIf { it > 0 } ?: return null
        val code = string("code") ?: return null
        val name = string("name") ?: return null
        val testOnly = boolean("testOnly") ?: return null
        return RentalPlanView(id.toString(), code, name, term, amount, testOnly)
    }

    fun order(credential: DeviceCredential, status: Int, requestId: String?, noStore: Boolean, isJson: Boolean,
              retryAfter: String?, body: String): RentalResult<RentalOrderView> {
        if (status in 500..599) return RentalResult.Failure(RentalFailure.SERVER)
        val obj = envelope(status, requestId, noStore, isJson, retryAfter, body) ?: return invalid()
        if (status !in 200..299) return failure(status, obj, requestId, retryAfter)
        return obj.order(credential)?.let { RentalResult.Success(it) } ?: invalid()
    }

    private fun JsonObject.order(credential: DeviceCredential): RentalOrderView? {
        val orderId = parseDeviceUuid(string("orderId") ?: return null) ?: return null
        if (parseDeviceUuid(string("deviceId") ?: return null) != credential.deviceId) return null
        if (string("currency") != "CNY") return null
        val orderState = string("orderState")?.takeIf { it in setOf("open", "cancelled", "closed") } ?: return null
        val paymentState = string("paymentState")?.takeIf { it in setOf("pending", "paid") } ?: return null
        val fulfillmentState = string("fulfillmentState")?.takeIf { it in setOf("pending", "fulfilled", "failed") } ?: return null
        val term = integer("termMonths")?.takeIf { it in 1..24 }?.toInt() ?: return null
        val amount = integer("amountCents")?.takeIf { it > 0 } ?: return null
        val expires = integer("expiresAt") ?: return null
        val assetCode = string("deviceAssetCode") ?: return null
        val displayName = string("deviceDisplayName") ?: return null
        val planName = string("planName") ?: return null
        val lease = when (val value = get("lease")) {
            null, JsonNull -> null
            is JsonObject -> {
                val starts = value.integer("startsAt") ?: return null
                val ends = value.integer("endsAt")?.takeIf { it > starts } ?: return null
                RentalLeaseView(starts, ends)
            }
            else -> return null
        }
        val payment = when (val value = get("payment")) {
            null, JsonNull -> null
            is JsonObject -> {
                val channel = value.string("channel") ?: return null
                val simulated = value.boolean("simulated") ?: return null
                val intent = parseDeviceUuid(value.string("intentId") ?: return null) ?: return null
                val state = value.string("state")?.takeIf { it in setOf("pending", "succeeded", "cancelled") } ?: return null
                val paymentExpires = value.integer("expiresAt") ?: return null
                if (paymentExpires != expires) return null
                when (channel) {
                    "simulated_test" -> {
                        if (!simulated || credential.binding.environment != cn.sanchuang.jianqu.environment.RuntimeEnvironment.TEST || value["codeUrl"] != JsonNull) return null
                        RentalPaymentView(intent.toString(), true, state, paymentExpires)
                    }
                    "wechat_native" -> {
                        if (simulated) return null
                        val provider = value.string("providerState")?.takeIf { it in setOf("prepared", "uncertain", "payable", "closed", "paid") } ?: return null
                        if ((state == "succeeded") != (provider == "paid") || (state == "cancelled") != (provider == "closed")) return null
                        val code = if (value["codeUrl"] == JsonNull) null else value.string("codeUrl")?.takeIf { isNativePaymentCode(it) } ?: return null
                        if (code != null && (provider != "payable" || state != "pending" || orderState != "open" || paymentState != "pending" || fulfillmentState != "pending")) return null
                        RentalPaymentView(intent.toString(), false, state, paymentExpires, code, provider)
                    }
                    else -> return null
                }
            }
            else -> return null
        }
        return RentalOrderView(orderId.toString(), orderState, paymentState, fulfillmentState, planName, term, amount,
            expires, assetCode, displayName, payment, lease)
    }

    private fun failure(status: Int, obj: JsonObject, requestId: String?, retryAfter: String?): RentalResult.Failure {
        val error = obj["error"] as? JsonObject ?: return invalid() as RentalResult.Failure
        if (error.string("requestId") != requestId || error.string("message").isNullOrBlank()) return invalid() as RentalResult.Failure
        return when (status to error.string("code")) {
            400 to "invalid_input" -> RentalResult.Failure(RentalFailure.INPUT)
            401 to "device_credential_invalid", 403 to "device_credential_revoked", 403 to "device_disabled" -> RentalResult.Failure(RentalFailure.AUTH)
            409 to "environment_mismatch" -> RentalResult.Failure(RentalFailure.ENVIRONMENT)
            429 to "rate_limited" -> {
                val seconds = retryAfter?.takeIf { it.matches(Regex("[0-9]+")) }?.toLongOrNull()
                    ?.takeIf { it in 0..(Long.MAX_VALUE / 2000) } ?: return invalid() as RentalResult.Failure
                RentalResult.Failure(RentalFailure.LIMITED, seconds)
            }
            404 to "payment_channel_disabled", 404 to "not_found" -> RentalResult.Failure(RentalFailure.NOT_FOUND)
            409 to "plan_unavailable", 409 to "order_not_payable", 409 to "payment_mismatch",
            409 to "conflict", 409 to "payment_already_settled" -> RentalResult.Failure(RentalFailure.CONFLICT)
            else -> invalid() as RentalResult.Failure
        }
    }
}
