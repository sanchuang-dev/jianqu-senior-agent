package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Never persisted: a permit authorizes one in-process submission only. */
internal class AppOpsPermit private constructor(
    private val taskId: String,
    private val seq: Long,
    private val deadline: Long
) {
    private val used = AtomicBoolean(false)
    fun consume(id: String, expectedSeq: Long, now: () -> Long, current: () -> Boolean): Boolean {
        if (id != taskId || expectedSeq != seq || !used.compareAndSet(false,true)) return false
        return now() < deadline && current() && now() < deadline
    }

    companion object {
        fun request(task: JsonObject): JsonObject {
            AppOpsWire.validateTask(task)
            require(AppOpsWire.status(task) in setOf("READY","AWAITING_USER"))
            require(!task.getValue("stopRequested").jsonPrimitive.boolean)
            require(task.getValue("action").jsonPrimitive.content != "SELF_UPDATE" || AppOpsWire.status(task)=="READY")
            return buildJsonObject {
                put("eventId",UUID.randomUUID().toString())
                put("expectedEventSeq",AppOpsWire.seq(task))
            }
        }
        /** Response already validated by the wire adapter. Count from request start,
         * never trust the wall clock or extend the permit after response latency. */
        fun from(task: JsonObject, request: JsonObject, response: JsonObject, started: Long, received: Long): AppOpsPermit? {
            val id = AppOpsWire.taskId(task)
            val seq = AppOpsWire.seq(task)
            require(response.getValue("taskId").jsonPrimitive.content == id)
            require(response.getValue("eventId") == request.getValue("eventId"))
            require(request.getValue("expectedEventSeq").jsonPrimitive.long == seq)
            val window = response.getValue("expiresAt").jsonPrimitive.long - response.getValue("serverTime").jsonPrimitive.long
            require(window in 1..60000 && started >= 0 && received >= started)
            val deadline = Math.addExact(started,window)
            if(received >= deadline) return null
            return AppOpsPermit(id,seq,deadline)
        }
    }
}

internal sealed interface AppOpsAuthorization {
    data class Granted(val permit: AppOpsPermit): AppOpsAuthorization
    data class Rejected(val result: AppOpsWire.Result): AppOpsAuthorization
}
