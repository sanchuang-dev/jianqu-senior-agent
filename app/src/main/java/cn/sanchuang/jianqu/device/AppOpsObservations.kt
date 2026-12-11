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
            put("observations",JsonArray(names.distinct().take(100).map { AppOpsPackageInspector.inspect(context,it).observation() }))
        })
    }
}
