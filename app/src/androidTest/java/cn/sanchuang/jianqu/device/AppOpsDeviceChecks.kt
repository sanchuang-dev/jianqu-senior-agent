package cn.sanchuang.jianqu.device

import android.content.Context
import android.os.Process
import kotlinx.serialization.json.*
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Actual private AtomicFile and AndroidKeyStore across instrumentation processes. */
internal object AppOpsDeviceChecks {
    fun run(context: Context,binding: DeviceBinding,phase: String,runId: String,verify: (String,Boolean)->Unit) {
        val prefs = context.getSharedPreferences("appops_instrumentation_$runId",Context.MODE_PRIVATE)
        val store = KeystoreDeviceIdentity(context,binding)
        fun token() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        if(phase=="appOpsWrite") {
            verify("isolated identity starts empty",store.credential()==CredentialRead.Missing)
            val c=DeviceCredential.parse(binding,UUID.randomUUID().toString(),token())!!
            val installation=UUID.randomUUID().toString()
            verify("durable isolated identity",store.writeInstallationId(installation)&&store.writeCredential(c))
            val scope=appOpsScope(c,installation)
            val journal=AppOpsJournal(AtomicAppOpsStorage(context,scope),scope)
            verify("journal empty",journal.load()==null)
            val task=buildJsonObject {
                put("taskId",UUID.randomUUID().toString()); put("action","INSTALL"); put("appId",UUID.randomUUID().toString())
                put("packageName","com.example.appops"); put("versionId",UUID.randomUUID().toString())
                put("target",buildJsonObject {
                    put("versionCode",101); put("versionName","1.0.1"); put("sizeBytes",1024)
                    put("sha256","a".repeat(64)); put("signerSha256","b".repeat(64)); put("minSdk",30); put("abis",JsonArray(emptyList()))
                })
                put("expectedInstalledVersionCode",JsonNull); put("expectedSignerSha256",JsonNull)
                put("status","CLAIMED"); put("stopRequested",false); put("lastEventSeq",0); put("createdAt",100); put("updatedAt",200)
            }
            val receipt=AppOpsJournal.event(1,"FAILED","NETWORK")
            journal.accept(task)
            journal.stage(receipt)
            verify("durable pending event",journal.load()?.pendingReceipt==receipt)
            verify("private control evidence",prefs.edit().putInt("pid",Process.myPid()).putString("task",AppOpsWire.taskId(task))
                .putString("event",receipt.getValue("eventId").jsonPrimitive.content).commit())
            val body=AppOpsObservations.poll(context,listOf(context.packageName,"com.example.appops.nonexistent"))
            val observations=body.getValue("observations").jsonArray.map { it.jsonObject }
            verify("own package observed",observations[0]["state"]==JsonPrimitive("INSTALLED"))
            verify("visibility unknown is not absent",observations[1]["state"]==JsonPrimitive("UNKNOWN"))
            val client=DeviceHttpsClient(binding)
            try {
                val result=client.appOps(c,AppOpsWire.Route.CATALOG)
                verify("actual HTTPS failure closes safely",result !is AppOpsWire.Result.Success)
            } finally { client.close() }
        } else {
            verify("new process",prefs.getInt("pid",-1)!=Process.myPid())
            val c=(store.credential() as? CredentialRead.Present)?.credential ?: error("credential missing")
            val scope=appOpsScope(c,requireNotNull(store.installationId()))
            val storage=AtomicAppOpsStorage(context,scope)
            val journal=AppOpsJournal(storage,scope)
            val record=requireNotNull(journal.load())
            verify("task identity persisted",AppOpsWire.taskId(record.task)==prefs.getString("task",null))
            verify("event identity persisted",record.pendingReceipt?.get("eventId")?.jsonPrimitive?.content==prefs.getString("event",null))
            verify("no plaintext bearer in journal",storage.read()?.contains(c.token)==false)
            val next=DeviceCredential.parse(binding,c.deviceId.toString(),token())!!
            val nextScope=appOpsScope(next,requireNotNull(store.installationId()))
            verify("replacement credential cannot inherit journal",nextScope!=scope &&
                AppOpsJournal(AtomicAppOpsStorage(context,nextScope),nextScope).load()==null)
            verify("new credential durable",store.writeCredential(next))
            verify("old journal still isolated",AppOpsJournal(AtomicAppOpsStorage(context,nextScope),nextScope).load()==null)
            storage.clear()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("jianqu_device_"+binding.storageKey) }
            verify("cleanup isolated identity",context.deleteSharedPreferences("jianqu_device_"+binding.storageKey))
            context.deleteSharedPreferences("appops_instrumentation_$runId")
        }
    }
}
