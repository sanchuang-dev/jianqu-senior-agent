package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

class AppOpsWireTest {
    private val binding = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,
        "https://test.example.invalid", ""),RuntimeEnvironment.TEST)!!
    private val id = UUID.randomUUID().toString()
    private val requestId = UUID.randomUUID().toString()
    private fun credential() = DeviceCredential.parse(binding,id,Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }))!!
    private val c = credential()
    private val taskId = UUID.randomUUID().toString()
    private val appId = UUID.randomUUID().toString()
    private val versionId = UUID.randomUUID().toString()
    private val digest = "a".repeat(64)
    private fun task(status: String="CLAIMED", seq: Long=0, stop: Boolean=false) = AppOpsWire.parseObject(
        """{"taskId":"$taskId","action":"INSTALL","appId":"$appId","packageName":"com.example.test","versionId":"$versionId","target":{"versionCode":101,"versionName":"1.0.1","sizeBytes":1024,"sha256":"$digest","signerSha256":"$digest","minSdk":30,"abis":[]},"expectedInstalledVersionCode":null,"expectedSignerSha256":null,"status":"$status","stopRequested":$stop,"lastEventSeq":$seq,"createdAt":100,"updatedAt":200}""")
    private fun envelope(route: AppOpsWire.Route, t: JsonObject?=task()): JsonObject = buildJsonObject {
        put("deviceId",id); put("environment","TEST"); put("serverTime",200)
        when(route) {
            AppOpsWire.Route.CATALOG,AppOpsWire.Route.CLASSIFIED_CATALOG -> put("apps",JsonArray(emptyList()))
            AppOpsWire.Route.POLL -> { put("task",t ?: JsonNull); put("appOpsEnabled",true) }
            else -> put("task",t ?: JsonNull)
        }
    }
    private fun decode(route: AppOpsWire.Route, body: String, status: Int=200, noStore: Boolean=true, json: Boolean=true,
                       retry: String?=null, task: String?=taskId, event: String?=null) =
        AppOpsWire.decode(c,route,status,requestId,noStore,json,retry,body,task,event)

    @Test fun classifiedDirectoryAcceptsOnlyValidPlacementAndLegacyProjection() {
        val categoryId=UUID.randomUUID().toString()
        val row=AppOpsWire.parseObject("""{"appId":"$appId","packageName":"com.example.test","displayName":"Fixture","iconUrl":null,"description":"","category":"LIFE_BENEFITS","sortOrder":10,"versionId":"$versionId","versionCode":101}""")
        fun envelopeWith(vararg rows:JsonObject)=JsonObject(envelope(AppOpsWire.Route.CATALOG)+("apps" to JsonArray(rows.toList()))).toString()
        val category=AppOpsWire.parseObject("""{"categoryId":"$categoryId","name":"影音娱乐","column":"CONTENT_AV","sortOrder":20}""")
        val classified=JsonObject(row+("functionalCategory" to category))
        val ordinary=JsonObject(classified+("category" to JsonNull))
        val route=AppOpsWire.Route.CLASSIFIED_CATALOG
        assertTrue(decode(route,envelopeWith(row)) is AppOpsWire.Result.Success)
        assertTrue(decode(route,envelopeWith(classified)) is AppOpsWire.Result.Success)
        assertTrue(decode(route,envelopeWith(ordinary)) is AppOpsWire.Result.Success)
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.CATALOG,envelopeWith(classified)))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(route,envelopeWith(classified,classified)))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(route,envelopeWith(JsonObject(ordinary+("functionalCategory" to JsonNull)))))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(route,envelopeWith(ordinary).replace("CONTENT_AV","SETTINGS")))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(route,envelopeWith(ordinary).replace("TEST","PROD")))
    }

    @Test fun strictEnvelopeAndNestedTask() {
        val valid = envelope(AppOpsWire.Route.POLL).toString()
        assertTrue(decode(AppOpsWire.Route.POLL,valid) is AppOpsWire.Result.Success)
        assertTrue(decode(AppOpsWire.Route.POLL,envelope(AppOpsWire.Route.POLL,null).toString()) is AppOpsWire.Result.Success)
        for (body in listOf(valid.replace("\"TEST\"","\"PROD\""),valid.replace(id,UUID.randomUUID().toString()),
            valid.replace("\"versionCode\":101","\"versionCode\":\"101\""),valid.replace("\"versionCode\":101","\"versionCode\":2100000001"),
            valid.replace("\"lastEventSeq\":0","\"lastEventSeq\":9007199254740992"),valid.replace("\"CLAIMED\"","\"EXECUTING\""),
            valid.replace("\"stopRequested\":false","\"stopRequested\":\"false\""),valid.replace("\"target\":{","\"target\":{\"url\":\"https://evil.invalid\","),
            valid.replace("\"expectedSignerSha256\":null","\"expectedSignerSha256\":\"$digest\""),
            valid.replace("\"taskId\":","\"untrusted\":true,\"taskId\":"))) {
            assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.POLL,body))
        }
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.TASK,envelope(AppOpsWire.Route.TASK).toString(),task=UUID.randomUUID().toString()))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.POLL,valid,noStore=false))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.POLL,valid,json=false))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.POLL,valid,status=302))
    }

    @Test fun permitDecodeDoesNotAuthorizeTransport() {
        val event = UUID.randomUUID().toString()
        val body = """{"deviceId":"$id","environment":"TEST","serverTime":200,"taskId":"$taskId","eventId":"$event","expiresAt":60200}"""
        assertTrue(decode(AppOpsWire.Route.AUTHORIZE,body,event=event) is AppOpsWire.Result.Success)
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.AUTHORIZE,body.replace("60200","60201"),event=event))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.AUTHORIZE,body,event=UUID.randomUUID().toString()))
        val client = DeviceHttpsClient(binding)
        try {
            try { client.appOps(c,AppOpsWire.Route.AUTHORIZE,taskId); fail("05 may not authorize") }
            catch (_: IllegalArgumentException) {}
        } finally { client.close() }
    }

    @Test fun forbiddenIsNotIdentityRevocation() {
        fun error(code: String) = """{"error":{"code":"$code","message":"Rejected","requestId":"$requestId"}}"""
        assertEquals(AppOpsWire.Result.Rejected("forbidden"),decode(AppOpsWire.Route.POLL,error("forbidden"),403))
        assertEquals(AppOpsWire.Result.IdentityRejected(AdmissionRejection.REVOKED),decode(AppOpsWire.Route.POLL,error("device_credential_revoked"),403))
        assertEquals(AppOpsWire.Result.Rejected("rate_limited",120),decode(AppOpsWire.Route.POLL,error("rate_limited"),429,retry="120"))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.POLL,error("rate_limited"),429,retry="-1"))
    }
    private class MemoryStorage: AppOpsStorage {
        var value: String? = null
        override fun read() = value
        override fun write(body: String) { value=body }
        override fun clear() { value=null }
    }
    @Test fun journalDoesNotTransferTaskToRepairedCredential() {
        val installation = UUID.randomUUID().toString()
        val scope = appOpsScope(c,installation)
        assertNotEquals(scope,appOpsScope(credential(),installation))
        assertNotEquals(scope,appOpsScope(c,UUID.randomUUID().toString()))
        val store = MemoryStorage()
        val journal = AppOpsJournal(store,scope)
        journal.accept(task())
        val receipt = AppOpsJournal.event(1,"FAILED","NETWORK")
        journal.stage(receipt)
        val afterRestart = AppOpsJournal(store,scope)
        assertEquals(receipt,afterRestart.load()!!.pendingReceipt)
        assertFalse(store.value!!.contains(c.token))
        try { AppOpsJournal(store,appOpsScope(credential(),installation)).load(); fail("cross credential") }
        catch (_: IllegalArgumentException) {}
        try { afterRestart.accept(task()); fail("pending lost") } catch (_: IllegalArgumentException) {}
        try { afterRestart.acknowledge(task(seq=0)); fail("unacknowledged") } catch (_: IllegalArgumentException) {}
        val done = afterRestart.acknowledge(task("FAILED",1))
        assertNull(done.pendingReceipt)
        afterRestart.retire()
        assertNull(afterRestart.load())
    }

    @Test fun durableNativeSessionAndIntentNeverResetOnRefresh() {
        val store=MemoryStorage()
        val journal=AppOpsJournal(store,"scope")
        journal.accept(task("DOWNLOADING"))
        repeat(3) { journal.beginDownload() }
        assertThrows(IllegalArgumentException::class.java) { journal.beginDownload() }
        journal.accept(task("READY",2))
        journal.prepareSession(17)
        assertThrows(IllegalArgumentException::class.java) { journal.prepareSession(18) }
        journal.accept(task("AUTHORIZED",2))
        journal.markSubmitIntent()
        val restarted=AppOpsJournal(store,"scope")
        assertTrue(restarted.load()!!.submitIntent)
        assertEquals(17,restarted.load()!!.sessionId)
        assertEquals(3,restarted.load()!!.downloadAttempts)
        assertThrows(IllegalArgumentException::class.java) { restarted.clearPreparedSession() }
        assertThrows(IllegalArgumentException::class.java) { restarted.markSubmitIntent() }
        val event=AppOpsJournal.event(3,"SUBMITTED",null,sessionId=17)
        restarted.stage(event)
        assertEquals(event,AppOpsJournal(store,"scope").load()!!.pendingReceipt)
        restarted.acknowledge(task("SUBMITTED",3))
        assertEquals(17,restarted.load()!!.sessionId)
        assertTrue(restarted.load()!!.submitIntent)
    }

    @Test fun forcedPromptOnlyForSelfUpdateAndSnapshotCannotChange() {
        val source=task("READY",2)
        val target=source.getValue("target").jsonObject
        val forced=JsonObject(target+("forcePrompt" to JsonPrimitive(true)))
        val self=JsonObject(source+mapOf("action" to JsonPrimitive("SELF_UPDATE"),"packageName" to JsonPrimitive("cn.sanchuang.jianqu.test"),"target" to forced))
        assertEquals(self,AppOpsWire.validateTask(self))
        assertTrue(AppOpsApkTarget.from(self).selfUpdate)
        assertNotNull(AppOpsPermit.request(self))
        assertThrows(IllegalArgumentException::class.java) {
            AppOpsWire.validateTask(JsonObject(source+("target" to forced)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppOpsWire.validateTask(JsonObject(self+("target" to JsonObject(target+("forcePrompt" to JsonPrimitive(false))))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppOpsPermit.request(JsonObject(self+("status" to JsonPrimitive("AWAITING_USER"))))
        }
        val store=MemoryStorage()
        val journal=AppOpsJournal(store,"scope")
        journal.accept(self)
        journal.prepareSession(73)
        assertFalse(journal.load()!!.preparedComplete)
        journal.markPrepared()
        val restarted=AppOpsJournal(store,"scope")
        assertTrue(restarted.load()!!.preparedComplete)
        assertThrows(IllegalArgumentException::class.java) {
            restarted.accept(JsonObject(self+("target" to target)))
        }
        restarted.accept(JsonObject(self+("status" to JsonPrimitive("AUTHORIZED"))))
        assertThrows(IllegalArgumentException::class.java) { restarted.markSubmitIntent() }
        assertThrows(IllegalArgumentException::class.java) { restarted.markSubmitIntent(101) }
        restarted.markSubmitIntent(100)
        val persisted=AppOpsJournal(store,"scope").load()!!
        assertTrue(persisted.submitIntent)
        assertEquals(100L,persisted.submittedFromVersion)
        assertEquals(73,persisted.sessionId)
        val health=buildJsonObject {
            put("launcherVersionCode",101);put("owner",true);put("home",true);put("credentialUsable",true);put("recoveredTaskId",taskId)
        }
        val event=AppOpsJournal.event(3,"SUCCEEDED",null,health=health)
        assertEquals(health,event["health"])
    }

    @Test fun runnerReplaysOriginalEventAndIgnoresLateIdentityChange() {
        val store = MemoryStorage()
        val journal = AppOpsJournal(store,"scope")
        journal.accept(task())
        val receipt = AppOpsJournal.event(1,"FAILED","NETWORK")
        journal.stage(receipt)
        val calls = mutableListOf<AppOpsWire.Route>()
        var current = true
        var failNetwork = true
        fun runner() = AppOpsRunner(AppOpsJournal(store,"scope"),{ current },{ route,_,body ->
            calls.add(route)
            if(route==AppOpsWire.Route.RECEIPT) {
                assertEquals(receipt,body)
                if(failNetwork) AppOpsWire.Result.Network
                else AppOpsWire.Result.Success(envelope(route,task("FAILED",1)))
            } else if(route==AppOpsWire.Route.CATALOG) AppOpsWire.Result.Success(envelope(route))
            else AppOpsWire.Result.Success(envelope(route,null))
        },{ buildJsonObject {} })
        assertSame(AppOpsWire.Result.Network,runner().run())
        assertEquals(receipt,journal.load()!!.pendingReceipt)
        failNetwork=false
        assertTrue(runner().run() is AppOpsWire.Result.Success)
        assertNull(journal.load())
        assertEquals(listOf(AppOpsWire.Route.RECEIPT,AppOpsWire.Route.RECEIPT,AppOpsWire.Route.CATALOG,AppOpsWire.Route.POLL),calls)
        val late = AppOpsRunner(journal,{current},{ route,_,_ ->
            current=false
            AppOpsWire.Result.Success(envelope(route))
        },{ error("must not poll") })
        assertEquals(AppOpsWire.Result.Rejected("identity_changed"),late.run())
        assertNull(journal.load())
    }

    private fun manifest(key: String, name: String): JsonObject {
        val row = buildJsonObject {
            put("appId",appId); put("versionId",versionId); put("packageName",name)
        }
        val data = buildJsonObject { put("distributionId",key); put("items",JsonArray(listOf(row))) }
        return JsonObject(envelope(AppOpsWire.Route.DISTRIBUTION).minus("task") + ("distribution" to data))
    }

    @Test fun distributionValidatesScopeAndItems() {
        val route = AppOpsWire.Route.DISTRIBUTION
        val body = manifest(taskId,"com.example.one").toString()
        assertTrue(decode(route,body) is AppOpsWire.Result.Success)
        for (invalid in listOf(body.replace(id,requestId),body.replace(taskId,"bad"),
            body.replace("com.example.one","bad/name"),body.replace("TEST","PROD"),
            body.replace("versionId","extra"))) {
            assertSame(AppOpsWire.Result.InvalidResponse,decode(route,invalid))
        }
        assertEquals(AppOpsWire.Result.Rejected("distribution_unsupported"),decode(route,"",404))
        assertSame(AppOpsWire.Result.InvalidResponse,decode(AppOpsWire.Route.POLL,"",404))
    }

    @Test fun replacedDistributionRefreshesBeforeClaimAndTerminalFailureContinues() {
        val journal = AppOpsJournal(MemoryStorage(),"scope")
        val seen = mutableListOf<List<String>>()
        val polls = mutableListOf<String?>()
        var wakes = 0
        val runner = AppOpsRunner(journal,{true},{route,key,_ ->
            when(route) {
                AppOpsWire.Route.CATALOG -> AppOpsWire.Result.Success(envelope(route))
                AppOpsWire.Route.DISTRIBUTION -> AppOpsWire.Result.Success(
                    if(polls.isEmpty()) manifest(id,"com.example.old") else manifest(requestId,"com.example.test"))
                AppOpsWire.Route.POLL -> {
                    polls.add(key)
                    if(key == id) AppOpsWire.Result.Rejected("conflict")
                    else AppOpsWire.Result.Success(envelope(route))
                }
                else -> error("unexpected request")
            }
        },{ seen.add(it); buildJsonObject {} },execute={
            journal.stage(AppOpsJournal.event(1,"FAILED","NETWORK"))
            journal.acknowledge(task("FAILED",1))
            null
        },continueQueue={ wakes++ })
        assertTrue(runner.run() is AppOpsWire.Result.Success)
        assertEquals(listOf(id,requestId),polls)
        assertEquals(listOf(listOf("com.example.old"),listOf("com.example.test")),seen)
        assertEquals(1,wakes)
        assertNull(journal.load())
        assertEquals(AppOpsWire.Result.Rejected("stale_callback"),runner.run(taskId))
        assertEquals(1,wakes)
    }

    @Test fun legacyServerStillPollsButTransportFailureNeverClaims() {
        var polls = 0
        var result: AppOpsWire.Result = AppOpsWire.Result.Network
        val runner = AppOpsRunner(AppOpsJournal(MemoryStorage(),"scope"),{true},{route,key,_ ->
            when(route) {
                AppOpsWire.Route.CATALOG -> AppOpsWire.Result.Success(envelope(route))
                AppOpsWire.Route.DISTRIBUTION -> result
                AppOpsWire.Route.POLL -> {
                    assertNull(key); polls++
                    AppOpsWire.Result.Success(envelope(route,null))
                }
                else -> error("unexpected request")
            }
        },{ buildJsonObject {} },execute={error("no task")})
        assertSame(result,runner.run())
        assertEquals(0,polls)
        result = AppOpsWire.Result.Rejected("distribution_unsupported")
        assertTrue(runner.run() is AppOpsWire.Result.Success)
        assertEquals(1,polls)
    }

    @Test fun callbackWakeReplaysSubmissionReceiptAndReconcilesWithoutPolling() {
        val store=MemoryStorage()
        val journal=AppOpsJournal(store,"scope")
        journal.accept(task("READY",2))
        journal.prepareSession(17)
        journal.accept(task("AUTHORIZED",2))
        journal.markSubmitIntent()
        val event=AppOpsJournal.event(3,"SUBMITTED",null,sessionId=17)
        journal.stage(event)
        val calls=mutableListOf<AppOpsWire.Route>()
        var executions=0
        var current=true
        var failNetwork=true
        fun runner()=AppOpsRunner(journal,{current},{route,id,body ->
            calls.add(route)
            assertEquals(AppOpsWire.Route.RECEIPT,route)
            assertEquals(taskId,id)
            assertEquals(event,body)
            if(failNetwork) AppOpsWire.Result.Network
            else AppOpsWire.Result.Success(envelope(route,task("SUBMITTED",3)))
        },{error("completion must not poll")},execute={
            assertTrue(journal.load()!!.submitIntent)
            assertNull(journal.load()!!.pendingReceipt)
            assertEquals("SUBMITTED",AppOpsWire.status(journal.load()!!.task))
            executions++
            null
        })
        assertEquals(AppOpsWire.Result.Rejected("stale_callback"),runner().run(UUID.randomUUID().toString()))
        assertTrue(calls.isEmpty())
        assertSame(AppOpsWire.Result.Network,runner().run(taskId))
        assertEquals(0,executions)
        assertEquals(event,journal.load()!!.pendingReceipt)
        failNetwork=false
        assertTrue(runner().run(taskId) is AppOpsWire.Result.Success)
        assertEquals(1,executions)
        assertEquals(listOf(AppOpsWire.Route.RECEIPT,AppOpsWire.Route.RECEIPT),calls)
        current=false
        assertEquals(AppOpsWire.Result.Rejected("identity_changed"),runner().run(taskId))
        assertEquals(1,executions)
    }

    @Test fun lateCompletionOfTerminalTaskRetiresWithoutClaimingAnother() {
        val journal=AppOpsJournal(MemoryStorage(),"scope")
        journal.accept(task("SUCCEEDED",5))
        var retired=0
        val calls=mutableListOf<AppOpsWire.Route>()
        val runner=AppOpsRunner(journal,{true},{route,id,_ ->
            assertEquals(AppOpsWire.Route.TASK,route)
            assertEquals(taskId,id)
            calls.add(route)
            AppOpsWire.Result.Success(envelope(route,task("SUCCEEDED",5)))
        },{error("completion must not poll")},execute={error("terminal must not execute")},retire={
            assertEquals(taskId,AppOpsWire.taskId(it.task))
            retired++
        })
        assertTrue(runner.run(taskId) is AppOpsWire.Result.Success)
        assertEquals(1,retired)
        assertNull(journal.load())
        assertEquals(AppOpsWire.Result.Rejected("stale_callback"),runner.run(taskId))
        assertEquals(listOf(AppOpsWire.Route.TASK),calls)
    }
}
