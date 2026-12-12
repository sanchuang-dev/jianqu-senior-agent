package cn.sanchuang.jianqu.device

import android.content.Context
import android.content.pm.PackageInstaller
import kotlinx.serialization.json.*

/** Runs inside the existing WorkManager lock. Server state is refreshed before each
 * cycle; a lost authorization response or interrupted submission is never replayed. */
internal class AppOpsExecutor(
    context: Context, private val scope: String, private val journal: AppOpsJournal,
    private val client: DeviceHttpsClient, private val credential: DeviceCredential,
    private val current: () -> Boolean
) {
    private val native = AppOpsNative(context,scope)
    private val managed = AppOpsManaged(context,scope)
    private val appContext = context.applicationContext
    private class Interrupted(val result: AppOpsWire.Result): RuntimeException()
    private fun checkCurrent() {
        if(!current()) throw Interrupted(AppOpsWire.Result.Rejected("identity_changed"))
    }
    private fun call(route: AppOpsWire.Route, task: JsonObject, payload: JsonObject?=null): JsonObject {
        checkCurrent()
        val result = client.appOps(credential,route,AppOpsWire.taskId(task),payload)
        checkCurrent()
        if(result !is AppOpsWire.Result.Success) throw Interrupted(result)
        return requireNotNull(AppOpsWire.task(result.body))
    }
    private fun receipt(status: String, reason: String?=null, observed: AppOpsPackage?=null,
                        systemStatus: Int?=null, includeSession: Boolean=true, health: JsonObject?=null): AppOpsRecord {
        checkCurrent()
        val r=requireNotNull(journal.load())
        val event=AppOpsJournal.event(AppOpsWire.seq(r.task)+1,status,reason,observed?.observation(),
            if(includeSession) r.sessionId else null,systemStatus,health)
        journal.stage(event)
        return journal.acknowledge(call(AppOpsWire.Route.RECEIPT,r.task,event))
    }
    private fun fail(reason: String, observation: AppOpsPackage?=null) =
        receipt("FAILED",reason,observation,includeSession=false)
    private fun observation(task: JsonObject)=native.inspect(AppOpsWire.packageOf(task))
    private fun action(task: JsonObject)=task.getValue("action").jsonPrimitive.content
    private fun stopped(task: JsonObject)=task.getValue("stopRequested").jsonPrimitive.boolean
    private fun expected(task: JsonObject, p: AppOpsPackage, systemSuccess: Boolean = false): Boolean =
        if(action(task)=="UNINSTALL") p.state=="ABSENT"
        else if(action(task)=="SELF_UPDATE") LauncherSelfUpdate.matches(appContext,credential,task,p)
        else AppOpsApkTarget.from(task).let { p.state=="INSTALLED" && !p.protected && p.version==it.versionCode && p.signer!=null && (systemSuccess || p.signer==it.signerSha256) }

    /** Reject unknown or protected packages and invalid task transitions before a permit. */
    private fun preflight(task: JsonObject,p: AppOpsPackage): String? {
        val name=AppOpsWire.packageOf(task)
        if(action(task)=="SELF_UPDATE") return LauncherSelfUpdate.preflight(appContext,credential,task,p,native.owner())
        if(name==appContext.packageName || name=="cn.sanchuang.jianqu" ||
            name.startsWith("cn.sanchuang.jianqu.")) return "NOT_MANAGED"
        if(p.state=="UNKNOWN") return "STATE_UNKNOWN"
        if(p.state=="INSTALLED" && p.protected) return "NOT_MANAGED"
        if(action(task)=="UNINSTALL") {
            if(!managed.matches(task,p) || !p.matches(task.getValue("expectedInstalledVersionCode").jsonPrimitive.long,
                    task.getValue("expectedSignerSha256").jsonPrimitive.content)) return "NOT_MANAGED"
            return null
        }
        val target=AppOpsApkTarget.from(task)
        if(action(task)=="INSTALL" && p.state=="INSTALLED" && !expected(task,p)) return "VERSION_CONFLICT"
        if(action(task)=="UPDATE" && (p.state!="INSTALLED" || (p.version!!>=target.versionCode && !expected(task,p)))) return "VERSION_CONFLICT"
        // Updating an unrelated personal installation must not turn it into a managed app.
        if(action(task)=="UPDATE" && !expected(task,p) && !managed.matches(task,p)) return "NOT_MANAGED"
        return null
    }

    fun advance(): AppOpsWire.Result? {
        return try { advanceOne(); null }
        catch(e: Interrupted) { e.result }
        catch(e: AppOpsApkRejected) { AppOpsWire.Result.Rejected(e.reason) }
        catch(e: Exception) {
            android.util.Log.w("JianquAppOps","Task execution interrupted; reconcile on next cycle: "+e.javaClass.simpleName)
            AppOpsWire.Result.InvalidResponse
        }
    }
    private fun advanceOne() {
        checkCurrent()
        var r=journal.load() ?: return
        if(r.pendingReceipt!=null) return
        var task=r.task
        val status=AppOpsWire.status(task)
        if(status in AppOpsWire.terminal) return
        if(status in setOf("AUTHORIZED","SUBMITTED","AWAITING_USER","VERIFYING","UNKNOWN") || r.submitIntent) {
            reconcile(r)
            return
        }
        if(status !in setOf("CLAIMED","DOWNLOADING","READY")) return
        if(stopped(task)) { discardPrepared(r); receipt("CANCELLED","STOP_REQUESTED",includeSession=false);return }
        var observed=observation(task)
        preflight(task,observed)?.let { discardPrepared(r);fail(it,observed);return }
        val noChange=action(task)!="UNINSTALL" && expected(task,observed)
        if(noChange && status=="DOWNLOADING") {
            // A package change during download is not attributed to this task.
            fail("VERSION_CONFLICT",observed);return
        }
        if(!noChange && !native.owner()) { discardPrepared(r);fail("PERMISSION_REQUIRED",observed);return }
        val self=action(task)=="SELF_UPDATE"
        val reusable=self && !noChange && status=="READY" && r.preparedComplete &&
            r.sessionId?.let { native.prepared(it,AppOpsWire.packageOf(task)) }==true
        if(!reusable) discardPrepared(r)
        if(noChange || action(task)=="UNINSTALL") {
            if(status!="READY") r=receipt("READY",observed=observed,includeSession=false)
            task=r.task
            if(noChange) {
                val health=if(self) LauncherSelfUpdate.health(appContext,credential,task,observed) else null
                if(self && health==null) { fail("STATE_UNKNOWN",observed);return }
                receipt("SUCCEEDED","NO_CHANGE",observed,includeSession=false,health=health);return
            }
        } else if(!reusable) {
            if(status=="CLAIMED") r=receipt("DOWNLOADING",includeSession=false)
            task=r.task
            if(journal.load()!!.downloadAttempts>=3) { fail("NETWORK",observed);return }
            journal.beginDownload()
            when(val download=client.downloadAppOpsApk(credential,appContext,scope,task,current)) {
                is AppOpsDownloadResult.WireFailure -> throw Interrupted(download.result)
                is AppOpsDownloadResult.Rejected -> {
                    if(download.reason=="NETWORK") throw Interrupted(AppOpsWire.Result.Network)
                    checkCurrent();fail(download.reason,observed);return
                }
                is AppOpsDownloadResult.Verified -> {
                    try {
                        checkCurrent()
                        task=journal.accept(call(AppOpsWire.Route.TASK,task)).task
                        if(AppOpsWire.status(task) in AppOpsWire.terminal) return
                        observed=observation(task)
                        if(stopped(task)) { receipt("CANCELLED","STOP_REQUESTED",includeSession=false);return }
                        preflight(task,observed)?.let { fail(it,observed);return }
                        if(expected(task,observed)) { fail("VERSION_CONFLICT",observed);return }
                        if(AppOpsWire.status(task)!="READY") r=receipt("READY",observed=observed,includeSession=false)
                        else r=requireNotNull(journal.load())
                        task=r.task
                        try {
                            native.prepare(download,current){ id -> journal.prepareSession(id) }
                            if(self) journal.markPrepared()
                        }
                        catch(e: Exception) {
                            checkCurrent()
                            discardPrepared(requireNotNull(journal.load()))
                            fail(if(e is AppOpsApkRejected) e.reason else if(e is SecurityException) "PERMISSION_REQUIRED" else "SYSTEM_FAILURE",observed)
                            return
                        }
                    } finally { download.file.delete() }
                }
            }
        }
        r=requireNotNull(journal.load())
        task=r.task
        checkCurrent()
        task=journal.accept(call(AppOpsWire.Route.TASK,task)).task
        if(AppOpsWire.status(task) in AppOpsWire.terminal) { discardPrepared(requireNotNull(journal.load()));return }
        if(stopped(task)) { discardPrepared(requireNotNull(journal.load()));receipt("CANCELLED","STOP_REQUESTED",includeSession=false);return }
        observed=observation(task)
        preflight(task,observed)?.let { discardPrepared(requireNotNull(journal.load()));fail(it,observed);return }
        if(!native.owner()) { discardPrepared(requireNotNull(journal.load()));fail("PERMISSION_REQUIRED",observed);return }
        if(action(task)!="UNINSTALL" && expected(task,observed)) { discardPrepared(requireNotNull(journal.load()));fail("VERSION_CONFLICT",observed);return }
        if(self && !LauncherSelfUpdate.readyToSubmit(appContext,scope,credential,task,true)) return
        val before=observed
        // Permit response is only usable by this invocation. No retry of authorization on uncertainty.
        val granted=client.authorizeAppOps(credential,task,current)
        if(granted is AppOpsAuthorization.Rejected) throw Interrupted(granted.result)
        val permit=(granted as AppOpsAuthorization.Granted).permit
        checkCurrent()
        val authorized=journal.accept(call(AppOpsWire.Route.TASK,task)).task
        if(AppOpsWire.status(authorized)!="AUTHORIZED" || stopped(authorized)) return
        if(observation(authorized) != before || self && !LauncherSelfUpdate.readyToSubmit(appContext,scope,credential,authorized,false)) {
            // Observation identity changed after permit; no submission.
            discardPrepared(requireNotNull(journal.load()))
            receipt("CANCELLED","STOP_REQUESTED",includeSession=false);return
        }
        val ready=journal.markSubmitIntent(if(self) before.version else null)
        if(!native.submit(authorized,ready.sessionId,permit){ current() && observation(authorized)==before && preflight(authorized,before)==null &&
                (!self || LauncherSelfUpdate.readyToSubmit(appContext,scope,credential,authorized,false)) }) {
            // Intent is already durable: no second attempt even if permit expired locally.
            receipt("UNKNOWN","STATE_UNKNOWN");return
        }
        receipt("SUBMITTED")
    }
    fun retire(r: AppOpsRecord) {
        checkCurrent()
        discardPrepared(r)
        LauncherUpgradeGate.retire(scope,AppOpsWire.taskId(r.task))
        AppOpsSystemEvidence(appContext,scope,AppOpsWire.taskId(r.task)).clear()
    }

    private fun discardPrepared(r: AppOpsRecord) {
        if(r.submitIntent) return
        r.sessionId?.let(native::abandonUnsubmitted)
        if(r.sessionId!=null) journal.clearPreparedSession()
    }
    /** The old process can report submission, never healthy target completion.
     * Lost callbacks may be recovered only from the actual new build and scoped
     * submitted session, or remain UNKNOWN without submitting a second session. */
    private fun reconcileSelf(r: AppOpsRecord,p: AppOpsPackage,result: Int?) {
        val task=r.task
        val state=AppOpsWire.status(task)
        val recovered=LauncherSelfUpdate.recovered(appContext,credential,r,p,result)
        if(state=="AUTHORIZED") {
            if(result!=null || recovered) receipt("SUBMITTED")
            else receipt("UNKNOWN","STATE_UNKNOWN")
            return
        }
        if(result==PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if(state=="SUBMITTED" && r.sessionId!=null) receipt("AWAITING_USER")
            else if(state=="AWAITING_USER") receipt("UNKNOWN","PERMISSION_REQUIRED")
            return
        }
        if(result!=null && result!=PackageInstaller.STATUS_SUCCESS) {
            receipt("FAILED",when(result) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> "USER_CANCELLED"
                PackageInstaller.STATUS_FAILURE_INVALID -> "INVALID_APK"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "INSUFFICIENT_STORAGE"
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "INCOMPATIBLE"
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "PERMISSION_REQUIRED"
                else -> "SYSTEM_FAILURE"
            },p,result)
            return
        }
        if(!recovered) {
            if(state!="UNKNOWN") receipt("UNKNOWN","STATE_UNKNOWN",p)
            return
        }
        if(state=="AWAITING_USER") { receipt("SUBMITTED");return }
        if(state in setOf("SUBMITTED","UNKNOWN")) { receipt("VERIFYING",observed=p,systemStatus=result);return }
        if(state!="VERIFYING") return
        val health=LauncherSelfUpdate.health(appContext,credential,task,p)
        if(health==null) { receipt("UNKNOWN","STATE_UNKNOWN",p);return }
        receipt("SUCCEEDED",observed=p,systemStatus=result,health=health)
    }

    private fun reconcile(r: AppOpsRecord) {
        val task=r.task
        val state=AppOpsWire.status(task)
        val result=AppOpsSystemEvidence(appContext,scope,AppOpsWire.taskId(task)).read()
        val p=observation(task)
        if(!r.submitIntent) {
            discardPrepared(r)
            if(state=="AUTHORIZED") receipt("CANCELLED","STOP_REQUESTED",includeSession=false)
            return
        }
        if(action(task)=="SELF_UPDATE") { reconcileSelf(r,p,result);return }
        if(state=="AUTHORIZED") {
            // A callback or existing sealed session is evidence; otherwise outcome is uncertain.
            if(result!=null) receipt("SUBMITTED")
            else receipt("UNKNOWN","STATE_UNKNOWN")
            return
        }
        if(result==PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if(state=="SUBMITTED" && r.sessionId!=null) receipt("AWAITING_USER")
            // Unexpected OEM confirmation is deliberately not launched by a background worker.
            else if(state=="AWAITING_USER") receipt("UNKNOWN","PERMISSION_REQUIRED")
            return
        }
        if(result==null) {
            if(state in setOf("SUBMITTED","AWAITING_USER","VERIFYING")) receipt("UNKNOWN","STATE_UNKNOWN")
            return
        }
        if(result!=PackageInstaller.STATUS_SUCCESS) {
            receipt("FAILED",when(result) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> "USER_CANCELLED"
                PackageInstaller.STATUS_FAILURE_INVALID -> "INVALID_APK"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "INSUFFICIENT_STORAGE"
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "INCOMPATIBLE"
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "PERMISSION_REQUIRED"
                else -> "SYSTEM_FAILURE"
            },
                p,result)
            return
        }
        if(state=="UNKNOWN" && !expected(task,p,systemSuccess=true)) return
        if(state in setOf("SUBMITTED","UNKNOWN")) { receipt("VERIFYING");return }
        if(state=="AWAITING_USER") { receipt("SUBMITTED");return }
        if(state!="VERIFYING") return
        if(!expected(task,p,systemSuccess=true)) { receipt("UNKNOWN","STATE_UNKNOWN",p);return }
        if(action(task)=="UNINSTALL") managed.remove(task)
        else {
            if(p.installer!=appContext.packageName) { receipt("UNKNOWN","STATE_UNKNOWN",p);return }
            managed.record(task,p)
        }
        receipt("SUCCEEDED",observed=p,systemStatus=PackageInstaller.STATUS_SUCCESS)
    }
}
