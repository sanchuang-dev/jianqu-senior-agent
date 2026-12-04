package cn.sanchuang.jianqu.device

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** One namespace per environment/origin. No plaintext credential is written to disk. */
internal class KeystoreDeviceIdentity(context: Context, override val binding: DeviceBinding) : IdentityPersistence {
    private val alias = "jianqu_device_" + binding.storageKey
    private val prefs = context.applicationContext.getSharedPreferences(alias, Context.MODE_PRIVATE)
    private val aad = alias.toByteArray(Charsets.UTF_8)

    private fun existingKey(): SecretKey? = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        .getKey(alias, null) as? SecretKey

    private fun keyForWrite(): SecretKey = existingKey() ?: KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()

    override fun pending() = prefs.getString("pending", null)
    override fun installationId() = prefs.getString("installation", null)
    override fun writePending(id: String?) = prefs.edit().putString("pending", id).commit()
    override fun writeInstallationId(id: String) = prefs.edit().putString("installation", id).commit()
    override fun discardUnusableCredential(): Boolean {
        // The journal has already durably marked this scope as needing recovery.
        // Remove an unusable/invalidated key as well, so explicit re-pairing can create a fresh key.
        return try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            prefs.edit().remove("credential").remove("iv").commit()
        } catch (_: Exception) { false }
    }

    override fun rejection(): AdmissionRejection? = prefs.getString("rejection", null)?.let {
        AdmissionRejection.entries.firstOrNull { reason -> reason.name == it } ?: AdmissionRejection.INVALID_CREDENTIAL
    }
    override fun recoveryAllowed() = prefs.getBoolean("recovery_allowed", false)
    override fun confirmRecovery(): Boolean = prefs.edit()
        .remove("pending").putBoolean("recovery_allowed", true).commit()

    override fun rejectCredential(credential: DeviceCredential, reason: AdmissionRejection): Boolean {
        val current = (credential() as? CredentialRead.Present)?.credential ?: return false
        if (current.binding != credential.binding || current.deviceId != credential.deviceId ||
            current.token != credential.token) return false
        // One durable transaction: no window where a cleared credential permits automatic enrollment.
        return prefs.edit().remove("credential").remove("iv").remove("pending")
            .putString("rejection", reason.name).putString("rejected_device_id", credential.deviceId.toString())
            .remove("recovery_allowed").commit()
    }

    override fun credential(): CredentialRead {
        if (!prefs.contains("credential") && !prefs.contains("iv")) return CredentialRead.Missing
        return try {
            val encoded = prefs.getString("credential", null) ?: return CredentialRead.Unusable
            val iv = Base64.getDecoder().decode(prefs.getString("iv", null) ?: return CredentialRead.Unusable)
            if (iv.size != 12 || encoded.length > 12000) return CredentialRead.Unusable
            val key = existingKey() ?: return CredentialRead.Unusable
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(Base64.getDecoder().decode(encoded))
            try {
                DataInputStream(ByteArrayInputStream(plain)).use { input ->
                    if (input.readInt() != 1 || input.readUTF() != binding.environment.name ||
                        input.readUTF() != binding.origin) return CredentialRead.Unusable
                    val credential = DeviceCredential.parse(binding, input.readUTF(), input.readUTF())
                        ?: return CredentialRead.Unusable
                    if (input.available() != 0) return CredentialRead.Unusable
                    CredentialRead.Present(credential)
                }
            } finally { plain.fill(0) }
        } catch (_: Exception) { CredentialRead.Unusable }
    }

    override fun writeCredential(credential: DeviceCredential): Boolean {
        if (credential.binding != binding) return false
        return try {
            val plain = ByteArrayOutputStream().let { buffer ->
                DataOutputStream(buffer).use {
                    it.writeInt(1)
                    it.writeUTF(binding.environment.name)
                    it.writeUTF(binding.origin)
                    it.writeUTF(credential.deviceId.toString())
                    it.writeUTF(credential.token)
                }
                buffer.toByteArray()
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val encrypted = try {
                cipher.init(Cipher.ENCRYPT_MODE, keyForWrite())
                cipher.updateAAD(aad)
                cipher.doFinal(plain)
            } finally { plain.fill(0) }
            if (cipher.iv.size != 12) return false
            prefs.edit()
                .putString("credential", Base64.getEncoder().encodeToString(encrypted))
                .putString("iv", Base64.getEncoder().encodeToString(cipher.iv))
                .remove("rejection").remove("rejected_device_id").remove("recovery_allowed")
                .commit()
        } catch (_: Exception) { false }
    }
}
