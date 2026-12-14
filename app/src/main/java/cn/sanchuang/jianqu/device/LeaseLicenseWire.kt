package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.*

internal object LeaseLicenseWire {
    fun decode(credential: DeviceCredential, nonce: String, status: Int, requestId: String?,
               noStore: Boolean, isJson: Boolean, retryAfter: String?, body: String): AdmissionResult {
        if (status != 200) return AdmissionWire.decode(credential,status,requestId,noStore,isJson,retryAfter,body)
        fun invalid() = AdmissionResult.Failed(AdmissionFailure.RESPONSE)
        return try {
            val obj = Json.parseToJsonElement(body).jsonObject
            if (obj.keys != setOf("admission","nonce","license") || obj["nonce"] != JsonPrimitive(nonce)) return invalid()
            val admission = obj["admission"]?.jsonObject ?: return invalid()
            if (admission.keys != setOf("deviceId","environment","accessState","serverTime","leaseExpiresAt","revision")) return invalid()
            val snapshot = AdmissionWire.decode(credential,status,requestId,noStore,isJson,retryAfter,admission.toString()) as? AdmissionResult.Snapshot ?: return invalid()
            val value = obj["license"]
            val token = if (value == JsonNull) null else (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return invalid()
            if ((snapshot.state == RemoteLeaseState.ACTIVE) != (token != null)) return invalid()
            if (token != null && token.length !in 1..8192) return invalid()
            AdmissionResult.Snapshot(snapshot.state,snapshot.serverTime,snapshot.leaseExpiresAt,snapshot.revision,token,nonce)
        } catch (_: Exception) { invalid() }
    }
}
