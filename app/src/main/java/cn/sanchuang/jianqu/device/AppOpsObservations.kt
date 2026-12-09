package cn.sanchuang.jianqu.device

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.json.*
import java.security.MessageDigest

internal object AppOpsObservations {
    fun poll(context: Context, names: List<String>): JsonObject {
        val pm = context.packageManager
        val own = pm.getPackageInfo(context.packageName,0)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = pm.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        return AppOpsWire.validatePoll(buildJsonObject {
            put("launcherVersionCode",own.longVersionCode)
            put("androidApi",Build.VERSION.SDK_INT)
            put("abis",JsonArray(Build.SUPPORTED_ABIS.distinct().take(16).map(::JsonPrimitive)))
            put("owner",dpm?.isDeviceOwnerApp(context.packageName) == true)
            put("home",resolved?.activityInfo?.packageName == context.packageName)
            put("observations",JsonArray(names.distinct().take(100).map { observation(pm,it) }))
        })
    }
    private fun observation(pm: PackageManager, name: String): JsonObject {
        var version: Long? = null
        var signer: String? = null
        try {
            val info = pm.getPackageInfo(name,PackageManager.GET_SIGNING_CERTIFICATES)
            val signature = info.signingInfo?.apkContentsSigners?.singleOrNull()
            if(signature != null && info.longVersionCode > 0) {
                signer = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                version = info.longVersionCode
            }
        } catch (_: PackageManager.NameNotFoundException) {
            // Android package visibility can hide installed packages. Do not infer ABSENT.
        } catch (_: SecurityException) { /* UNKNOWN */ }
        return buildJsonObject {
            put("packageName",name); put("state",if(version != null && signer != null) "INSTALLED" else "UNKNOWN")
            put("versionCode",version?.let(::JsonPrimitive) ?: JsonNull)
            put("signerSha256",signer?.let(::JsonPrimitive) ?: JsonNull)
            put("observedAt",System.currentTimeMillis())
        }
    }
}
