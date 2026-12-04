package cn.sanchuang.jianqu.environment

import android.content.Context
import android.os.Handler
import android.os.Looper
import cn.sanchuang.jianqu.admission.CheckoutPhase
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
    private var checking = environment == RuntimeEnvironment.TEST || environment == RuntimeEnvironment.PROD

    private class Refresh(
        val generation: Long,
        val environment: RuntimeEnvironment?,
        val source: DeviceAccessSource,
        val callbacks: MutableList<() -> Unit>
    )
    private var inFlight: Refresh? = null

    fun current(): DeviceAccess = if (checking) DeviceAccess.CHECKING else services.current()

    fun takeSelectionWarning(): Boolean = invalidSelection.also {
        if (it) {
            invalidSelection = false
            prefs?.edit()?.remove("selection")?.apply()
        }
    }

    fun switch(target: RuntimeEnvironment): String? {
        val pending = services.checkout()?.phase == CheckoutPhase.PENDING
        selection.rejection(target, pending)?.let { return it }
        if (target == environment) return null
        if (services.pairing()?.submitting == true) return "设备配对正在提交，请等待结果后再切换环境"
        // Drop old observers before closing the previous provider.
        inFlight?.callbacks?.clear()
        inFlight = null
        services.close()
        check(selection.switch(target, pending))
        prefs?.edit()?.putString("selection", target.name)?.apply()
        services = DeviceAccessEnvironment.open(app, environment)
        checking = true
        return null
    }

    /** Single-flight; both invocation and delivery are bound to the originating session. */
    fun refreshAsync(delivered: () -> Unit) {
        inFlight?.let { it.callbacks.add(delivered); return }
        val request = Refresh(generation, environment, services, mutableListOf(delivered))
        inFlight = request
        fun ownsRequest() = inFlight === request &&
            selection.owns(request.generation, request.environment) && services === request.source
        main.post {
            if (!ownsRequest()) return@post
            request.source.requestRefresh {
                main.post {
                    if (ownsRequest()) {
                        inFlight = null
                        checking = false
                        val callbacks = request.callbacks.toList()
                        request.callbacks.clear()
                        callbacks.forEach {
                            if (selection.owns(request.generation, request.environment)) it()
                        }
                    }
                }
            }
        }
    }

    companion object {
        private var instance: EnvironmentSession? = null
        fun get(context: Context): EnvironmentSession =
            instance ?: EnvironmentSession(context).also { instance = it }
    }
}
