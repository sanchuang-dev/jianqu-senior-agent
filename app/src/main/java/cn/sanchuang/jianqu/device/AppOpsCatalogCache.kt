package cn.sanchuang.jianqu.device

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.*

/** A projection of the existing authenticated APP-OPS catalog cycle, never an
 * independent network client or installer. Cache is keyed by credential generation. */
internal object AppOpsCatalogCache {
    data class Snapshot(val body:JsonObject?,val lastSuccess:Long?,val refreshFailed:Boolean)
    fun preferences(context:Context):SharedPreferences =
        context.applicationContext.getSharedPreferences("app_ops_catalog_projection",Context.MODE_PRIVATE)
    fun record(context:Context,scope:String,result:AppOpsWire.Result) {
        val p=preferences(context)
        if(result is AppOpsWire.Result.Success) {
            p.edit().putString("scope",scope).putString("body",result.body.toString())
                .putLong("receivedAt",System.currentTimeMillis()).putBoolean("failed",false).apply()
        } else if(p.getString("scope",null)==scope) {
            p.edit().putBoolean("failed",true).apply()
        } else {
            p.edit().clear().putString("scope",scope).putBoolean("failed",true).apply()
        }
    }
    fun clear(context:Context,scope:String) {
        val p=preferences(context)
        if(p.getString("scope",null)==scope)p.edit().clear().apply()
    }
    fun read(context:Context,scope:String,credential:DeviceCredential):Snapshot? {
        val p=preferences(context).all
        if(p["scope"]!=scope)return null
        val body=(p["body"] as? String)?.let { runCatching { AppOpsWire.validateCatalog(credential,AppOpsWire.parseObject(it)) }.getOrNull() }
        return Snapshot(body,(p["receivedAt"] as? Long)?.takeIf{body!=null},p["failed"]==true||p["body"]!=null&&body==null)
    }
}
