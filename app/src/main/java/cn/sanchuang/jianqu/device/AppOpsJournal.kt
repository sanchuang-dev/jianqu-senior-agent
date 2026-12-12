package cn.sanchuang.jianqu.device

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileNotFoundException
import okio.source
import okio.buffer
import java.security.MessageDigest
import java.util.UUID

internal data class AppOpsRecord(
    val task: JsonObject,
    val pendingReceipt: JsonObject? = null,
    val sessionId: Int? = null,
    val submitIntent: Boolean = false,
    val downloadAttempts: Int = 0,
    val preparedComplete: Boolean = false,
    val submittedFromVersion: Long? = null
)
internal interface AppOpsStorage {
    fun read(): String?
    fun write(body: String)
    fun clear()
}
internal class AtomicAppOpsStorage(context: Context, scope: String): AppOpsStorage {
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir,"appops-$scope.json"))
    override fun read(): String? = synchronized(storageLock) { try {
        file.openRead().use { input ->
            val source = input.source().buffer()
            require(!source.request(65537L))
            val data = source.readByteArray()
            require(data.size <= 65536)
            data.toString(Charsets.UTF_8)
        }
    } catch (_: FileNotFoundException) { if(file.baseFile.exists()) error("Unreadable journal") else null } }
    override fun write(body: String) = synchronized(storageLock) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 65536)
        val out = file.startWrite()
        try { out.write(bytes); file.finishWrite(out) }
        catch(e: Exception) { file.failWrite(out); throw e }
    }
    override fun clear() = synchronized(storageLock) { file.delete() }; companion object { private val storageLock=Any() }
}

/** Includes credential generation, not just deviceId or installation ID. No bearer persisted. */
internal fun appOpsScope(c: DeviceCredential, installationId: String): String {
    require(parseDeviceUuid(installationId) != null)
    val source = listOf(c.binding.storageKey,c.deviceId.toString(),installationId,c.token).joinToString("\n")
    return MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Serialized by the single runner; durable before sending or accepting a new task. */
internal class AppOpsJournal(private val storage: AppOpsStorage, private val scope: String) {
    fun load(): AppOpsRecord? {
        val s = storage.read() ?: return null
        val o = AppOpsWire.parseObject(s)
        val required=setOf("scope","task","pendingReceipt","sessionId","submitIntent")
        require(o.keys.containsAll(required) && o.keys.all { it in required || it in setOf("downloadAttempts","preparedComplete","submittedFromVersion") })
        require(o["scope"] == JsonPrimitive(scope))
        val t = AppOpsWire.validateTask(o.getValue("task").jsonObject)
        val receipt = o["pendingReceipt"]?.takeUnless{it == JsonNull}?.jsonObject?.let(AppOpsWire::validateReceipt)
        val session = o["sessionId"]?.takeUnless{it == JsonNull}?.jsonPrimitive?.let {
            require(!it.isString); it.int.also { n -> require(n >= 0) }
        }
        val intent = o.getValue("submitIntent").jsonPrimitive.let { require(!it.isString); it.boolean }
        if(receipt != null) require(AppOpsWire.receiptSeq(receipt) == AppOpsWire.seq(t)+1)
        val attempts=o["downloadAttempts"]?.jsonPrimitive?.let { require(!it.isString);it.int } ?: 0
        require(attempts in 0..3)
        val prepared=o["preparedComplete"]?.jsonPrimitive?.let { require(!it.isString);it.boolean } ?: false
        val from=o["submittedFromVersion"]?.takeUnless{it==JsonNull}?.jsonPrimitive?.let { require(!it.isString);it.long.also { n -> require(n>0) } }
        require(!prepared || session!=null)
        require(from==null || intent && t.getValue("action").jsonPrimitive.content=="SELF_UPDATE" && session!=null)
        return AppOpsRecord(t,receipt,session,intent,attempts,prepared,from)
    }
    private fun save(r: AppOpsRecord) {
        storage.write(buildJsonObject {
            put("scope",scope); put("task",r.task); put("pendingReceipt",r.pendingReceipt ?: JsonNull)
            put("sessionId",r.sessionId?.let(::JsonPrimitive) ?: JsonNull); put("submitIntent",r.submitIntent); put("downloadAttempts",r.downloadAttempts)
            put("preparedComplete",r.preparedComplete);put("submittedFromVersion",r.submittedFromVersion?.let(::JsonPrimitive) ?: JsonNull)
        }.toString())
    }

    fun accept(task: JsonObject): AppOpsRecord {
        AppOpsWire.validateTask(task)
        val old = load()
        if(old != null) {
            require(AppOpsWire.taskId(old.task) == AppOpsWire.taskId(task))
            // Preserve pending receipt until the server acknowledges that exact event.
            require(AppOpsWire.seq(task) >= AppOpsWire.seq(old.task))
            require(old.pendingReceipt == null)
            require(listOf("action","appId","packageName","versionId","target","expectedInstalledVersionCode","expectedSignerSha256","createdAt").all { old.task[it] == task[it] })
            require(AppOpsWire.status(old.task) !in AppOpsWire.terminal || old.task == task)
        }
        return (old?.copy(task=task) ?: AppOpsRecord(task)).also(::save)
    }

    fun beginDownload(): AppOpsRecord {
        val r=requireNotNull(load())
        require(!r.submitIntent && r.pendingReceipt==null && r.downloadAttempts<3)
        return r.copy(downloadAttempts=r.downloadAttempts+1).also(::save)
    }
    fun prepareSession(id: Int): AppOpsRecord {
        val r=requireNotNull(load())
        require(id>=0 && r.sessionId==null && !r.submitIntent && r.pendingReceipt==null && AppOpsWire.status(r.task)=="READY")
        return r.copy(sessionId=id,preparedComplete=false).also(::save)
    }
    fun markPrepared() {
        val r=requireNotNull(load())
        require(r.sessionId!=null && !r.submitIntent && r.pendingReceipt==null && AppOpsWire.status(r.task)=="READY")
        save(r.copy(preparedComplete=true))
    }
    fun clearPreparedSession() {
        val r=requireNotNull(load())
        require(!r.submitIntent)
        save(r.copy(sessionId=null,preparedComplete=false))
    }
    fun markSubmitIntent(fromVersion: Long? = null): AppOpsRecord {
        val r=requireNotNull(load())
        require(!r.submitIntent && r.pendingReceipt==null && AppOpsWire.status(r.task)=="AUTHORIZED")
        require((r.task.getValue("action").jsonPrimitive.content=="UNINSTALL")== (r.sessionId==null))
        val self=r.task.getValue("action").jsonPrimitive.content=="SELF_UPDATE"
        require(if(self) r.preparedComplete && fromVersion!=null && fromVersion>0 && fromVersion<AppOpsApkTarget.from(r.task).versionCode else fromVersion==null)
        return r.copy(submitIntent=true,submittedFromVersion=fromVersion).also(::save)
    }

    /** Only the executor may provide real receipts. This method never fabricates a status. */
    fun stage(receipt: JsonObject): AppOpsRecord {
        val old = requireNotNull(load())
        require(old.pendingReceipt == null && AppOpsWire.status(old.task) !in AppOpsWire.terminal)
        val validated = AppOpsWire.validateReceipt(receipt)
        require(AppOpsWire.receiptSeq(validated) == AppOpsWire.seq(old.task)+1)
        return old.copy(pendingReceipt=validated).also(::save)
    }
    fun acknowledge(task: JsonObject): AppOpsRecord {
        val old = requireNotNull(load())
        val pending = requireNotNull(old.pendingReceipt)
        AppOpsWire.validateTask(task)
        require(AppOpsWire.taskId(task) == AppOpsWire.taskId(old.task))
        require(listOf("action","appId","packageName","versionId","target","expectedInstalledVersionCode","expectedSignerSha256","createdAt").all { old.task[it] == task[it] })
        require(AppOpsWire.seq(task) == AppOpsWire.receiptSeq(pending))
        return old.copy(task=task,pendingReceipt=null).also(::save)
    }
    /** A conclusively terminal server task may be retired; UNKNOWN is not terminal. */
    fun retire() {
        val old = load() ?: return
        require(AppOpsWire.status(old.task) in AppOpsWire.terminal && old.pendingReceipt == null)
        storage.clear()
    }
    companion object {
        fun event(seq: Long, status: String, reason: String?, observation: JsonObject? = null, sessionId: Int?=null, systemStatus: Int?=null, health: JsonObject?=null): JsonObject =
            AppOpsWire.validateReceipt(buildJsonObject {
                put("eventId",UUID.randomUUID().toString()); put("eventSeq",seq); put("status",status)
                put("observation",observation ?: JsonNull); put("sessionId",sessionId?.let(::JsonPrimitive) ?: JsonNull); put("systemStatus",systemStatus?.let(::JsonPrimitive) ?: JsonNull)
                put("reason",reason?.let(::JsonPrimitive) ?: JsonNull); put("health",health ?: JsonNull)
            })
    }
}
