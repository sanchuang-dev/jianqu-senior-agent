package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID

class PairingJournalTest {
    private fun binding(environment: RuntimeEnvironment = RuntimeEnvironment.TEST, host: String = "https://test.example.invalid") =
        DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV, host, "https://prod.example.invalid"), environment)!!
    private fun credential(scope: DeviceBinding) =
        DeviceCredential.parse(scope, UUID.randomUUID().toString(),
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }))!!

    private class Store(override val binding: DeviceBinding) : IdentityPersistence {
        var record: CredentialRead = CredentialRead.Missing
        var marker: String? = null
        var install: String? = null
        var failPending = false
        var failSave = false
        var rejected: AdmissionRejection? = null
        var recovery = false
        override fun credential() = record
        override fun pending() = marker
        override fun installationId() = install
        override fun writeInstallationId(id: String): Boolean { install = id; return true }
        override fun writePending(id: String?): Boolean {
            if (failPending) return false
            marker = id
            return true
        }
        override fun writeCredential(credential: DeviceCredential): Boolean {
            if (failSave || credential.binding != binding) return false
            record = CredentialRead.Present(credential)
            rejected = null
            recovery = false
            return true
        }
        override fun discardUnusableCredential(): Boolean { record = CredentialRead.Missing; return true }
        override fun rejection() = rejected
        override fun recoveryAllowed() = recovery
        override fun confirmRecovery(): Boolean {
            if (failPending) return false
            marker = null; recovery = true; return true
        }
        override fun rejectCredential(credential: DeviceCredential, reason: AdmissionRejection): Boolean {
            if (failSave) return false
            val saved = (record as? CredentialRead.Present)?.credential ?: return false
            if (saved.token != credential.token || saved.deviceId != credential.deviceId || saved.binding != credential.binding) return false
            record = CredentialRead.Missing; marker = null; rejected = reason; recovery = false; return true
        }
    }

    @Test fun scopeCanonicalizationAndIsolation() {
        assertEquals(binding(), binding(host="HTTPS://TEST.EXAMPLE.INVALID:443/"))
        assertNotEquals(binding().storageKey, binding(RuntimeEnvironment.PROD).storageKey)
        assertNotEquals(binding().storageKey, binding(host="https://other.example.invalid").storageKey)
        assertNull(DeviceBinding.from(EnvironmentPolicy(BuildIdentity.PREVIEW, "", ""), RuntimeEnvironment.TEST))
        assertNull(DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV, "", ""), RuntimeEnvironment.MOCK))
    }

    @Test fun codeNormalizationIsNotFuzzyAndTokenNeverPrinted() {
        assertEquals("1234ABCD5678", PairingCode.normalize("1234-abcd 5678"))
        for (code in listOf("1234ABCO5678", "1234ABCI5678", "1234ABCL5678", "1234ABCU5678", "1234ＡBCD5678"))
            assertNull(PairingCode.normalize(code))
        val c = credential(binding())
        assertFalse(c.toString().contains(c.token))
        assertNull(DeviceCredential.parse(binding(), "1-1-1-1-1", c.token))
        assertNull(DeviceCredential.parse(binding(), c.deviceId.toString(), "short"))
    }

    @Test fun durableMarkerPrecedesSendAndRestartNeverReplays() {
        val s = Store(binding())
        val j = PairingJournal(s)
        val a = j.begin(1)!!
        assertEquals(a.id, s.marker)
        assertEquals(4, UUID.fromString(a.installationId).version())
        assertNull(j.begin(1))
        j.close()
        val restored = PairingJournal(s)
        assertEquals(PairingState.UNCERTAIN, restored.state())
        assertNull(restored.begin(2))
        assertFalse(j.saved(a, 1, credential(s.binding)))
        assertTrue(restored.operatorResetConfirmed())
        assertEquals(a.installationId, restored.begin(2)!!.installationId)
    }

    @Test fun rejectsStaleOrCrossOriginAndOnlyCurrentRejectionClears() {
        val s = Store(binding())
        val j = PairingJournal(s)
        val a = j.begin(3)!!
        assertFalse(j.saved(a, 4, credential(s.binding)))
        assertFalse(j.saved(a, 3, credential(binding(host="https://other.example.invalid"))))
        assertFalse(j.notConsumed(a, 4))
        assertEquals(a.id, s.marker)
        assertTrue(j.notConsumed(a, 3))
        assertEquals(PairingState.UNREGISTERED, j.state())
    }

    @Test fun failedPersistenceDoesNotPermitAnotherRequest() {
        val s = Store(binding())
        val j = PairingJournal(s)
        s.failPending = true
        assertNull(j.begin(1))
        assertEquals(PairingState.STORAGE_ERROR, j.state())
        s.failPending = false
        val next = PairingJournal(s)
        val a = next.begin(1)!!
        s.failSave = true
        assertFalse(next.saved(a, 1, credential(s.binding)))
        assertEquals(a.id, s.marker)
        assertEquals(PairingState.UNCERTAIN, PairingJournal(s).state())
    }

    @Test fun crashAfterCredentialSavePrioritizesCredentialForVerification() {
        val s = Store(binding())
        val j = PairingJournal(s)
        val a = j.begin(1)!!
        val c = credential(s.binding)
        s.failPending = true
        assertFalse(j.saved(a, 1, c))
        val restored = PairingJournal(s)
        assertEquals(PairingState.CREDENTIAL_PRESENT, restored.state())
        assertNull(restored.begin(2))
        assertEquals(a.id, s.marker)
        s.failPending = false
        assertTrue(restored.clearMarkerAfterCredentialVerification(c))
        assertNull(s.marker)
    }

    @Test fun unreadableCredentialBecomesRecoveryNotAutomaticEnrollment() {
        val s = Store(binding())
        s.record = CredentialRead.Unusable
        val j = PairingJournal(s)
        assertEquals(PairingState.UNCERTAIN, j.state())
        assertNotNull(s.marker)
        assertEquals(CredentialRead.Missing, s.record)
        assertNull(j.begin(1))
    }

    @Test fun disabledPersistsUntilExplicitRecoveryAndNewCredential() {
        val s = Store(binding())
        val j = PairingJournal(s)
        val c = credential(s.binding)
        assertTrue(j.saved(j.begin(1)!!, 1, c))
        assertFalse(j.reject(credential(s.binding), AdmissionRejection.DISABLED))
        assertTrue(j.reject(c, AdmissionRejection.DISABLED))
        val restored = PairingJournal(s)
        assertEquals(PairingState.DEVICE_DISABLED, restored.state())
        assertNull(restored.begin(2))
        assertTrue(restored.operatorResetConfirmed())
        assertTrue(restored.disabledFact())
        val a = restored.begin(2)!!
        restored.close()
        val interrupted = PairingJournal(s)
        assertTrue(interrupted.disabledFact())
        assertEquals(PairingState.UNCERTAIN, interrupted.state())
        assertNull(interrupted.begin(3))
        assertTrue(interrupted.operatorResetConfirmed())
        val next = credential(s.binding)
        assertTrue(interrupted.saved(interrupted.begin(3)!!, 3, next))
        assertFalse(interrupted.disabledFact())
        assertFalse(interrupted.reject(c, AdmissionRejection.REVOKED))
        assertTrue(interrupted.matchesCredential(next))
    }

    @Test fun revocationAndStorageFailureDoNotAuthorizeOrAutoPair() {
        val s = Store(binding())
        val j = PairingJournal(s)
        val c = credential(s.binding)
        assertTrue(j.saved(j.begin(1)!!, 1, c))
        s.failSave = true
        assertFalse(j.reject(c, AdmissionRejection.REVOKED))
        assertEquals(PairingState.STORAGE_ERROR, j.state())
        assertNull(j.credential())
        s.failSave = false
        val restored = PairingJournal(s)
        assertTrue(restored.reject(c, AdmissionRejection.REVOKED))
        assertEquals(PairingState.AUTH_REQUIRED, PairingJournal(s).state())
        assertNull(PairingJournal(s).begin(2))
    }
}
