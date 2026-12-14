package cn.sanchuang.jianqu.device

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import okhttp3.Call

internal data class PairingPresentation(val state: PairingState, val hint: String?, val limited: Boolean, val disabledFact: Boolean = false)

/** Main-thread owner of the current scoped enrollment. Observers belong to the visible Activity. */
internal class DevicePairing(context: Context, binding: DeviceBinding, private val client: DeviceHttpsClient) {
    private val app = context.applicationContext
    private val store = KeystoreDeviceIdentity(app, binding)
    private val journal = PairingJournal(store)
    private val main = Handler(Looper.getMainLooper())
    private val observers = mutableSetOf<() -> Unit>()
    private val throttle = app.getSharedPreferences("jianqu_pairing_limit_" + binding.storageKey, Context.MODE_PRIVATE)
    private var closed = false
    private var call: Call? = null
    private var hint: String? = null
    private var state = journal.state()
    private var deadline = restoreDeadline()
    private val wake = Runnable { if (!closed) { scheduleWake(); notifyChanged() } }

    private fun bootCount() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun restoreDeadline(): Long {
        val delay = throttle.getLong("delay", 0)
        if (delay <= 0) return 0
        val boot = bootCount()
        return if (boot >= 0 && throttle.getInt("boot", -2) == boot) throttle.getLong("deadline", 0)
        else SystemClock.elapsedRealtime() + delay.coerceAtMost(Long.MAX_VALUE / 2)
    }
    private fun recordLimit(seconds: Long): Boolean {
        val delay = seconds * 1000
        val end = SystemClock.elapsedRealtime() + delay
        if (!throttle.edit().putLong("delay", delay).putLong("deadline", end).putInt("boot", bootCount()).commit()) return false
        deadline = end
        scheduleWake()
        return true
    }

    private fun limited() = SystemClock.elapsedRealtime() < deadline
    private fun scheduleWake() {
        main.removeCallbacks(wake)
        if (limited()) main.postDelayed(wake, (deadline - SystemClock.elapsedRealtime()).coerceIn(1, 60000))
    }
    init { scheduleWake() }

    fun presentation() = PairingPresentation(state, hint, limited(), journal.disabledFact())
    fun credential(): DeviceCredential? {
        val value = journal.credential()
        // A Keystore failure discovered by the reader must also update the pairing UI.
        if (value == null && state == PairingState.CREDENTIAL_PRESENT) state = journal.state()
        return value
    }
    fun installationId() = store.installationId()
    fun matches(credential: DeviceCredential) = journal.matchesCredential(credential)
    fun verified(credential: DeviceCredential): Boolean {
        val ok = journal.clearMarkerAfterCredentialVerification(credential)
        if (!ok) notifyChanged()
        return ok
    }
    fun reject(credential: DeviceCredential, reason: AdmissionRejection): Boolean {
        val ok = journal.reject(credential, reason)
        hint = if (ok) null else "无法确认凭证清理，请联系运营人员。"
        notifyChanged()
        return ok
    }
    val submitting get() = journal.submitting
    fun observe(observer: () -> Unit) { if (!closed) observers.add(observer) }
    fun removeObserver(observer: () -> Unit) { observers.remove(observer) }
    private fun notifyChanged() {
        state = journal.state()
        observers.toList().forEach { if (!closed && it in observers) it() }
    }

    fun submit(input: String, generation: Long, stillCurrent: () -> Boolean): Boolean {
        if (closed || limited() || !stillCurrent()) return false
        val code = PairingCode.normalize(input) ?: return false
        val attempt = journal.begin(generation) ?: run { notifyChanged(); return false }
        hint = null
        notifyChanged()
        call = try {
            client.enroll(code, attempt.installationId) { result ->
                main.post {
                    if (closed || !stillCurrent()) return@post
                    call = null
                    when (result) {
                        is EnrollmentResult.SavedCandidate -> {
                            if (!journal.saved(attempt, generation, result.credential))
                                hint = "安全保存未确认，请联系运营核实配对结果。"
                        }
                        is EnrollmentResult.NotConsumed -> {
                            hint = result.failure.hint
                            if (result.failure == EnrollmentFailure.LIMITED && !recordLimit(result.retrySeconds)) {
                                journal.uncertain(attempt, generation)
                                hint = "无法保存等待状态，请联系运营核实。"
                            } else if (!journal.notConsumed(attempt, generation)) {
                                hint = "无法确认本地状态，请联系运营核实。"
                            }
                        }
                        is EnrollmentResult.Uncertain -> {
                            journal.uncertain(attempt, generation)
                            hint = result.failure.hint
                        }
                    }
                    notifyChanged()
                }
            }
        } catch (_: Exception) {
            journal.uncertain(attempt, generation)
            hint = EnrollmentFailure.NETWORK.hint
            notifyChanged()
            null
        }
        return true
    }

    fun confirmOperatorReset() {
        if (!closed && !limited() && journal.operatorResetConfirmed()) hint = null
        if (!closed) notifyChanged()
    }

    fun close() {
        closed = true
        observers.clear()
        main.removeCallbacks(wake)
        journal.close()
        call?.cancel()
        call = null
    }
}
