package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AppOpsPermitTest {
    private val task = AppOpsWire.parseObject("""{"taskId":"00000000-0000-4000-8000-000000000001","action":"INSTALL","appId":"00000000-0000-4000-8000-000000000002","packageName":"com.example.appops","versionId":"00000000-0000-4000-8000-000000000003","target":{"versionCode":101,"versionName":"1.0.1","sizeBytes":8536,"sha256":"${"a".repeat(64)}","signerSha256":"${"b".repeat(64)}","minSdk":30,"abis":[]},"expectedInstalledVersionCode":null,"expectedSignerSha256":null,"status":"READY","stopRequested":false,"lastEventSeq":2,"createdAt":100,"updatedAt":200}""")
    private val request=AppOpsPermit.request(task)
    private val response=buildJsonObject {
        put("taskId",AppOpsWire.taskId(task));put("eventId",request.getValue("eventId"));put("serverTime",1000000);put("expiresAt",1060000)
    }
    private fun grant(received: Long=5000L) = AppOpsPermit.from(task,request,response,1000,received)
    @Test fun permitsOneMatchingSubmission() {
        val p=requireNotNull(grant())
        assertFalse(p.consume(AppOpsWire.taskId(task),3,{5000L}){true})
        val stopped=requireNotNull(grant())
        assertFalse(stopped.consume(AppOpsWire.taskId(task),2,{5000L}){false})
        assertFalse(stopped.consume(AppOpsWire.taskId(task),2,{5000L}){true})
        assertTrue(p.consume(AppOpsWire.taskId(task),2,{5000L}){true})
        assertFalse(p.consume(AppOpsWire.taskId(task),2,{5000L}){true})
    }
    @Test fun deadlineCountsRequestLatency() {
        assertNull(grant(61000))
        assertFalse(requireNotNull(grant()).consume(AppOpsWire.taskId(task),2,{61000L}){true})
    }
    @Test fun permitCannotExpireDuringFinalSafetyCheck() {
        var now=5000L
        assertFalse(requireNotNull(grant()).consume(AppOpsWire.taskId(task),2,{now}) { now=61000L;true })
    }
    @Test fun refusesStoppedOrWrongState() {
        for (wrong in listOf(JsonObject(task+("stopRequested" to JsonPrimitive(true))),JsonObject(task+("status" to JsonPrimitive("CLAIMED"))),JsonObject(task+("action" to JsonPrimitive("SELF_UPDATE"))))) {
            try { AppOpsPermit.request(wrong); fail("invalid permit request") }
            catch (_: IllegalArgumentException) {}
        }
    }
}
