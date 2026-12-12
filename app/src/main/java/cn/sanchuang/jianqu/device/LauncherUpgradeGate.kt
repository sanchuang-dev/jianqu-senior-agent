package cn.sanchuang.jianqu.device

import android.app.Activity
import android.app.Dialog
import android.app.KeyguardManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import cn.sanchuang.jianqu.JianquColors
import cn.sanchuang.jianqu.JianquDrawables
import cn.sanchuang.jianqu.JianquTypography
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Main-thread presentation/safety gate, not an executor or task queue.
 * Only an idle visible Launcher may initiate a self upgrade. Confirmation is
 * scoped to the exact task/target and is intentionally lost on process death. */
internal object LauncherUpgradeGate {
    private const val IDLE_MS=30_000L
    private const val CONFIRM_MS=120_000L
    private val main=Handler(Looper.getMainLooper())
    private data class Host(val activity: Activity,val safe: ()->Boolean)
    private data class Key(val scope: String,val taskId: String,val version: Long,val hash: String)
    private var host: Host?=null
    private var lastTouch=0L
    private var prompt: Dialog?=null
    private var promptKey: Key?=null
    private var confirmed: Key?=null
    private var confirmedAt=0L

    fun attach(activity: Activity, safe: ()->Boolean) {
        detachHost()
        host=Host(activity,safe)
        lastTouch=SystemClock.elapsedRealtime()
    }

    fun detach(activity: Activity) {
        if(host?.activity===activity) detachHost()
    }

    private fun detachHost() {
        prompt?.dismiss();prompt=null;promptKey=null;confirmed=null;host=null
    }

    fun interacted(activity: Activity) {
        if(host?.activity===activity) {
            lastTouch=SystemClock.elapsedRealtime()
            confirmed=null
        }
    }

    fun retire(scope: String, taskId: String? = null) {
        main.post {
            if(promptKey?.let { it.scope==scope && (taskId==null || it.taskId==taskId) }==true) {
                prompt?.dismiss();prompt=null;promptKey=null
            }
            if(confirmed?.let { it.scope==scope && (taskId==null || it.taskId==taskId) }==true) confirmed=null
        }
    }

    private fun safe(h: Host): Boolean {
        val a=h.activity
        return !a.isFinishing && !a.isDestroyed && a.hasWindowFocus() && h.safe() &&
            a.getSystemService(PowerManager::class.java)?.isInteractive==true &&
            a.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked==false &&
            a.getSystemService(AudioManager::class.java)?.mode==AudioManager.MODE_NORMAL
    }

    fun allow(scope: String,target: AppOpsApkTarget,mode: LauncherUpgradePolicy.Decision,showPrompt: Boolean): Boolean {
        val key=Key(scope,target.taskId,target.versionCode,target.sha256)
        val check=FutureTask<Boolean> {
            val h=host ?: return@FutureTask false
            if(!safe(h)) return@FutureTask false
            val now=SystemClock.elapsedRealtime()
            val idle=prompt==null && now-lastTouch>=IDLE_MS
            val approved=confirmed==key && now-confirmedAt in 0..CONFIRM_MS
            if(LauncherUpgradePolicy.maySubmit(mode,true,idle,approved)) true
            else {
                if(mode==LauncherUpgradePolicy.Decision.REQUIRED_PROMPT && !approved) {
                    confirmed=null
                    if(showPrompt && idle) present(h,key,target.versionName)
                }
                false
            }
        }
        if(Looper.myLooper()==Looper.getMainLooper()) check.run() else main.post(check)
        return try { check.get(3,TimeUnit.SECONDS) } catch(_: Exception) { check.cancel(false);false }
    }

    private fun present(h: Host,key: Key,versionName: String) {
        val a=h.activity
        val colors=JianquColors(a)
        fun dp(n:Int)=(a.resources.displayMetrics.density*n+0.5f).toInt()
        val dialog=Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root=LinearLayout(a).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
            setPadding(dp(32),dp(24),dp(32),dp(24));setBackgroundColor(colors.background)
        }
        fun label(value:String,size:Float,color:Int,bold:Boolean=false)=
            JianquTypography.text(a,value,size,color,bold).apply { gravity=Gravity.CENTER }
        fun add(view:TextView,top:Int,height:Int=ViewGroup.LayoutParams.WRAP_CONTENT) {
            root.addView(view,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,height).apply { topMargin=dp(top) })
        }
        add(label("闺蜜机版本更新",JianquTypography.pageTitleSp,colors.ink,true),0)
        add(label("新版本 "+versionName,JianquTypography.headingSmallSp,colors.accentStrong),16)
        add(label("新版本已准备好。升级时桌面将短暂退出，完成后自动恢复。",JianquTypography.bodyLargeSp,colors.ink),20)
        fun close() { dialog.dismiss();prompt=null;promptKey=null }
        add(label("开始升级",JianquTypography.headingSmallSp,colors.onAccent,true).apply {
            background=JianquDrawables.touch(a,colors.accentStrong,16)
            isClickable=true;isFocusable=true
            setOnClickListener {
                if(host===h && promptKey==key && h.safe() &&
                    a.getSystemService(AudioManager::class.java)?.mode==AudioManager.MODE_NORMAL) {
                    confirmed=key;confirmedAt=SystemClock.elapsedRealtime()
                    close()
                    try { AppOpsScheduler.enqueue(a.applicationContext,key.scope) }
                    catch(e: Exception) { android.util.Log.w("JianquAppOps","Upgrade wake unavailable: "+e.javaClass.simpleName) }
                } else close()
            }
        },32,dp(64))
        add(label("返回桌面，稍后继续",JianquTypography.bodyLargeSp,colors.ink).apply {
            background=JianquDrawables.touch(a,colors.surface,16,colors.border)
            isClickable=true;isFocusable=true
            setOnClickListener { confirmed=null;lastTouch=SystemClock.elapsedRealtime();close() }
        },12,dp(56))
        dialog.setCancelable(false)
        dialog.setContentView(ScrollView(a).apply {
            isFillViewport=true;setBackgroundColor(colors.background)
            addView(root,ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        prompt=dialog;promptKey=key
        try {
            dialog.show()
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        } catch(e: Exception) { prompt=null;promptKey=null;dialog.dismiss();throw e }
    }
}
