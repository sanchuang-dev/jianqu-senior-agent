package cn.sanchuang.jianqu.device

import android.content.Context
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.NetworkType
import cn.sanchuang.jianqu.environment.*
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Instrumentation-only activation in an explicitly configured, reserved-domain DEV build. */
internal object AppOpsScheduleChecks {
    fun run(context: Context,verify: (String,Boolean)->Unit) {
        val policy=BuildEnvironment.policy
        val binding=DeviceBinding.from(policy,RuntimeEnvironment.TEST) ?: error("isolated test endpoint required")
        verify("DEV reserved endpoint",policy.identity==BuildIdentity.DEV&&binding.origin=="https://appops05-isolated.example.invalid")
        val selection=context.getSharedPreferences("business_environment",Context.MODE_PRIVATE)
        val previous=selection.getString("selection",null)
        val store=KeystoreDeviceIdentity(context,binding)
        verify("isolated scope empty",store.credential()==CredentialRead.Missing)
        val token=Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val credential=DeviceCredential.parse(binding,UUID.randomUUID().toString(),token)!!
        val installation=UUID.randomUUID().toString()
        val scope=appOpsScope(credential,installation)
        val wm=WorkManager.getInstance(context)
        val periodic="jianqu-appops-periodic-$scope"
        val immediate="jianqu-appops-now-$scope"
        fun works(name:String)=wm.getWorkInfosForUniqueWork(name).get(10,TimeUnit.SECONDS)
        try {
            verify("test identity saved",store.writeInstallationId(installation)&&store.writeCredential(credential))
            verify("DEV test selection",selection.edit().putString("selection","TEST").commit())
            verify("same scope enabled twice",AppOpsScheduler.enableIsolated(context)==scope&&AppOpsScheduler.enableIsolated(context)==scope)
            verify("unique periodic",works(periodic).count{!it.state.isFinished}==1)
            AppOpsScheduler.enqueue(context,scope)
            AppOpsScheduler.enqueue(context,scope)
            verify("unique immediate",works(immediate).count{!it.state.isFinished}<=1)
            val cm=context.getSystemService(ConnectivityManager::class.java)
            val validated=cm?.activeNetwork?.let{cm.getNetworkCapabilities(it)}?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true
            // No direct runner fallback: even a non-VALIDATED network must
            // reach the real worker and exercise the bounded HTTPS retry path.
            val deadline=SystemClock.elapsedRealtime()+40000
            var retried=false
            while(SystemClock.elapsedRealtime()<deadline) {
                val infos=works(periodic)+works(immediate)
                verify("single unique chain",works(periodic).count{!it.state.isFinished}==1 &&
                    works(immediate).count{!it.state.isFinished}<=1)
                verify("no internet validation constraint",infos.all{
                    it.constraints.requiredNetworkType==NetworkType.NOT_REQUIRED
                })
                if(infos.any{it.runAttemptCount==1 && it.state==WorkInfo.State.ENQUEUED}) {
                    retried=true
                    break
                }
                SystemClock.sleep(250)
            }
            verify("actual worker reached HTTPS failure and scheduled bounded retry; validated=$validated",retried)
            android.util.Log.i("AppOpsScheduleCheck","REAL_WORKER_RETRY_PASS validated=$validated")
            verify("no synthetic task from network failure",AppOpsJournal(AtomicAppOpsStorage(context,scope),scope).load()==null)
            verify("environment changed",selection.edit().putString("selection","MOCK").commit())
            verify("wrong environment refuses new scheduling",AppOpsScheduler.enableIsolated(context)==null)
            verify("old worker rejected",AppOpsScheduler.run(context,scope){false} is AppOpsWire.Result.Rejected)
        } finally {
            AppOpsScheduler.disable(context,scope)
            wm.cancelUniqueWork(periodic).result.get(10,TimeUnit.SECONDS)
            wm.cancelUniqueWork(immediate).result.get(10,TimeUnit.SECONDS)
            val cancelDeadline=SystemClock.elapsedRealtime()+5000
            while(SystemClock.elapsedRealtime()<cancelDeadline && works(periodic).any{!it.state.isFinished}) SystemClock.sleep(100)
            val cancelled=works(periodic).all{it.state.isFinished}
            AtomicAppOpsStorage(context,scope).clear()
            KeyStore.getInstance("AndroidKeyStore").apply {load(null);deleteEntry("jianqu_device_"+binding.storageKey)}
            context.deleteSharedPreferences("jianqu_device_"+binding.storageKey)
            context.deleteSharedPreferences("app_ops_isolated_test")
            check(selection.edit().putString("selection",previous).commit())
            check(cancelled) { "periodic cancellation not observed" }
        }
    }
}
