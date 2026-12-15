package cn.sanchuang.jianqu.device

import android.content.Context
import android.os.SystemClock
import java.util.UUID

/** Foreground and the existing periodic worker share one admission read at a time.
 * No additional WorkManager jobs or execution loop. */
internal object LeaseSync {
    private val reads = mutableSetOf<String>()
    private val visible = mutableMapOf<String, () -> Unit>()
    @Synchronized fun foreground(binding: DeviceBinding, active: Boolean, refreshed: () -> Unit = {}) {
        if (active) visible[binding.storageKey] = refreshed else visible.remove(binding.storageKey)
    }
    @Synchronized fun acquire(binding: DeviceBinding, background: Boolean = false): Boolean =
        (!background || binding.storageKey !in visible) && reads.add(binding.storageKey)
    @Synchronized fun release(binding: DeviceBinding, background: Boolean = false) {
        reads.remove(binding.storageKey)
        if (background) visible[binding.storageKey]?.let { callback -> android.os.Handler(android.os.Looper.getMainLooper()).post { callback() } }
    }

    fun refreshInWorker(context: Context, identity: KeystoreDeviceIdentity, credential: DeviceCredential,
                        current: () -> Boolean) {
        val binding = credential.binding
        if (!acquire(binding, true)) return
        try {
            if (!current()) return
            val installation = identity.installationId() ?: return
            val store = LeaseLicenseStore(context,binding)
            val throttle = context.getSharedPreferences("jianqu_admission_limit_" + binding.storageKey,Context.MODE_PRIVATE)
            val boot = store.boot()
            if (boot < 0) return
            val start = SystemClock.elapsedRealtime()
            val delay = throttle.getLong("delay",0).coerceIn(0,Long.MAX_VALUE/2)
            if (delay > 0) {
                if (throttle.getInt("boot",-2) != boot) {
                    throttle.edit().putInt("boot",boot).putLong("deadline",start+delay).commit()
                    return
                }
                if (start < throttle.getLong("deadline",0)) return
            }
            val nonce = UUID.randomUUID().toString()
            val client = DeviceHttpsClient(binding)
            val result = try { client.leaseLicenseBlocking(credential,nonce) } finally { client.close() }
            val received = SystemClock.elapsedRealtime()
            if (!current() || store.boot()!=boot || received-start !in 0 until AdmissionTrust.REQUEST_TIMEOUT_MS) return
            when (result) {
                is AdmissionResult.Rejected -> {
                    store.invalidate()
                    identity.rejectCredential(credential,result.reason)
                }
                is AdmissionResult.Failed -> if (result.reason == AdmissionFailure.LIMITED) {
                    val delay = result.retrySeconds * 1000
                    throttle.edit().putLong("delay",delay).putLong("deadline",received+delay).putInt("boot",boot).commit()
                } else Unit
                is AdmissionResult.Snapshot -> {
                    if (result.nonce != nonce || !LeaseLicense.fresh(store.read(credential,installation)?.snapshot,result)) return
                    if (result.state == RemoteLeaseState.ACTIVE) {
                        val span = LeaseLicense.verify(result.license ?: return,credential,installation,nonce,result,LicenseKeys.configured(binding)) ?: return
                        if (LeaseLicense.deadline(start,received,span,boot)==null) return
                    }
                    store.write(credential,installation,LeaseLicenseStore.Record(result,result.license,nonce,boot,start))
                }
            }
        } finally { release(binding,true) }
    }
}
