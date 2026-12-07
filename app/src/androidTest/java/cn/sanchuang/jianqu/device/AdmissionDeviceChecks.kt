package cn.sanchuang.jianqu.device

import android.app.Instrumentation
import android.content.Context
import android.os.SystemClock
import cn.sanchuang.jianqu.admission.DeviceAccess
import cn.sanchuang.jianqu.admission.RemoteDeviceAccess
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Isolated Android-only transport fixture. No fixture or synthetic entitlement in any app APK. */
internal object AdmissionDeviceChecks {
    private class Pending(val credential: DeviceCredential, val deliver: (AdmissionResult) -> Unit) {
        var cancelled = false
    }
    fun run(inst: Instrumentation, context: Context, binding: DeviceBinding, verify: (String, Boolean) -> Unit) {
        val alias = "jianqu_device_" + binding.storageKey
        val limit = "jianqu_admission_limit_" + binding.storageKey
        val pairingLimit = "jianqu_pairing_limit_" + binding.storageKey
        val store = KeystoreDeviceIdentity(context, binding)
        fun credential() = DeviceCredential.parse(binding, UUID.randomUUID().toString(),
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }))!!
        fun active(span: Long = 100000, revision: Long = 1) = AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE, 1000000, 1000000+span, revision)
        val requests = mutableListOf<Pending>()
        var provider: RemoteDeviceAccess? = null
        fun main(action: () -> Unit) {
            var failure: Throwable? = null
            inst.runOnMainSync { try { action() } catch (e: Throwable) { failure = e } }
            failure?.let { throw it }
            inst.waitForIdleSync()
        }
        fun open() = RemoteDeviceAccess(context, binding) { token, callback ->
            val p = Pending(token, callback)
            requests.add(p)
            val cancel: () -> Unit = { p.cancelled = true }
            cancel
        }
        try {
            main {
                verify("initial test scope empty", store.credential() == CredentialRead.Missing)
                val c = credential()
                verify("seed isolated credential securely", store.writeCredential(c))
                provider = open()
                provider!!.foreground {}
                provider!!.requestRefresh {}
                verify("single flight on foreground/manual", requests.size == 1)
                verify("no grant before response", !provider!!.current().allowsHome)
                requests[0].deliver(active())
            }
            main {
                verify("current fixture ACTIVE grants", provider!!.current() == DeviceAccess.ACTIVE)
                provider!!.requestRefresh {}
                val pending = requests.last()
                provider!!.background()
                verify("pause cancels read", pending.cancelled)
                verify("background no old ACTIVE", !provider!!.current().allowsHome)
                provider!!.foreground {}
                verify("resume checking not old ACTIVE", !provider!!.current().allowsHome)
                pending.deliver(active())
            }
            main {
                verify("late prior foreground result ignored", !provider!!.current().allowsHome)
                requests.last().deliver(AdmissionResult.Snapshot(RemoteLeaseState.NOT_RENTED, 1000000,null,2))
            }
            main {
                verify("NOT_RENTED never grants", provider!!.current() == DeviceAccess.NOT_RENTED)
                provider!!.requestRefresh {}
                requests.last().deliver(active(650, 3))
            }
            main { verify("short lease initially active", provider!!.current() == DeviceAccess.ACTIVE) }
            SystemClock.sleep(800)
            main {
                verify("expiry closes grant on monotonic deadline", provider!!.current() == DeviceAccess.EXPIRED)
                provider!!.requestRefresh {}
                requests.last().deliver(AdmissionResult.Failed(AdmissionFailure.RESPONSE))
            }
            main {
                verify("unknown response retains credential", !provider!!.current().allowsHome && store.credential() is CredentialRead.Present)
                provider!!.requestRefresh {}
                val stale = requests.last()
                verify("credential replacement in isolated store", store.writeCredential(credential()))
                stale.deliver(active(revision = 4))
            }
            main {
                verify("old credential response ignored", !provider!!.current().allowsHome)
                provider!!.requestRefresh {}
                requests.last().deliver(AdmissionResult.Rejected(AdmissionRejection.DISABLED))
            }
            main {
                verify("disabled clears credential", store.credential() == CredentialRead.Missing)
                verify("disabled gate and marker", provider!!.pairingPresentation()?.state == PairingState.DEVICE_DISABLED && store.rejection() == AdmissionRejection.DISABLED)
                provider!!.close()
                provider = open()
                provider!!.foreground {}
                verify("restart retains disabled", provider!!.pairingPresentation()?.state == PairingState.DEVICE_DISABLED)
                provider!!.pairing()!!.confirmOperatorReset()
                verify("explicit recovery retains disabled fact", provider!!.pairingPresentation()?.disabledFact == true && provider!!.pairingPresentation()?.state == PairingState.UNREGISTERED)
                provider!!.close()
                val new = credential()
                verify("new durable credential clears old rejection", store.writeCredential(new) && store.rejection() == null)
                provider = open()
                provider!!.foreground {}
                verify("new credential checked before grant", !provider!!.current().allowsHome)
                requests.last().deliver(AdmissionResult.Rejected(AdmissionRejection.REVOKED))
            }
            main {
                verify("trusted revoke clears credential", store.credential() == CredentialRead.Missing && provider!!.pairingPresentation()?.state == PairingState.AUTH_REQUIRED)
                verify("never grants without credential", !provider!!.current().allowsHome)
                provider!!.close()
                val new = credential()
                verify("seed second isolated credential", store.writeCredential(new))
                provider = open()
                provider!!.foreground {}
                requests.last().deliver(AdmissionResult.Failed(AdmissionFailure.LIMITED, 30))
            }
            main {
                val count = requests.size
                provider!!.requestRefresh {}
                verify("429 limits repeated manual requests", requests.size == count && !provider!!.current().allowsHome)
                provider!!.close()
                provider = open()
                provider!!.foreground {}
                verify("429 limit survives provider recreation", requests.size == count && !provider!!.current().allowsHome)
            }
            // Full real-time foreground polling and hard deadline, using the real Handler.
            main {
                provider!!.close()
                context.deleteSharedPreferences(limit)
                verify("seed timed isolated credential", store.writeCredential(credential()))
                provider = open()
                provider!!.foreground {}
                requests.last().deliver(active())
            }
            val started = SystemClock.elapsedRealtime()
            var count = 0
            main {
                verify("timed grant active", provider!!.current() == DeviceAccess.ACTIVE)
                count = requests.size
            }
            SystemClock.sleep(61000)
            main {
                verify("automatic 60s refresh", requests.size == count + 1)
                verify("grant still bounded during refresh", provider!!.current() == DeviceAccess.ACTIVE)
            }
            SystemClock.sleep((started + 76500 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            main {
                verify("75s deadline closes grant without response", !provider!!.current().allowsHome)
                verify("read watchdog cancels unanswered refresh", requests.last().cancelled)
                requests.last().deliver(active())
            }
            main {
                verify("late timeout response cannot grant", !provider!!.current().allowsHome)
            }
        } finally {
            main {
                provider?.close()
                KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
                context.deleteSharedPreferences(alias)
                context.deleteSharedPreferences(limit)
                context.deleteSharedPreferences(pairingLimit)
            }
        }

        // Actual Android HTTPS request against the reserved, non-business .invalid origin.
        // The random bearer is not a real credential and is never logged.
        val transport = DeviceHttpsClient(binding)
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicReference<AdmissionResult>()
        val deliveries = java.util.concurrent.atomic.AtomicInteger()
        try {
            transport.admission(credential()) {
                result.set(it)
                deliveries.incrementAndGet()
                latch.countDown()
            }
            verify("actual HTTPS GET terminates within deadline", latch.await(18, java.util.concurrent.TimeUnit.SECONDS))
            verify("actual reserved domain GET fails closed", result.get() is AdmissionResult.Failed && deliveries.get() == 1)
        } finally { transport.close() }
    }

    fun network(inst: Instrumentation, context: Context, binding: DeviceBinding, verify: (String, Boolean) -> Unit) {
        val alias = "jianqu_device_" + binding.storageKey
        val store = KeystoreDeviceIdentity(context, binding)
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        fun shell(command: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command))
                .bufferedReader().use { it.readText().trim() }
        val wifi = shell("settings get global wifi_on")
        val data = shell("settings get global mobile_data")
        verify("known initial network switches", wifi in listOf("0","1") && data in listOf("0","1"))
        val requests = mutableListOf<Pending>()
        var provider: RemoteDeviceAccess? = null
        var changes = 0
        fun main(action: () -> Unit) {
            var failure: Throwable? = null
            inst.runOnMainSync { try { action() } catch (e: Throwable) { failure = e } }
            failure?.let { throw it }
            inst.waitForIdleSync()
        }
        val active = AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE, 1000000, 1100000, 1)
        try {
            verify("emulator has default network", connectivity.activeNetwork != null)
            val c = DeviceCredential.parse(binding, UUID.randomUUID().toString(),
                Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }))!!
            main {
                verify("isolated credential saved", store.writeCredential(c))
                provider = RemoteDeviceAccess(context, binding) { token, deliver ->
                    val p = Pending(token, deliver)
                    requests.add(p)
                    val cancel: () -> Unit = { p.cancelled = true }
                    cancel
                }
                provider!!.foreground { changes++ }
                requests.last().deliver(active)
            }
            var beforeLoss = 0
            lateinit var pending: Pending
            main {
                verify("initial fixture grant active", provider!!.current() == DeviceAccess.ACTIVE)
                provider!!.requestRefresh {}
                pending = requests.last()
                beforeLoss = changes
            }
            shell("svc wifi disable")
            shell("svc data disable")
            val end = SystemClock.elapsedRealtime() + 12000
            while (connectivity.activeNetwork != null && SystemClock.elapsedRealtime() < end) SystemClock.sleep(200)
            verify("actual Android network disconnected", connectivity.activeNetwork == null)
            val callbackEnd = SystemClock.elapsedRealtime() + 5000
            var notified = false
            do {
                main { notified = changes > beforeLoss && pending.cancelled }
                if (!notified) SystemClock.sleep(100)
            } while (!notified && SystemClock.elapsedRealtime() < callbackEnd)
            main {
                verify("actual loss callback invalidates and publishes", notified)
                verify("loss closes commercial grant", !provider!!.current().allowsHome)
                pending.deliver(active)
            }
            main { verify("late disconnected response ignored", !provider!!.current().allowsHome) }
            shell("svc wifi " + if (wifi == "1") "enable" else "disable")
            shell("svc data " + if (data == "1") "enable" else "disable")
            val restoreEnd = SystemClock.elapsedRealtime() + 20000
            while (connectivity.activeNetwork == null && SystemClock.elapsedRealtime() < restoreEnd) SystemClock.sleep(200)
            verify("actual network restored", connectivity.activeNetwork != null)
            var recheck = false
            val recheckEnd = SystemClock.elapsedRealtime() + 5000
            do {
                main { recheck = requests.last() !== pending }
                if (!recheck) SystemClock.sleep(100)
            } while (!recheck && SystemClock.elapsedRealtime() < recheckEnd)
            main {
                verify("network restoration automatically rechecks", recheck && !provider!!.current().allowsHome)
                requests.last().deliver(AdmissionResult.Failed(AdmissionFailure.TIMEOUT))
            }
            var countAfterTimeout = 0
            main {
                countAfterTimeout = requests.size
                verify("reconnect timeout never grants", !provider!!.current().allowsHome)
            }
            SystemClock.sleep(4_000)
            main {
                verify("one early handover retry", requests.size == countAfterTimeout + 1)
                requests.last().deliver(AdmissionResult.Snapshot(RemoteLeaseState.NOT_RENTED, 1000000, null, 2))
            }
            main { verify("reconnected non-rental still blocked", provider!!.current() == DeviceAccess.NOT_RENTED) }
        } finally {
            try {
                shell("svc wifi " + if (wifi == "1") "enable" else "disable")
                shell("svc data " + if (data == "1") "enable" else "disable")
            } finally {
                main {
                    provider?.close()
                    KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
                    context.deleteSharedPreferences(alias)
                    context.deleteSharedPreferences("jianqu_admission_limit_" + binding.storageKey)
                    context.deleteSharedPreferences("jianqu_pairing_limit_" + binding.storageKey)
                }
            }
        }
    }
}
