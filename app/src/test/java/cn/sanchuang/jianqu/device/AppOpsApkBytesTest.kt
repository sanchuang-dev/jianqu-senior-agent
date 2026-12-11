package cn.sanchuang.jianqu.device

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class AppOpsApkBytesTest {
    private val bytes = ByteArray(150000) { (it % 251).toByte() }
    private val hash = with(AppOpsApkBytes) { MessageDigest.getInstance("SHA-256").digest(bytes).toHex() }
    private fun copy(data: ByteArray = bytes, length: Long = bytes.size.toLong(), digest: String = hash, current: () -> Boolean = {true}): ByteArray {
        val out = ByteArrayOutputStream()
        AppOpsApkBytes.copyVerified(ByteArrayInputStream(data),out,length,digest,current)
        return out.toByteArray()
    }
    private fun rejects(reason: String, block: () -> Unit) {
        try { block(); fail("expected "+reason) }
        catch(e: AppOpsApkRejected) { assertEquals(reason,e.reason) }
    }
    @Test fun streamsExactBytes() { assertArrayEquals(bytes,copy()) }
    @Test fun rejectsTruncationAndExtraBytes() {
        rejects("INVALID_APK") { copy(length=bytes.size.toLong()+1) }
        rejects("INVALID_APK") { copy(length=bytes.size.toLong()-1) }
    }
    @Test fun rejectsTamperingAndCancellation() {
        val changed = bytes.clone().apply { this[0]=1 }
        rejects("HASH_MISMATCH") { copy(data=changed) }
        var calls=0
        rejects("STOP_REQUESTED") { copy(current={++calls < 2}) }
    }
    @Test fun rejectsOversizeBeforeCopy() {
        try { copy(length=AppOpsApkBytes.MAX_BYTES+1); fail("oversize") }
        catch(_: IllegalArgumentException) {}
    }
}
