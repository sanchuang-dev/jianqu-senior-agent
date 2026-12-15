package cn.sanchuang.jianqu.device

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.Process
import cn.sanchuang.jianqu.environment.BuildIdentity
import cn.sanchuang.jianqu.environment.EnvironmentPolicy
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Test APK only. All identities are random and isolated from the installed business scopes.
 * Run write and read in separate instrumentation processes, with a force-stop between them.
 */
class IdentityInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle
    private var assertion = "initialization"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        this.arguments = arguments ?: Bundle()
        start()
    }

    private fun verify(label: String, condition: Boolean) {
        assertion = label
        check(condition)
    }

    private fun alias(binding: DeviceBinding) = "jianqu_device_" + binding.storageKey
    private fun prefs(binding: DeviceBinding) =
        targetContext.getSharedPreferences(alias(binding), Context.MODE_PRIVATE)
    private fun digest(value: String): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun newCredential(binding: DeviceBinding): DeviceCredential {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return DeviceCredential.parse(binding, UUID.randomUUID().toString(),
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))!!
    }

    override fun onStart() {
        try {
            val id = arguments.getString("runId") ?: error("runId required")
            verify("isolated run identifier", id.matches(Regex("[a-f0-9]{32}")))
            val host = "https://$id.example.invalid"
            val policy = EnvironmentPolicy(BuildIdentity.DEV, host, "https://prod-$id.example.invalid")
            val pending = DeviceBinding.from(policy, RuntimeEnvironment.TEST)!!
            val saved = DeviceBinding.from(policy, RuntimeEnvironment.PROD)!!
            val other = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,
                "https://other-$id.example.invalid", ""), RuntimeEnvironment.TEST)!!
            val partial = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,
                "https://partial-$id.example.invalid", ""), RuntimeEnvironment.TEST)!!
            val controlName = "identity_instrumentation_$id"
            val control = targetContext.getSharedPreferences(controlName, Context.MODE_PRIVATE)
            val scopes = listOf(pending, saved, other, partial)
            if (arguments.getString("phase") in setOf("appOpsNativePrepare","appOpsNativeNoOwner")) {
                AppOpsNativeChecks.run(targetContext,arguments.getString("phase")=="appOpsNativePrepare",::verify)
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","APP_OPS_NATIVE_PASS") })
                return
            }
            if (arguments.getString("phase") == "appOpsArchive") {
                AppOpsArchiveChecks.run(targetContext,::verify)
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream","APP_OPS_ARCHIVE_PASS") })
                return
            }
            if (arguments.getString("phase") == "appOpsSchedule") {
                AppOpsScheduleChecks.run(targetContext, ::verify)
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream","APP_OPS_SCHEDULE_PASS") })
                return
            }
            if (arguments.getString("phase") in setOf("appOpsWrite","appOpsRead")) {
                AppOpsDeviceChecks.run(targetContext, pending, arguments.getString("phase")!!, id, ::verify)
                finish(Activity.RESULT_OK, Bundle().apply {
                    putString("stream", "APP_OPS_DEVICE_PASS phase=" + arguments.getString("phase") + " pid=" + Process.myPid())
                })
                return
            }
            if (arguments.getString("phase") in setOf("leaseWrite","leaseRead")) {
                AdmissionDeviceChecks.persistence(this,targetContext,pending,arguments.getString("phase")!!,::verify)
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","LEASE_PERSISTENCE_PASS phase="+arguments.getString("phase")+" pid="+Process.myPid()) })
                return
            }
            if (arguments.getString("phase") == "admission") {
                AdmissionDeviceChecks.run(this, targetContext, pending, ::verify)
                finish(Activity.RESULT_OK, Bundle().apply {
                    putString("stream", "ADMISSION_DEVICE_PASS")
                })
                return
            }
            if (arguments.getString("phase") == "admissionNetwork") {
                AdmissionDeviceChecks.network(this, targetContext, pending, ::verify)
                finish(Activity.RESULT_OK, Bundle().apply {
                    putString("stream", "ADMISSION_NETWORK_PASS")
                })
                return
            }
            when (arguments.getString("phase")) {
                "write" -> {
                    verify("all scopes empty", scopes.all { !prefs(it).contains("credential") && !prefs(it).contains("pending") })
                    val p = KeystoreDeviceIdentity(targetContext, pending)
                    val j = PairingJournal(p)
                    val a = j.begin(11) ?: error("begin")
                    verify("pending marker durable before send", p.pending() == a.id)
                    verify("duplicate submit refused", j.begin(11) == null)
                    val s = KeystoreDeviceIdentity(targetContext, saved)
                    val sj = PairingJournal(s)
                    val sa = sj.begin(12) ?: error("begin save")
                    val c = newCredential(saved)
                    verify("real keystore write", sj.saved(sa, 12, c))
                    verify("non-exportable AES key", keyStore().getKey(alias(saved), null)?.encoded == null && keyStore().containsAlias(alias(saved)))
                    verify("no plaintext token or device id", prefs(saved).all.values.none { it.toString().contains(c.token) || it.toString().contains(c.deviceId.toString()) })
                    verify("marker cleared only after save", s.pending() == null)
                    val ps = KeystoreDeviceIdentity(targetContext, partial)
                    val pa = PairingJournal(ps).begin(13) ?: error("begin partial")
                    val pc = newCredential(partial)
                    verify("simulate process death between save and marker clear", ps.writeCredential(pc) && ps.pending() == pa.id)
                    verify("control evidence saved", control.edit().putInt("pid", Process.myPid())
                        .putString("pending", a.id).putString("installation", a.installationId)
                        .putString("savedHash", digest(c.token)).putString("savedId", c.deviceId.toString())
                        .putString("partialHash", digest(pc.token)).commit())
                }
                "read" -> {
                    verify("new process", control.getInt("pid", -1) != Process.myPid())
                    val p = KeystoreDeviceIdentity(targetContext, pending)
                    val j = PairingJournal(p)
                    verify("restart keeps pending marker", p.pending() == control.getString("pending", null))
                    verify("restart never replays", j.state() == PairingState.UNCERTAIN && j.begin(21) == null)
                    verify("installation stable", p.installationId() == control.getString("installation", null))
                    val s = KeystoreDeviceIdentity(targetContext, saved)
                    val c = (s.credential() as? CredentialRead.Present)?.credential ?: error("decrypt")
                    verify("real credential decrypt after restart", digest(c.token) == control.getString("savedHash", null) && c.deviceId.toString() == control.getString("savedId", null))
                    verify("different environment installation", p.installationId() != s.installationId())
                    val o = KeystoreDeviceIdentity(targetContext, other)
                    verify("other origin starts empty", o.credential() == CredentialRead.Missing && o.installationId() == null)
                    verify("cross binding write refused", !o.writeCredential(c))
                    verify("copy ciphertext without matching key", prefs(other).edit().putString("credential", prefs(saved).getString("credential", null)).putString("iv", prefs(saved).getString("iv", null)).commit())
                    verify("cross origin ciphertext rejected", o.credential() == CredentialRead.Unusable)
                    verify("origin recovery is explicit", PairingJournal(o).state() == PairingState.UNCERTAIN)
                    val ps = KeystoreDeviceIdentity(targetContext, partial)
                    val pj = PairingJournal(ps)
                    verify("saved credential wins over pending after restart", pj.state() == PairingState.CREDENTIAL_PRESENT && pj.begin(22) == null)
                    val pc = (ps.credential() as CredentialRead.Present).credential
                    verify("partial save decrypts", digest(pc.token) == control.getString("partialHash", null))
                    verify("marker stays until independent verification", ps.pending() != null)
                    verify("tamper ciphertext", prefs(saved).edit().putString("credential", "invalid").commit())
                    verify("tampered credential unusable", s.credential() == CredentialRead.Unusable)
                    val sj = PairingJournal(s)
                    verify("corruption is recovery, not enrollment", sj.state() == PairingState.UNCERTAIN && sj.begin(23) == null)
                    verify("explicit reset permits new attempt", sj.operatorResetConfirmed() && sj.begin(24) != null)
                    val next = newCredential(saved)
                    verify("fresh key can encrypt after invalidation", s.writeCredential(next) && s.credential() is CredentialRead.Present)
                    for (scope in scopes) {
                        keyStore().deleteEntry(alias(scope))
                        verify("cleanup test scope", targetContext.deleteSharedPreferences(alias(scope)))
                    }
                    targetContext.deleteSharedPreferences(controlName)
                }
                else -> error("phase must be write or read")
            }
            finish(Activity.RESULT_OK, Bundle().apply {
                putString("stream", "IDENTITY_DEVICE_PASS phase=" + arguments.getString("phase") + " pid=" + Process.myPid())
            })
        } catch (_: Throwable) {
            // Never print exceptions or sensitive data to instrumentation output.
            finish(Activity.RESULT_CANCELED, Bundle().apply {
                putString("stream", "IDENTITY_DEVICE_FAIL assertion=" + assertion)
            })
        }
    }
}
