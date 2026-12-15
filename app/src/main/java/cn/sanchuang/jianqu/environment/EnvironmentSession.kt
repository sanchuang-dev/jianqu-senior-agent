package cn.sanchuang.jianqu.environment

import android.content.Context
import android.os.Handler
import android.os.Looper
import cn.sanchuang.jianqu.device.AppOpsForeground
import cn.sanchuang.jianqu.device.AppOpsScheduler
import cn.sanchuang.jianqu.admission.CheckoutPhase
import cn.sanchuang.jianqu.admission.busy
import cn.sanchuang.jianqu.admission.DeviceAccess
import cn.sanchuang.jianqu.admission.DeviceAccessEnvironment
import cn.sanchuang.jianqu.admission.DeviceAccessSource

/** Process-owned, main-thread session. */
internal class EnvironmentSession private constructor(context: Context) {
    private val app = context.applicationContext
    private val policy = BuildEnvironment.policy
    private val prefs = if (policy.identity == BuildIdentity.DEV)
        app.getSharedPreferences("business_environment", Context.MODE_PRIVATE) else null
    private val selection = EnvironmentSelection(policy, prefs?.getString("selection", null))
    private val main = Handler(Looper.getMainLooper())
    val environment get() = selection.environment
    val generation get() = selection.generation
    val label get() = if (policy.identity == BuildIdentity.DEV) "开发环境 · ${environment?.name}" else null
    val allowsPrototype get() = policy.identity == BuildIdentity.PREVIEW || environment == RuntimeEnvironment.MOCK
    private var invalidSelection = selection.invalidSavedSelection
    var services = DeviceAccessEnvironment.open(app, environment)
        private set

    private var visibilityEpoch = 0L
    private var appOpsScope: String? = null
    private var appOpsForeground: AppOpsForeground? = null

    private fun syncAppOps() {
        // No change to DEV/PREVIEW or lease/admission results.
        if(policy.identity !in setOf(BuildIdentity.TEST,BuildIdentity.PROD)) return
        try {
            val scope=AppOpsScheduler.enableFormal(app)
            if(scope!=appOpsScope) {
                appOpsForeground?.stop()
                appOpsForeground=scope?.let { AppOpsForeground(app,it) }
                appOpsScope=scope
            }
            appOpsForeground?.start()
        } catch(e: Exception) {
            // Maintenance failure must not block HOME, rental or SOS.
            appOpsForeground?.stop()
            android.util.Log.w("JianquAppOps","Maintenance schedule unavailable: "+e.javaClass.simpleName)
        }
    }

    fun current(): DeviceAccess = services.current()

    fun foreground(changed: () -> Unit) {
        val source = services
        val epoch = generation
        val visible = ++visibilityEpoch
        syncAppOps()
        source.foreground {
            if (services === source && generation == epoch && visibilityEpoch == visible) {
                syncAppOps()
                changed()
            }
        }
    }

    fun background() {
        visibilityEpoch++
        appOpsForeground?.stop()
        services.background()
    }

    fun takeSelectionWarning(): Boolean = invalidSelection.also {
        if (it) {
            invalidSelection = false
            prefs?.edit()?.remove("selection")?.apply()
        }
    }

    fun switch(target: RuntimeEnvironment): String? {
        val phase = services.checkout()?.phase
        val pending = phase == CheckoutPhase.PENDING || phase == CheckoutPhase.PAID_PENDING || phase?.busy == true
        selection.rejection(target, pending)?.let { return it }
        if (target == environment) return null
        if (services.pairing()?.submitting == true) return "设备配对正在提交，请等待结果后再切换环境"
        // Drop old observers before closing the previous provider.
        visibilityEpoch++
        environment?.let { old -> cn.sanchuang.jianqu.device.DeviceBinding.from(policy,old)?.let { binding ->
            cn.sanchuang.jianqu.device.LeaseLicenseStore(app,binding).invalidate()
        } }
        services.close()
        check(selection.switch(target, pending))
        prefs?.edit()?.putString("selection", target.name)?.apply()
        services = DeviceAccessEnvironment.open(app, environment)
        return null
    }

    /** Provider owns single-flight. The session only validates the environment and visible owner. */
    fun refreshAsync(delivered: () -> Unit) {
        val epoch = generation
        val visible = visibilityEpoch
        val source = services
        fun owns() = generation == epoch && services === source && visibilityEpoch == visible
        main.post {
            if (owns()) source.requestRefresh { if (owns()) { syncAppOps(); delivered() } }
        }
    }

    companion object {
        private var instance: EnvironmentSession? = null
        fun get(context: Context): EnvironmentSession =
            instance ?: EnvironmentSession(context).also { instance = it }
    }
}
