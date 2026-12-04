package cn.sanchuang.jianqu.device

import java.util.UUID

internal sealed interface CredentialRead {
    data object Missing : CredentialRead
    data object Unusable : CredentialRead
    class Present(val credential: DeviceCredential) : CredentialRead
}

/** Synchronous durable writes. False means that the requested mutation is not proven durable. */
internal interface IdentityPersistence {
    val binding: DeviceBinding
    fun credential(): CredentialRead
    fun pending(): String?
    fun installationId(): String?
    fun writeInstallationId(id: String): Boolean
    fun writePending(id: String?): Boolean
    fun writeCredential(credential: DeviceCredential): Boolean
    fun discardUnusableCredential(): Boolean
    fun rejection(): AdmissionRejection?
    fun recoveryAllowed(): Boolean
    fun rejectCredential(credential: DeviceCredential, reason: AdmissionRejection): Boolean
    fun confirmRecovery(): Boolean
}

internal enum class PairingState { UNREGISTERED, SUBMITTING, UNCERTAIN, CREDENTIAL_PRESENT, AUTH_REQUIRED, DEVICE_DISABLED, STORAGE_ERROR }

/** Process-owned, main-thread state machine; an operation is never replayed after restart. */
internal class PairingJournal(private val store: IdentityPersistence) {
    class Attempt internal constructor(val id: String, val binding: DeviceBinding, val generation: Long, val installationId: String)

    private var active: Attempt? = null
    private var storageFailed = false
    val submitting get() = active != null

    fun state(): PairingState {
        if (storageFailed) return PairingState.STORAGE_ERROR
        if (active != null) return PairingState.SUBMITTING
        return when (store.credential()) {
            is CredentialRead.Present -> PairingState.CREDENTIAL_PRESENT // even if pending survived a crash
            CredentialRead.Unusable -> {
                // Preserve recovery evidence before removing unreadable ciphertext.
                if (store.pending() == null && !store.writePending(UUID.randomUUID().toString())) {
                    storageFailed = true
                    PairingState.STORAGE_ERROR
                } else if (!store.discardUnusableCredential()) {
                    storageFailed = true
                    PairingState.STORAGE_ERROR
                } else PairingState.UNCERTAIN
            }
            CredentialRead.Missing -> when {
                store.pending() != null -> PairingState.UNCERTAIN
                store.recoveryAllowed() -> PairingState.UNREGISTERED
                store.rejection() == AdmissionRejection.DISABLED -> PairingState.DEVICE_DISABLED
                store.rejection() != null -> PairingState.AUTH_REQUIRED
                else -> PairingState.UNREGISTERED
            }
        }
    }

    /** A caller must successfully begin before sending any enrollment request. */
    fun begin(generation: Long): Attempt? {
        if (state() != PairingState.UNREGISTERED) return null
        val installationId = store.installationId() ?: UUID.randomUUID().toString().also {
            if (!store.writeInstallationId(it)) { storageFailed = true; return null }
        }
        if (parseDeviceUuid(installationId)?.version() != 4) { storageFailed = true; return null }
        val id = UUID.randomUUID().toString()
        if (!store.writePending(id)) { storageFailed = true; return null }
        return Attempt(id, store.binding, generation, installationId).also { active = it }
    }

    private fun owns(attempt: Attempt, generation: Long) =
        active === attempt && generation == attempt.generation &&
            attempt.binding == store.binding && store.pending() == attempt.id

    fun saved(attempt: Attempt, generation: Long, credential: DeviceCredential): Boolean {
        if (!owns(attempt, generation) || credential.binding != store.binding) return false
        active = null
        if (!store.writeCredential(credential)) {
            storageFailed = true
            return false
        }
        // Credential is now durable. If clearing the marker fails, verify it after restart.
        if (!store.writePending(null)) { storageFailed = true; return false }
        return true
    }

    /** Only the transport's proven, contract-defined no-consumption result may invoke this. */
    fun notConsumed(attempt: Attempt, generation: Long): Boolean {
        if (!owns(attempt, generation)) return false
        active = null
        if (!store.writePending(null)) { storageFailed = true; return false }
        return true
    }

    fun uncertain(attempt: Attempt, generation: Long) {
        if (owns(attempt, generation)) active = null // marker remains durable
    }

    fun close() { active = null } // cancellation is not server rollback

    /** UI may invoke only after an explicit operator reset/new-code confirmation. */
    fun operatorResetConfirmed(): Boolean {
        if (state() !in setOf(PairingState.UNCERTAIN, PairingState.AUTH_REQUIRED, PairingState.DEVICE_DISABLED)) return false
        if (!store.confirmRecovery()) { storageFailed = true; return false }
        return true
    }

    fun credential(): DeviceCredential? =
        if (state() == PairingState.CREDENTIAL_PRESENT)
            (store.credential() as? CredentialRead.Present)?.credential else null

    fun matchesCredential(credential: DeviceCredential): Boolean {
        val saved = credential() ?: return false
        return saved.binding == credential.binding && saved.deviceId == credential.deviceId && saved.token == credential.token
    }

    fun reject(credential: DeviceCredential, reason: AdmissionRejection): Boolean {
        if (!matchesCredential(credential)) return false
        if (!store.rejectCredential(credential, reason)) { storageFailed = true; return false }
        return true
    }

    fun disabledFact() = store.rejection() == AdmissionRejection.DISABLED

    /** Called only after the saved credential is independently verified by admission (03B). */
    fun clearMarkerAfterCredentialVerification(credential: DeviceCredential): Boolean {
        if (storageFailed || active != null || credential.binding != store.binding) return false
        val saved = (store.credential() as? CredentialRead.Present)?.credential ?: return false
        if (saved.deviceId != credential.deviceId || saved.token != credential.token) return false
        if (store.pending() == null) return true
        if (!store.writePending(null)) { storageFailed = true; return false }
        return true
    }
}
