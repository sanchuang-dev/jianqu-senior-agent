package cn.sanchuang.jianqu.device

import android.Manifest
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest

/** No provisioning or privilege escalation: the platform decides whether this app is Owner. */
class AppOpsAdminReceiver : DeviceAdminReceiver()

internal data class AppOpsPackage(
    val name: String, val state: String, val version: Long? = null, val signer: String? = null,
    val firstInstall: Long = 0, val lastUpdate: Long = 0, val installer: String? = null,
    val protected: Boolean = true
) {
    fun observation() = AppOpsWire.validateObservation(buildJsonObject {
        put("packageName",name); put("state",state)
        put("versionCode",version?.let(::JsonPrimitive) ?: JsonNull)
        put("signerSha256",signer?.let(::JsonPrimitive) ?: JsonNull)
        put("observedAt",System.currentTimeMillis())
    })
    fun matches(versionCode: Long, digest: String) = state=="INSTALLED" && version==versionCode && signer==digest && !protected
}

/** Only point queries for assigned task packages; never enumerate or transmit a device inventory. */
internal object AppOpsPackageInspector {
    fun inspect(context: Context,name: String): AppOpsPackage {
        val pm=context.packageManager
        try {
            val p = pm.getPackageInfo(name,PackageManager.GET_SIGNING_CERTIFICATES)
            val app = p.applicationInfo ?: return AppOpsPackage(name,"UNKNOWN")
            val si = p.signingInfo ?: return AppOpsPackage(name,"UNKNOWN")
            val signature = si.apkContentsSigners.singleOrNull() ?: return AppOpsPackage(name,"UNKNOWN")
            if(p.longVersionCode<=0)
                return AppOpsPackage(name,"UNKNOWN")
            val digest = with(AppOpsApkBytes) { MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).toHex() }
            val source = try { pm.getInstallSourceInfo(name).installingPackageName } catch(_: Exception) { null }
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val homes = pm.queryIntentActivities(home,0).any { it.activityInfo.packageName==name }
            val protected = name==context.packageName || name=="cn.sanchuang.jianqu" ||
                name.startsWith("cn.sanchuang.jianqu.") || homes ||
                app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0
            return AppOpsPackage(name,"INSTALLED",p.longVersionCode,digest,p.firstInstallTime,p.lastUpdateTime,source,protected)
        } catch(_: PackageManager.NameNotFoundException) {
            // Absence is only conclusive with the declared package visibility permission.
            return AppOpsPackage(name,if(context.checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES)==PackageManager.PERMISSION_GRANTED) "ABSENT" else "UNKNOWN")
        } catch(_: Exception) { return AppOpsPackage(name,"UNKNOWN") }
    }

}

/** Platform installer boundary. */
internal class AppOpsNative(private val context: Context, private val scope: String) {
    private val pm = context.packageManager
    private val installer = pm.packageInstaller
    init { require(scope.matches(Regex("[a-f0-9]{64}"))) }
    fun owner() = context.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(context.packageName)==true
    fun inspect(name: String)=AppOpsPackageInspector.inspect(context,name)

    fun prepare(verified: AppOpsDownloadResult.Verified, current: () -> Boolean, persist: (Int)->Unit): Int {
        check(owner() && current())
        val t = verified.target
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(t.packageName); setSize(t.sizeBytes)
            if(Build.VERSION.SDK_INT>=31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            persist(id)
            installer.openSession(id).use { session ->
                verified.file.inputStream().use { input ->
                    session.openWrite("base.apk",0,t.sizeBytes).use { output ->
                        AppOpsApkBytes.copyVerified(input,output,t.sizeBytes,t.sha256,current)
                        session.fsync(output)
                    }
                }
            }
            return id
        } catch(e: Exception) {
            abandonUnsubmitted(id)
            throw e
        }
    }
    fun prepared(id: Int, packageName: String): Boolean = installer.getSessionInfo(id)?.let { !it.isSealed && it.appPackageName==packageName }==true

    fun abandonUnsubmitted(id: Int) {
        // Never abandon a session that may have been committed.
        val session = installer.getSessionInfo(id) ?: return
        if(!session.isSealed) installer.abandonSession(id)
    }


    private fun sender(task: JsonObject, session: Int?): PendingIntent {
        val taskId = AppOpsWire.taskId(task)
        val intent = Intent(context,AppOpsResultReceiver::class.java)
            .setAction("cn.sanchuang.jianqu.APP_OPS_RESULT")
            .setData(Uri.parse("jianqu-appops-result://$scope/$taskId"))
            .putExtra("expectedSession",session ?: -1)
        return PendingIntent.getBroadcast(context,0,intent,PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE)
    }

    /** Caller must already have persisted the session and submit intent.
     * The live permit is consumed immediately before the native side effect. */
    fun submit(task: JsonObject, session: Int?, permit: AppOpsPermit, current: () -> Boolean): Boolean {
        val id=AppOpsWire.taskId(task)
        val pending=sender(task,session)
        if(!permit.consume(id,AppOpsWire.seq(task),android.os.SystemClock::elapsedRealtime){ current() && owner() }) {
            pending.cancel()
            return false
        }
        if(task.getValue("action").jsonPrimitive.content=="UNINSTALL") {
            require(session==null)
            installer.uninstall(AppOpsWire.packageOf(task),pending.intentSender)
        } else {
            require(session!=null)
            installer.openSession(session).use { it.commit(pending.intentSender) }
        }
        return true
    }
}

/** A callback can only record evidence for the exact locally journaled task/session.
 * It only wakes the existing worker after evidence is durable; never starts confirmation UI,
 * consumes a permit or mutates the task journal. */
class AppOpsResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if(intent.action!="cn.sanchuang.jianqu.APP_OPS_RESULT") return
        val scope=intent.data?.host ?: return
        val taskId=intent.data?.pathSegments?.singleOrNull() ?: return
        if(!scope.matches(Regex("[a-f0-9]{64}")) || parseDeviceUuid(taskId)==null) return
        try {
            val r=AppOpsJournal(AtomicAppOpsStorage(context,scope),scope).load() ?: return
            if(AppOpsWire.taskId(r.task)!=taskId || !r.submitIntent) return
            val expected=r.sessionId ?: -1
            if(intent.getIntExtra("expectedSession",-2)!=expected) return
            if(expected>=0 && intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1)!=expected) return
            val pkg=intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
            if(pkg!=null && pkg!=AppOpsWire.packageOf(r.task)) return
            val status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,Int.MIN_VALUE)
            if(status!=PackageInstaller.STATUS_SUCCESS && status!=PackageInstaller.STATUS_PENDING_USER_ACTION &&
                status !in PackageInstaller.STATUS_FAILURE..PackageInstaller.STATUS_FAILURE_INCOMPATIBLE &&
                status!=PackageInstaller.STATUS_FAILURE_TIMEOUT) return
            val storage=AppOpsSystemEvidence(context,scope,taskId)
            // A later pending callback must never overwrite a final callback.
            val old=storage.read()
            if(old!=status && (old==null || old==PackageInstaller.STATUS_PENDING_USER_ACTION)) {
                storage.write(status)
                // Keep the receiver alive until WorkManager has persisted the wake-up.
                // The durable result remains available to periodic recovery if scheduling fails.
                val pending = goAsync()
                try {
                    val operation = AppOpsScheduler.enqueueCompletion(context,scope,taskId)
                    if(operation==null) pending.finish()
                    else operation.result.addListener({
                        try { operation.result.get() }
                        catch(e: Exception) { android.util.Log.w("JianquAppOps","Completion wake failed; recovery required: "+e.javaClass.simpleName) }
                        finally { pending.finish() }
                    }, java.util.concurrent.Executor { it.run() })
                } catch(e: Exception) { pending.finish(); throw e }
            }
        } catch(e: Exception) { android.util.Log.w("JianquAppOps","System result could not be recorded; recovery required: "+e.javaClass.simpleName) }
    }
}

internal class AppOpsSystemEvidence(context: Context, scope: String, taskId: String) {
    private val file=android.util.AtomicFile(File(context.noBackupFilesDir,"appops-result-$scope-$taskId"))
    init { require(scope.matches(Regex("[a-f0-9]{64}")) && parseDeviceUuid(taskId)!=null) }
    fun read(): Int? = synchronized(lock) { try { file.openRead().use { it.readBytes().toString(Charsets.UTF_8).toInt() } }
        catch(_: java.io.FileNotFoundException) { if(file.baseFile.exists()) error("Unreadable result") else null } }
    fun write(status: Int) = synchronized(lock) {
        val out=file.startWrite()
        try { out.write(status.toString().toByteArray());file.finishWrite(out) }
        catch(e: Exception) { file.failWrite(out);throw e }
    }
    fun clear()=synchronized(lock) { file.delete() }; companion object { private val lock=Any() }
}

/** Scoped per credential and app ID; timestamps and installer source prevent a
 * personal reinstall or unrelated update from inheriting managed provenance. */
internal class AppOpsManaged(context: Context, scope: String) {
    private val prefs=context.getSharedPreferences("appops-managed-$scope",Context.MODE_PRIVATE)
    private val own=context.packageName
    init { require(scope.matches(Regex("[a-f0-9]{64}"))) }
    private fun key(task: JsonObject)=task.getValue("appId").jsonPrimitive.content.also { require(parseDeviceUuid(it)!=null) }
    private fun fingerprint(p: AppOpsPackage)=listOf(p.name,p.version,p.signer,p.firstInstall,p.lastUpdate,p.installer).joinToString("|")
    fun matches(task: JsonObject,p: AppOpsPackage): Boolean =
        p.state=="INSTALLED" && !p.protected && p.installer==own && prefs.getString(key(task),null)==fingerprint(p)
    fun record(task: JsonObject,p: AppOpsPackage) {
        require(p.state=="INSTALLED" && !p.protected && p.installer==own && p.firstInstall>0 && p.lastUpdate>0)
        check(prefs.edit().putString(key(task),fingerprint(p)).commit())
    }
    fun remove(task: JsonObject) { check(prefs.edit().remove(key(task)).commit()) }
}
