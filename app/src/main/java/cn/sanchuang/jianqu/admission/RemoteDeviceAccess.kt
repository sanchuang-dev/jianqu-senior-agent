package cn.sanchuang.jianqu.admission

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import cn.sanchuang.jianqu.device.*
import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.EndpointStatus
import cn.sanchuang.jianqu.environment.RuntimeEnvironment

internal fun remoteDeviceAccess(context: Context, environment: RuntimeEnvironment): DeviceAccessSource {
    check(environment != RuntimeEnvironment.MOCK)
    val label = if (environment == RuntimeEnvironment.TEST) "Proto 测试环境" else "生产环境"
    val policy = BuildEnvironment.policy
    val binding = DeviceBinding.from(policy, environment)
    if (binding != null) return RemoteDeviceAccess(context.applicationContext, binding)
    val reason = when (policy.endpoint(environment)) {
        EndpointStatus.Missing -> "后台地址未配置"
        else -> "后台地址配置无效"
    }
    return object : DeviceAccessSource {
        override fun current() = DeviceAccess.OFFLINE_BLOCKED
        override fun requestRefresh(delivered: () -> Unit) = delivered()
        override val gateMessage = "$label · $reason"
    }
}

/** A single provider owns the foreground grant, credential, timers and each read request. */
internal class RemoteDeviceAccess(
    private val app: Context,
    private val binding: DeviceBinding,
    private val keys: LicenseKeys = LicenseKeys.configured(binding),
    private val readAdmission: ((DeviceCredential, String, (AdmissionResult) -> Unit) -> (() -> Unit))? = null
) : DeviceAccessSource {
    private val main = Handler(Looper.getMainLooper())
    private val client = DeviceHttpsClient(binding)
    private val identity = DevicePairing(app, binding, client)
    private val licenses = LeaseLicenseStore(app,binding)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val limit = app.getSharedPreferences("jianqu_admission_limit_" + binding.storageKey, Context.MODE_PRIVATE)
    private var retryAt = restoreLimit()
    private var state = DeviceAccess.OFFLINE_BLOCKED
    private var reason = "设备准入尚未验证"
    private var deadline: Long? = null
    private var leaseEndsAt: Long? = null
    private var foreground = false
    private var closed = false
    private var changed: (() -> Unit)? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var sequence = 0L
    private var credentialEpoch = 0L
    private var selectedCredential: DeviceCredential? = null
    private var networkRecoveryPending = false
    private var lastSnapshot: AdmissionResult.Snapshot? = null
    private var checkout: RemoteCheckout? = null
    private var checkoutCredential: DeviceCredential? = null
    private class Read(val sequence: Long, val epoch: Long, val credential: DeviceCredential,
                       val start: Long, val boot: Int, val nonce: String, val callbacks: MutableList<() -> Unit>) {
        var cancel: (() -> Unit)? = null
    }
    private var read: Read? = null
    private val requestTimeout = Runnable {
        val request = read
        if (request != null && foreground && !closed) {
            request.cancel?.invoke()
            complete(request, AdmissionResult.Failed(AdmissionFailure.TIMEOUT))
        }
    }
    private val poll = Runnable { if (foreground && !closed) requestRefresh {} }
    private val expiry = Runnable {
        if (foreground && !closed && state.allowsHome) {
            if (AdmissionTrust.isActive(deadline, now())) scheduleExpiry()
            else {
                expireGrant()
                publish()
            }
        }
    }
    private val pairingChanged: () -> Unit = {
        if (!closed) {
            val credential = identity.credential()
            if (!same(credential, selectedCredential)) {
                invalidateRead()
                selectedCredential = credential
                lastSnapshot = null
                licenses.invalidate()
                credentialEpoch++
                syncCheckout(credential)
                deny(if (credential == null) DeviceAccess.OFFLINE_BLOCKED else DeviceAccess.CHECKING,
                    "设备准入尚未验证")
                if (foreground && credential != null) requestRefresh {}
            }
            publish()
        }
    }

    init { identity.observe(pairingChanged) }

    private fun now() = SystemClock.elapsedRealtime()
    private fun same(a: DeviceCredential?, b: DeviceCredential?) =
        if (a == null || b == null) a == null && b == null
        else a.binding == b.binding && a.deviceId == b.deviceId && a.token == b.token
    private fun online() = connectivity.activeNetwork != null
    private fun boot() = licenses.boot()
    private fun restoreLimit(): Long {
        val delay = limit.getLong("delay", 0).coerceIn(0, Long.MAX_VALUE / 2)
        val count = boot()
        if (delay == 0L) return 0
        if (count >= 0 && limit.getInt("boot", -2) == count) return limit.getLong("deadline", 0)
        val end = now() + delay
        limit.edit().putLong("deadline",end).putInt("boot",count).commit()
        return end
    }
    private fun recordLimit(seconds: Long): Boolean {
        val delay = seconds * 1000
        retryAt = now() + delay
        return limit.edit().putLong("delay", delay).putLong("deadline", retryAt).putInt("boot", boot()).commit()
    }

    override val gateMessage get() = reason
    override fun pairing() = identity
    override fun pairingPresentation() = identity.presentation().takeUnless { it.state == PairingState.CREDENTIAL_PRESENT }

    override fun current(): DeviceAccess {
        if (closed || !foreground) return DeviceAccess.OFFLINE_BLOCKED
        if (state.allowsHome) {
            if (!AdmissionTrust.isActive(deadline, now())) expireGrant()
        }
        return state
    }

    private fun restoreGrant(credential: DeviceCredential?) {
        deny(DeviceAccess.OFFLINE_BLOCKED,"请连接网络核验设备授权，勿重复付款。")
        val installation = identity.installationId() ?: return
        val c = credential ?: return
        val record = licenses.read(c,installation) ?: return
        lastSnapshot = record.snapshot
        if (record.snapshot.state != RemoteLeaseState.ACTIVE) {
            // The last server denial is a fact, but a new checkout requires live server confirmation.
            return
        }
        val end = record.deadline(c,installation,keys,boot(),now())
        if (end != null) {
            state = if (online()) DeviceAccess.ACTIVE else DeviceAccess.OFFLINE_VALID
            reason = ""
            deadline = end
            leaseEndsAt = record.snapshot.leaseExpiresAt?.let { record.start + (it-record.snapshot.serverTime) }
            scheduleExpiry()
        }
    }
    private fun syncFailed(message: String) {
        if (state.allowsHome && AdmissionTrust.isActive(deadline,now())) {
            state = DeviceAccess.OFFLINE_VALID
            reason = ""
        } else deny(DeviceAccess.OFFLINE_BLOCKED,message)
    }

    private fun publish() { if (foreground && !closed) changed?.invoke() }
    private fun deny(next: DeviceAccess, message: String) {
        state = next
        reason = message
        deadline = null
        leaseEndsAt = null
        main.removeCallbacks(expiry)
    }
    private fun expireGrant() {
        val expired = leaseEndsAt?.let { now() >= it } == true
        deny(if (expired) DeviceAccess.EXPIRED else DeviceAccess.OFFLINE_BLOCKED,
            if (expired) "设备租赁已到期，续租服务尚未接入，请联系运营。"
            else "离线授权已到期，请连接网络核验，勿重复付款。")
    }
    private fun scheduleExpiry() {
        main.removeCallbacks(expiry)
        deadline?.let { main.postDelayed(expiry, (it - now()).coerceAtLeast(0)) }
    }
    private fun schedulePoll(start: Long, reconnectRetry: Boolean = false) {
        main.removeCallbacks(poll)
        if (foreground && !closed && selectedCredential != null) {
            // A transient network handover gets one early retry; normal polling stays at 60s.
            val next = if (reconnectRetry) now() + 3_000L else start + AdmissionTrust.REFRESH_AFTER_MS
            val delay = maxOf(next, retryAt) - now()
            main.postDelayed(poll, delay.coerceIn(1, 60_000L))
        }
    }
    private fun invalidateRead() {
        main.removeCallbacks(requestTimeout)
        val old = read
        read = null
        sequence++
        if (old != null) LeaseSync.release(binding)
        old?.cancel?.invoke()
        old?.callbacks?.clear()
    }
    private fun disconnect() {
        invalidateRead()
        client.networkChanged()
        networkRecoveryPending = true
        syncFailed("网络已断开，请连接网络后重新验证。")
        publish()
        schedulePoll(now())
    }

    private fun syncCheckout(credential: DeviceCredential?) {
        if (checkoutCredential?.token == credential?.token && checkoutCredential?.deviceId == credential?.deviceId) return
        checkout?.close()
        checkoutCredential = credential
        checkout = credential?.let { RemoteCheckout(app, binding, client, it) { requestRefresh {} } }
        if (foreground) checkout?.foreground()
    }

    override fun checkout(): LeaseCheckout? = checkout

    override fun foreground(changed: () -> Unit) {
        if (closed) return
        background()
        foreground = true
        LeaseSync.foreground(binding,true) {
            if (foreground && !closed) {
                restoreGrant(identity.credential())
                requestRefresh {}
                publish()
            }
        }
        this.changed = changed
        val credential = identity.credential()
        if (!same(credential, selectedCredential)) lastSnapshot = null
        selectedCredential = credential
        credentialEpoch++
        syncCheckout(credential)
        checkout?.foreground()
        restoreGrant(credential)
        var observedNetwork = connectivity.activeNetwork
        val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    if (callback !== this || !foreground || closed || observedNetwork == network) return@post
                    observedNetwork = network
                    // A different default network invalidates the old transport context.
                    disconnect()
                    if (online()) requestRefresh {}
                }
            }
            override fun onLost(network: Network) {
                main.post {
                    if (callback === this && foreground && !closed && observedNetwork == network) {
                        observedNetwork = null
                        disconnect()
                        if (online()) requestRefresh {}
                    }
                }
            }
        }
        callback = watcher
        try { connectivity.registerDefaultNetworkCallback(watcher) }
        catch (_: RuntimeException) {
            callback = null
            syncFailed("无法监测网络状态，请重新打开应用。")
        }
        requestRefresh {}
    }

    override fun background() {
        foreground = false
        LeaseSync.foreground(binding,false)
        changed = null
        checkout?.background()
        val old = callback
        callback = null
        if (old != null) try { connectivity.unregisterNetworkCallback(old) } catch (_: RuntimeException) {}
        invalidateRead()
        main.removeCallbacks(poll)
        deny(DeviceAccess.OFFLINE_BLOCKED, "恢复前台后需重新验证设备状态。")
    }

    override fun requestRefresh(delivered: () -> Unit) {
        if (closed || !foreground) { delivered(); return }
        read?.let { it.callbacks.add(delivered); return }
        val credential = identity.credential()
        if (!same(credential, selectedCredential)) {
            selectedCredential = credential
            lastSnapshot = null
            licenses.invalidate()
            credentialEpoch++
            syncCheckout(credential)
            deny(DeviceAccess.CHECKING, "正在验证新设备凭证。")
        }
        if (credential == null) {
            deny(DeviceAccess.OFFLINE_BLOCKED, "本机尚无可用设备凭证。")
            publish(); delivered(); return
        }
        if (boot() >= 0) retryAt = maxOf(retryAt,restoreLimit())
        if (now() < retryAt) {
            syncFailed("后台请求频繁，请等待后重新检查。")
            schedulePoll(now()); publish(); delivered(); return
        }
        if (!online()) {
            syncFailed("网络不可用，请连接网络后重新验证。")
            schedulePoll(now()); publish(); delivered(); return
        }
        if (!LeaseSync.acquire(binding)) {
            schedulePoll(now(),true); publish(); delivered(); return
        }
        // Background work may have refreshed the persisted grant immediately before resume.
        if (!current().allowsHome && state !in setOf(DeviceAccess.NOT_RENTED,DeviceAccess.EXPIRED)) restoreGrant(credential)
        val request = Read(++sequence, credentialEpoch, credential, now(), boot(), UUID.randomUUID().toString(), mutableListOf(delivered))
        read = request
        main.postDelayed(requestTimeout, AdmissionTrust.REQUEST_TIMEOUT_MS)
        publish()
        request.cancel = try {
            val deliver: (AdmissionResult) -> Unit = { result -> main.post { complete(request, result) } }
            if (readAdmission != null) readAdmission.invoke(credential, request.nonce, deliver)
            else {
                val call = client.leaseLicense(credential, request.nonce, deliver)
                val cancel: () -> Unit = { call.cancel() }
                cancel
            }
        } catch (_: Exception) {
            complete(request, AdmissionResult.Failed(AdmissionFailure.NETWORK))
            null
        }
    }

    private fun complete(request: Read, result: AdmissionResult) {
        if (closed || !foreground || read !== request || request.sequence != sequence ||
            request.epoch != credentialEpoch) return
        main.removeCallbacks(requestTimeout)
        read = null
        LeaseSync.release(binding)
        val listeners = request.callbacks.toList()
        request.callbacks.clear()
        var reconnectRetry = false
        if (!identity.matches(request.credential)) {
            licenses.invalidate()
            deny(DeviceAccess.OFFLINE_BLOCKED, "设备凭证已变化，请重新验证。")
        } else if (now() - request.start >= AdmissionTrust.REQUEST_TIMEOUT_MS || request.boot != boot()) {
            syncFailed("设备验证超时，请重新检查。")
        } else when (result) {
            is AdmissionResult.Rejected -> {
                licenses.invalidate()
                deny(DeviceAccess.OFFLINE_BLOCKED, "设备凭证失效，请联系运营。")
                identity.reject(request.credential, result.reason)
                selectedCredential = null
                lastSnapshot = null
                credentialEpoch++
                syncCheckout(null)
            }
            is AdmissionResult.Failed -> {
                reconnectRetry = networkRecoveryPending &&
                    (result.reason == AdmissionFailure.TIMEOUT || result.reason == AdmissionFailure.NETWORK)
                if (reconnectRetry) client.networkChanged()
                val limitSaved = result.reason != AdmissionFailure.LIMITED || recordLimit(result.retrySeconds)
                syncFailed(if (!limitSaved) "无法保存后台等待状态，请联系设备提供方。" else when (result.reason) {
                    AdmissionFailure.INPUT -> "设备请求配置有误，请联系设备提供方。"
                    AdmissionFailure.ENVIRONMENT -> "后台环境不一致，请联系设备提供方。"
                    AdmissionFailure.LIMITED -> "后台请求频繁，请等待后重新检查。"
                    AdmissionFailure.NETWORK -> "网络连接失败，请检查网络。"
                    AdmissionFailure.TIMEOUT -> "设备验证超时，请重新检查。"
                    AdmissionFailure.TLS -> "无法验证服务器安全连接，请联系设备提供方。"
                    AdmissionFailure.RESPONSE -> "后台响应异常，请联系设备提供方。"
                    AdmissionFailure.SERVER -> "后台暂时不可用，请稍后重试。"
                })
            }
            is AdmissionResult.Snapshot -> {
                val installation = identity.installationId()
                val previous = installation?.let { licenses.read(request.credential,it)?.snapshot } ?: lastSnapshot
                if (installation == null || result.nonce != request.nonce || !LeaseLicense.fresh(previous,result)) {
                    syncFailed("后台返回了不一致的授权快照，请联系设备提供方。")
                } else if (!identity.verified(request.credential)) {
                    licenses.invalidate()
                    deny(DeviceAccess.OFFLINE_BLOCKED,"无法确认凭证安全存储，请联系运营。")
                } else if (result.state != RemoteLeaseState.ACTIVE) {
                    val saved = licenses.write(request.credential,installation,
                        LeaseLicenseStore.Record(result,null,request.nonce,request.boot,request.start))
                    lastSnapshot = result
                    deny(if (!saved) DeviceAccess.OFFLINE_BLOCKED else if (result.state == RemoteLeaseState.EXPIRED) DeviceAccess.EXPIRED else DeviceAccess.NOT_RENTED,
                        if (!saved) "无法保存授权状态，请联系运营。" else if (result.state == RemoteLeaseState.EXPIRED) "设备租赁已到期，请续租。" else "本机尚未租赁。")
                } else {
                    val span = result.license?.let { LeaseLicense.verify(it,request.credential,installation,request.nonce,result,keys) }
                    val end = span?.let { LeaseLicense.deadline(request.start,now(),it,request.boot) }
                    if (end == null) syncFailed("未能验证后台许可证，请连接网络后重试，勿重复付款。")
                    else if (!licenses.write(request.credential,installation,
                            LeaseLicenseStore.Record(result,result.license,request.nonce,request.boot,request.start))) {
                        deny(DeviceAccess.OFFLINE_BLOCKED,"无法保存安全授权，请联系运营。")
                    } else {
                        lastSnapshot = result
                        state = DeviceAccess.ACTIVE
                        reason = ""
                        deadline = end
                        leaseEndsAt = request.start + (result.leaseExpiresAt!! - result.serverTime)
                        scheduleExpiry()
                    }
                }
            }
        }
        networkRecoveryPending = false
        schedulePoll(request.start, reconnectRetry)
        publish()
        listeners.forEach { if (foreground && !closed) it() }
    }

    override fun close() {
        background()
        checkout?.close()
        checkout = null
        checkoutCredential = null
        closed = true
        identity.removeObserver(pairingChanged)
        identity.close()
        client.close()
    }
}
