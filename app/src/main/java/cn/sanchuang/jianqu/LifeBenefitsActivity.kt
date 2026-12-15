package cn.sanchuang.jianqu

import android.app.Activity
import android.content.SharedPreferences
import android.content.pm.LauncherActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import cn.sanchuang.jianqu.device.AppOpsCatalogCache
import cn.sanchuang.jianqu.device.AppOpsScheduler
import cn.sanchuang.jianqu.environment.EnvironmentSession
import cn.sanchuang.jianqu.home.HomeAction
import cn.sanchuang.jianqu.system.apps.ClassifiedApps
import cn.sanchuang.jianqu.system.apps.LauncherAppCatalog
import java.util.concurrent.Executors
import java.text.DateFormat
import java.util.Date

/** One existing secondary-page shell for each actual BCM column. No install button,
 * fake reward, or package inventory upload. Preview retains its explicit empty state. */
class LifeBenefitsActivity : Activity() {
    companion object { const val EXTRA_COLUMN="column" }
    private val session by lazy { EnvironmentSession.get(this) }
    private val column by lazy {
        val name=intent.getStringExtra(EXTRA_COLUMN)
        HomeAction.entries.firstOrNull { it.name==name && it in setOf(HomeAction.CONTENT_AV,HomeAction.CONTENT_NEWS,HomeAction.STOREFRONT,HomeAction.SERVICES,HomeAction.CONTENT_HEALTH,HomeAction.LIFE_BENEFITS) }?:HomeAction.LIFE_BENEFITS
    }
    private val main=Handler(Looper.getMainLooper())
    private val io=Executors.newSingleThreadExecutor()
    private val ui by lazy { JianquColors(this) }
    private lateinit var body:LinearLayout
    private var catalog:LauncherAppCatalog?=null
    private var active=false
    private var generation=0
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> main.post { if(active)refresh() } }
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;setBackgroundColor(ui.background)
            addView(JianquPageHeader.create(this@LifeBenefitsActivity,column.title,onBack={finish()}))
        }
        body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(20))}
        root.addView(ScrollView(this).apply {isFillViewport=true;addView(body)},LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root)
        message(if(session.allowsPrototype)"福利服务尚未接入。" else "正在读取应用目录…")
    }
    override fun onResume() {
        super.onResume()
        if(session.allowsPrototype){
            if(!session.current().allowsHome)finish()
            return
        }
        // HOME's onPause releases the shared foreground grant. Restore the
        // validated session before checking access in the incoming Activity.
        active=true
        session.foreground {
            if(active && !isFinishing && !isDestroyed){
                if(!session.current().allowsHome)finish() else refresh()
            }
        }
        if(isFinishing || !session.current().allowsHome){finish();return}
        AppOpsCatalogCache.preferences(this).registerOnSharedPreferenceChangeListener(listener)
        try {
            catalog=LauncherAppCatalog.open(this,main){ if(active)refresh() }.also {it.start()}
        }catch(_:Exception){catalog=null;message("暂时无法读取已安装应用")}
        session.refreshAsync {if(active)refresh()}
        refresh()
    }
    override fun onPause() {
        if(active){
            active=false;generation++
            AppOpsCatalogCache.preferences(this).unregisterOnSharedPreferenceChangeListener(listener)
            runCatching {catalog?.stop()};catalog=null
            session.background()
        }
        super.onPause()
    }
    override fun onDestroy(){io.shutdownNow();super.onDestroy()}
    private fun message(value:String) {
        body.removeAllViews()
        body.addView(JianquTypography.text(this,value,JianquTypography.bodySp,ui.muted,false).apply {gravity=Gravity.CENTER;setPadding(dp(12),dp(32),dp(12),dp(16))},LinearLayout.LayoutParams(-1,-2))
    }
    private fun refresh(){
        if(!active||isFinishing||isDestroyed)return
        if(!session.current().allowsHome){finish();return}
        val adapter=catalog?:return
        val id=++generation
        io.execute {
            val result=runCatching {
                val snapshot=AppOpsScheduler.catalog(applicationContext)
                val placements=snapshot?.body?.let { ClassifiedApps.placements(it,column.name) }.orEmpty()
                snapshot to ClassifiedApps.visible(placements,adapter.load()){it.componentName.packageName}
            }
            main.post {
                if(!active||generation!=id||isFinishing||isDestroyed)return@post
                if(!session.current().allowsHome){finish();return@post}
                result.fold({(snapshot,apps)->render(snapshot,apps)},{message("应用目录读取失败，请返回重试")})
            }
        }
    }
    private fun render(snapshot:AppOpsCatalogCache.Snapshot?,apps:List<Pair<ClassifiedApps.Placement,LauncherActivityInfo>>) {
        if(snapshot?.body==null){message(if(snapshot?.refreshFailed==true)"暂时无法同步应用目录，请稍后重试" else "正在同步应用目录…");return}
        body.removeAllViews()
        val date=snapshot.lastSuccess?.let {DateFormat.getDateTimeInstance().format(Date(it))}.orEmpty()
        val status=if(snapshot.refreshFailed)"同步失败，显示上次有效目录" else "目录更新：$date"
        body.addView(JianquTypography.text(this,status,JianquTypography.supportingSp,ui.muted,false))
        if(apps.isEmpty()){
            body.addView(JianquTypography.text(this,"暂无可启动的已安装应用",JianquTypography.bodySp,ui.muted,false).apply{gravity=Gravity.CENTER;setPadding(0,dp(32),0,0)})
            return
        }
        var lastGroup:String?=null
        for((placement,entry) in apps){
            if(placement.group!=null&&placement.group!=lastGroup){
                body.addView(JianquTypography.text(this,placement.group,JianquTypography.headingSmallSp,ui.ink,true).apply{setPadding(0,dp(18),0,dp(8))})
            }
            lastGroup=placement.group
            val row=LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(72);setPadding(dp(12),dp(8),dp(12),dp(8))
                background=JianquDrawables.touch(this@LifeBenefitsActivity,ui.surface,14,ui.border)
                isClickable=true;isFocusable=true
                contentDescription=entry.label.toString()
                setOnClickListener { open(entry) }
            }
            row.addView(ImageView(this).apply {setImageDrawable(entry.getBadgedIcon(resources.displayMetrics.densityDpi));importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(dp(52),dp(52)))
            row.addView(JianquTypography.text(this,entry.label.toString(),JianquTypography.bodyLargeSp,ui.ink,true),LinearLayout.LayoutParams(0,-2,1f).apply {leftMargin=dp(16)})
            body.addView(row,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
    }
    private fun open(entry:LauncherActivityInfo) {
        if(!active||!session.current().allowsHome)return
        try{catalog?.launch(entry)}catch(_:Exception){Toast.makeText(this,"应用暂时无法打开",Toast.LENGTH_SHORT).show();refresh()}
    }
}
