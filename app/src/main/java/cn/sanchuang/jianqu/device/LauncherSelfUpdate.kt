package cn.sanchuang.jianqu.device

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import cn.sanchuang.jianqu.BuildConfig
import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.BuildIdentity
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import kotlinx.serialization.json.*

/** Explicit self-update exception to the third-party protected package rules.
 * Uses the running APK's compiled version, not just PackageManager (which may
 * already expose the new version to a dying old process). */
internal object LauncherSelfUpdate {
    fun isFormalTarget(context: Context, credential: DeviceCredential, task: JsonObject): Boolean {
        val name=AppOpsWire.packageOf(task)
        val identity=BuildEnvironment.policy.identity
        return task["action"]==JsonPrimitive("SELF_UPDATE") && name==context.packageName &&
            when(identity) {
                BuildIdentity.PROD -> name=="cn.sanchuang.jianqu" && credential.binding.environment==RuntimeEnvironment.PROD
                BuildIdentity.TEST -> name=="cn.sanchuang.jianqu.test" && credential.binding.environment==RuntimeEnvironment.TEST
                else -> false
            }
    }

    private fun isHome(context: Context): Boolean {
        val home=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName==context.packageName
    }

    private fun decision(context: Context, credential: DeviceCredential, task: JsonObject): LauncherUpgradePolicy.Decision {
        val target=AppOpsApkTarget.from(task)
        val own=context.packageManager.getPackageInfo(context.packageName,0)
        if(own.longVersionCode!=BuildConfig.VERSION_CODE.toLong() || own.versionName!=BuildConfig.VERSION_NAME)
            return LauncherUpgradePolicy.Decision.REJECT_VERSION
        return LauncherUpgradePolicy.decide(BuildConfig.VERSION_NAME,own.longVersionCode,target.versionName,target.versionCode,
            credential.binding.environment==RuntimeEnvironment.TEST,task["target"]?.jsonObject?.get("forcePrompt")==JsonPrimitive(true))
    }

    fun matches(context: Context, credential: DeviceCredential, task: JsonObject, p: AppOpsPackage): Boolean {
        if(!isFormalTarget(context,credential,task)) return false
        val t=AppOpsApkTarget.from(task)
        return p.state=="INSTALLED" && p.name==context.packageName && p.version==t.versionCode && p.signer==t.signerSha256 &&
            BuildConfig.VERSION_CODE.toLong()==t.versionCode && BuildConfig.VERSION_NAME==t.versionName
    }

    fun preflight(context: Context, credential: DeviceCredential, task: JsonObject, p: AppOpsPackage, owner: Boolean): String? {
        if(!isFormalTarget(context,credential,task)) return "NOT_MANAGED"
        if(!owner || !isHome(context)) return "PERMISSION_REQUIRED"
        if(p.state!="INSTALLED") return "STATE_UNKNOWN"
        val t=AppOpsApkTarget.from(task)
        if(p.signer!=t.signerSha256) return "SIGNATURE_MISMATCH"
        // A self-update must perform a newer replacement; pre-existing target is not recovery.
        if(matches(context,credential,task,p)) return "VERSION_CONFLICT"
        if(p.version!=BuildConfig.VERSION_CODE.toLong() || decision(context,credential,task)==LauncherUpgradePolicy.Decision.REJECT_VERSION)
            return "VERSION_CONFLICT"
        return null
    }

    fun readyToSubmit(context: Context, scope: String, credential: DeviceCredential, task: JsonObject, showPrompt: Boolean): Boolean {
        if(!isFormalTarget(context,credential,task) || !isHome(context)) return false
        val target=AppOpsApkTarget.from(task)
        val mode=decision(context,credential,task)
        if(mode==LauncherUpgradePolicy.Decision.REJECT_VERSION) return false
        return LauncherUpgradeGate.allow(scope,target,mode,showPrompt)
    }

    /** Actual running new build + durable previous build + exact installed identity.
     * If the system callback was lost, require the actual self installer source. */
    fun recovered(context: Context, credential: DeviceCredential, r: AppOpsRecord, p: AppOpsPackage, result: Int?): Boolean {
        val from=r.submittedFromVersion ?: return false
        val target=AppOpsApkTarget.from(r.task)
        return r.submitIntent && r.sessionId!=null &&
            LauncherUpgradePolicy.runningReplacement(from,BuildConfig.VERSION_CODE.toLong(),p.version,target.versionCode) &&
            matches(context,credential,r.task,p) &&
            (result==android.content.pm.PackageInstaller.STATUS_SUCCESS || result==null && p.installer==context.packageName)
    }

    /** Called only after the runner's fresh authenticated poll/query and current-scope check.
     * The receipt itself uses that same credential; the server validates it again. */
    fun health(context: Context, credential: DeviceCredential, task: JsonObject, p: AppOpsPackage): JsonObject? {
        if(!matches(context,credential,task,p) || !isHome(context) ||
            context.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(context.packageName)!=true) return null
        return buildJsonObject {
            put("launcherVersionCode",BuildConfig.VERSION_CODE.toLong())
            put("owner",true);put("home",true);put("credentialUsable",true)
            put("recoveredTaskId",AppOpsWire.taskId(task))
        }
    }
}

/** No network or installation here. Wake the existing scoped WorkManager after
 * Android replaces the package; HOME and persisted periodic work are fallback. */
class LauncherReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if(intent.action!=Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            AppOpsScheduler.enableFormal(context)?.let { AppOpsScheduler.enqueue(context,it) }
        } catch(e: Exception) {
            android.util.Log.w("JianquAppOps","Replacement wake unavailable: "+e.javaClass.simpleName)
        }
    }
}
