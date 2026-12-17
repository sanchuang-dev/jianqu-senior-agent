package cn.sanchuang.jianqu.device

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.work.*
import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.BuildIdentity
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** One schedule per current credential generation. DEV remains explicit isolated TEST;
 * formal TEST/PROD builds use their locked environment and server-side task authority. */
internal object AppOpsScheduler {
    private const val SCOPE = "scope"
    private const val COMPLETION_TASK = "completion_task"
    private const val CONTROL = "app_ops_isolated_test"
    private val lock = ReentrantLock()
    // Android's CONNECTED constraint also requires system internet validation
    // on modern Android. BCM may be reachable without that validation.
    // The existing bounded HTTPS cycle and worker backoff own connectivity.
    private val constraints = Constraints.NONE
    private fun control(context: Context) = context.getSharedPreferences(CONTROL,Context.MODE_PRIVATE)
    private fun identity(context: Context): Pair<KeystoreDeviceIdentity,String>? {
        val policy = BuildEnvironment.policy
        val environment = when(policy.identity) {
            BuildIdentity.DEV -> {
                val selection=context.getSharedPreferences("business_environment",Context.MODE_PRIVATE)
                if(selection.getString("selection",null)!=RuntimeEnvironment.TEST.name) return null
                RuntimeEnvironment.TEST
            }
            BuildIdentity.TEST -> RuntimeEnvironment.TEST
            BuildIdentity.PROD -> RuntimeEnvironment.PROD
            BuildIdentity.PREVIEW -> return null
        }
        val binding = DeviceBinding.from(policy,environment) ?: return null
        val store = KeystoreDeviceIdentity(context,binding)
        val c = (store.credential() as? CredentialRead.Present)?.credential ?: return null
        val installation = store.installationId() ?: return null
        return store to appOpsScope(c,installation)
    }
    private fun periodicName(scope: String) = "jianqu-appops-periodic-$scope"
    private fun immediateName(scope: String) = "jianqu-appops-now-$scope"
    private fun input(scope: String) = workDataOf(SCOPE to scope)

    /** Only isolated DEV instrumentation can opt into execution in DEV. */
    fun enableIsolated(context: Context, execution: Boolean=false): String? {
        if(BuildEnvironment.policy.identity!=BuildIdentity.DEV) return null
        return enable(context,execution)
    }
    /** Called from the existing foreground admission lifecycle, not another scheduler. */
    fun enableFormal(context: Context): String? {
        if(BuildEnvironment.policy.identity !in setOf(BuildIdentity.TEST,BuildIdentity.PROD)) return null
        return enable(context,true)
    }
    private fun enable(context: Context, execution: Boolean): String? {
        val (_,scope) = identity(context) ?: run {
            control(context).getString(SCOPE,null)?.let { disable(context,it) }
            return null
        }
        val previous = control(context).getString(SCOPE,null)

        if(previous != null && previous != scope) disable(context,previous)
        check(control(context).edit().putString(SCOPE,scope).putBoolean("execute-$scope",execution).commit())
        val work = PeriodicWorkRequestBuilder<AppOpsWorker>(15,TimeUnit.MINUTES)
            .setInputData(input(scope)).setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,60,TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(periodicName(scope),ExistingPeriodicWorkPolicy.UPDATE,work)

        return scope
    }
    fun disable(context: Context, scope: String) {
        LauncherUpgradeGate.retire(scope)
        AppOpsCatalogCache.clear(context,scope)
        if(control(context).getString(SCOPE,null) == scope) check(control(context).edit().remove(SCOPE).remove("execute-$scope").commit())
        WorkManager.getInstance(context).cancelUniqueWork(periodicName(scope))
        WorkManager.getInstance(context).cancelUniqueWork(immediateName(scope))
    }
    fun enqueue(context: Context, scope: String, afterTerminal: Boolean = false) {
        if(control(context).getString(SCOPE,null) != scope || identity(context)?.second != scope) return
        val work = OneTimeWorkRequestBuilder<AppOpsWorker>().setInputData(input(scope))
            .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,60,TimeUnit.SECONDS).build()
        val policy = if (afterTerminal) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(immediateName(scope),policy,work)
    }
    /** Append rather than KEEP: a fast installer callback can arrive before the
     * submitting worker has acknowledged SUBMITTED and returned. */
    fun enqueueCompletion(context: Context, scope: String, taskId: String): Operation? {
        if(parseDeviceUuid(taskId)==null || control(context).getString(SCOPE,null)!=scope ||
            identity(context)?.second!=scope || !control(context).getBoolean("execute-$scope",false)) return null
        val work = OneTimeWorkRequestBuilder<AppOpsWorker>()
            .setInputData(workDataOf(SCOPE to scope, COMPLETION_TASK to taskId))
            .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,60,TimeUnit.SECONDS).build()
        return WorkManager.getInstance(context).enqueueUniqueWork(immediateName(scope),ExistingWorkPolicy.APPEND_OR_REPLACE,work)
    }
    fun catalog(context: Context): AppOpsCatalogCache.Snapshot? {
        val (store,scope)=identity(context) ?: return null
        if(control(context).getString(SCOPE,null)!=scope) return null
        val credential=(store.credential() as? CredentialRead.Present)?.credential ?: return null
        return AppOpsCatalogCache.read(context,scope,credential)
    }
    fun run(context: Context, scope: String, completionTask: String? = null, stopped: () -> Boolean): AppOpsWire.Result {
        if(completionTask == null) {
            if(!lock.tryLock()) return AppOpsWire.Result.Rejected("busy")
        } else {
            // The periodic worker uses the same lock but is not in the immediate work chain.
            // Wait for it instead of silently dropping a real completion signal.
            try { lock.lockInterruptibly() }
            catch(_: InterruptedException) { Thread.currentThread().interrupt(); return AppOpsWire.Result.Rejected("busy") }
        }
        try {
            val (store,currentScope) = identity(context) ?: return AppOpsWire.Result.Rejected("identity_changed")
            val prefs = control(context)
            if(currentScope != scope || prefs.getString(SCOPE,null) != scope) return AppOpsWire.Result.Rejected("identity_changed")
            val blockedUntil = prefs.getLong("retry-$scope",0)
            if(System.currentTimeMillis() < blockedUntil) return AppOpsWire.Result.Rejected("rate_limited")
            val credential = (store.credential() as? CredentialRead.Present)?.credential ?: return AppOpsWire.Result.Rejected("identity_changed")
            fun current() = !stopped() && prefs.getString(SCOPE,null) == scope && identity(context)?.second == scope &&
                (store.credential() as? CredentialRead.Present)?.credential?.token == credential.token
            if(!current()) return AppOpsWire.Result.Rejected("identity_changed")
            // License refresh shares the existing background cycle; never grants a task permit.
            try { if(completionTask == null) LeaseSync.refreshInWorker(context,store,credential,::current) }
            catch (_: Exception) { /* Maintenance remains independent of lease sync failure. */ }
            if(!current()) return AppOpsWire.Result.Rejected("identity_changed")
            val journal = AppOpsJournal(AtomicAppOpsStorage(context,scope),scope)
            val client = DeviceHttpsClient(store.binding)
            val result = try {
                val executor=if(prefs.getBoolean("execute-$scope",false))
                    AppOpsExecutor(context,scope,journal,client,credential){ current() && prefs.getBoolean("execute-$scope",false) } else null
                AppOpsRunner(journal,::current,{ route,id,body ->
                    if(route==AppOpsWire.Route.CATALOG) {
                        val result=client.appOps(credential,AppOpsWire.Route.CLASSIFIED_CATALOG,id,body)
                        if(current()) AppOpsCatalogCache.record(context,scope,result)
                        result
                    } else client.appOps(credential,route,id,body)
                },
                    { names -> AppOpsObservations.poll(context,names) },
                    execute=executor?.let { it::advance },
                    retire=executor?.let { it::retire },
                    continueQueue={ enqueue(context, scope, afterTerminal = true) }).run(completionTask)
            } finally { client.close() }
            if(current()) {
                if(result is AppOpsWire.Result.IdentityRejected) {
                    // Admission owns credential clearing; stop this scope, without racing its pairing state.
                    disable(context,scope)
                } else if(result is AppOpsWire.Result.Rejected && result.code == "rate_limited" && result.retrySeconds > 0) {
                    check(prefs.edit().putLong("retry-$scope",System.currentTimeMillis()+result.retrySeconds*1000).commit())
                }
            }
            return result
        } finally { lock.unlock() }
    }
}

/** Foreground cadence uses the same unique WorkManager request and the same execution lock. */
internal class AppOpsForeground(private val context: Context, private val scope: String) {
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private val tick = object : Runnable {
        override fun run() {
            if(!active) return
            AppOpsScheduler.enqueue(context,scope)
            handler.postDelayed(this,60000)
        }
    }
    fun start() { if(!active) { active=true; handler.post(tick) } }
    fun stop() { active=false; handler.removeCallbacks(tick) }
}

/** WorkManager instantiates this in the existing APK/process. */
class AppOpsWorker(context: Context, parameters: WorkerParameters): Worker(context,parameters) {
    override fun doWork(): Result {
        val scope = inputData.getString("scope") ?: return Result.failure()
        if(!scope.matches(Regex("[a-f0-9]{64}"))) return Result.failure()
        val completionTask = inputData.getString("completion_task")
        if(completionTask!=null && parseDeviceUuid(completionTask)==null) return Result.failure()
        return when(val r = AppOpsScheduler.run(applicationContext,scope,completionTask){ isStopped }) {
            AppOpsWire.Result.Network -> if(runAttemptCount < 2) Result.retry() else Result.success()
            is AppOpsWire.Result.Rejected -> if(r.code == "server" && runAttemptCount < 2) Result.retry() else Result.success()
            else -> Result.success()
        }
    }
}
