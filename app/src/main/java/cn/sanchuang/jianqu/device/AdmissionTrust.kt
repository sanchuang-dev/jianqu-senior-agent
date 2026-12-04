package cn.sanchuang.jianqu.device

/** Monotonic times only: never extend a lease using the handset wall clock or revision. */
internal object AdmissionTrust {
    const val REFRESH_AFTER_MS = 60_000L
    const val REQUEST_TIMEOUT_MS = 15_000L
    const val MAX_TRUST_MS = 75_000L

    fun deadline(snapshot: AdmissionResult.Snapshot, startedAt: Long, receivedAt: Long): Long? {
        if (startedAt < 0 || receivedAt < startedAt || receivedAt - startedAt >= REQUEST_TIMEOUT_MS ||
            snapshot.state != RemoteLeaseState.ACTIVE) return null
        val expiry = snapshot.leaseExpiresAt ?: return null
        if (expiry <= snapshot.serverTime) return null
        val span = minOf(expiry - snapshot.serverTime, MAX_TRUST_MS)
        if (startedAt > Long.MAX_VALUE - span) return null
        return (startedAt + span).takeIf { receivedAt < it }
    }

    /** Same revision can naturally expire, not change the underlying lease facts. */
    fun accepts(previous: AdmissionResult.Snapshot?, next: AdmissionResult.Snapshot): Boolean {
        if (previous == null || next.revision > previous.revision) return true
        if (next.revision < previous.revision || next.leaseExpiresAt != previous.leaseExpiresAt) return false
        // Do not extend a lease from a regressed server clock/snapshot.
        if (next.serverTime < previous.serverTime) return false
        return previous.state != RemoteLeaseState.EXPIRED || next.state != RemoteLeaseState.ACTIVE
    }

    fun isActive(deadline: Long?, now: Long): Boolean = deadline != null && now >= 0 && now < deadline
}
