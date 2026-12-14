package cn.sanchuang.jianqu.device

import android.content.Context
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One authenticated record per bound environment. A credential change cannot reuse the old record.
 * The signed lease is reverified on restore; its monotonic anchor is never reissued from disk. */
internal class LeaseLicenseStore(context: Context, private val binding: DeviceBinding) {
    private val app = context.applicationContext
    private val alias = "jianqu_lease_" + binding.storageKey
    private val file = AtomicFile(File(app.noBackupFilesDir, alias))
    private val aad = alias.toByteArray(Charsets.UTF_8)
    fun boot() = try { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1) } catch (_: Exception) { -1 }
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun existing() = keyStore().getKey(alias, null) as? SecretKey
    private fun key() = existing() ?: KeyGenerator.getInstance("AES","AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
    }.generateKey()
    class Record(val snapshot: AdmissionResult.Snapshot, val token: String?, val nonce: String,
                 val boot: Int, val start: Long) {
        fun deadline(credential: DeviceCredential, installation: String, keys: LicenseKeys, currentBoot: Int, now: Long): Long? {
            if (boot < 0 || boot != currentBoot || start < 0 || now < start || token == null) return null
            val span = LeaseLicense.verify(token, credential, installation, nonce, snapshot, keys) ?: return null
            return if (start <= Long.MAX_VALUE - span && now < start + span) start + span else null
        }
    }
    fun read(credential: DeviceCredential, installation: String): Record? = synchronized(lock) {
        try {
            val bytes = file.openRead().use { input ->
                val buffer = ByteArray(16385)
                var length = 0
                while (length < buffer.size) {
                    val count = input.read(buffer,length,buffer.size-length)
                    if (count < 0) break
                    length += count
                }
                buffer.copyOf(length)
            }
            require(bytes.size in 29..16384)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, requireNotNull(existing()), GCMParameterSpec(128,bytes,0,12))
            cipher.updateAAD(aad)
            DataInputStream(ByteArrayInputStream(cipher.doFinal(bytes,12,bytes.size-12))).use {
                require(it.readInt() == 1 && it.readUTF() == LeaseLicense.binding(credential) && it.readUTF() == installation)
                val state = RemoteLeaseState.valueOf(it.readUTF())
                val time = it.readLong()
                val lease = it.readLong().takeIf { n -> n >= 0 }
                val rev = it.readLong()
                val nonce = it.readUTF()
                val token = it.readUTF().takeIf { s -> s.isNotEmpty() }
                val boot = it.readInt()
                val start = it.readLong()
                require(it.available() == 0 && (state == RemoteLeaseState.ACTIVE) == (token != null))
                Record(AdmissionResult.Snapshot(state,time,lease,rev),token,nonce,boot,start)
            }
        } catch (_: Exception) { null }
    }
    fun write(credential: DeviceCredential, installation: String, record: Record): Boolean = synchronized(lock) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,key())
            cipher.updateAAD(aad)
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use {
                it.writeInt(1); it.writeUTF(LeaseLicense.binding(credential)); it.writeUTF(installation)
                it.writeUTF(record.snapshot.state.name); it.writeLong(record.snapshot.serverTime)
                it.writeLong(record.snapshot.leaseExpiresAt ?: -1); it.writeLong(record.snapshot.revision)
                it.writeUTF(record.nonce); it.writeUTF(record.token ?: ""); it.writeInt(record.boot); it.writeLong(record.start)
            }
            val encoded = cipher.doFinal(buffer.toByteArray())
            require(cipher.iv.size == 12)
            val stream = file.startWrite()
            try { stream.write(cipher.iv); stream.write(encoded); file.finishWrite(stream) }
            catch (e: Exception) { file.failWrite(stream); throw e }
            true
        } catch (_: Exception) { invalidate(); false }
    }
    fun invalidate(): Boolean = synchronized(lock) {
        // Destroy the decryption key before deleting the file. An old ciphertext
        // left by a failed deletion cannot restore a previous grant.
        try { keyStore().deleteEntry(alias); file.delete(); true } catch (_: Exception) { false }
    }
    companion object { private val lock = Any() }
}
