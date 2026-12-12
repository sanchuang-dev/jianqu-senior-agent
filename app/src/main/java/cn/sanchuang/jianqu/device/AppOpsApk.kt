package cn.sanchuang.jianqu.device

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import kotlinx.serialization.json.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

internal sealed interface AppOpsDownloadResult {
    data class Verified(val file: File, val target: AppOpsApkTarget): AppOpsDownloadResult
    data class Rejected(val reason: String): AppOpsDownloadResult
    data class WireFailure(val result: AppOpsWire.Result): AppOpsDownloadResult
}

internal class AppOpsApkRejected(val reason: String): Exception(reason)

/** Fixed target from the already validated task; no URL or filename from the server. */
internal data class AppOpsApkTarget(
    val taskId: String, val packageName: String, val versionCode: Long, val versionName: String,
    val sizeBytes: Long, val sha256: String, val signerSha256: String,
    val minSdk: Int, val abis: Set<String>, val selfUpdate: Boolean = false
) {
    companion object {
        fun from(task: JsonObject): AppOpsApkTarget {
            AppOpsWire.validateTask(task)
            val action=task.getValue("action").jsonPrimitive.content
            require(action in setOf("INSTALL","UPDATE","SELF_UPDATE"))
            val self=action=="SELF_UPDATE"
            val name = AppOpsWire.packageOf(task)
            require(if(self) name in setOf("cn.sanchuang.jianqu","cn.sanchuang.jianqu.test") else name!="cn.sanchuang.jianqu" && !name.startsWith("cn.sanchuang.jianqu."))
            val t = task.getValue("target").jsonObject
            return AppOpsApkTarget(AppOpsWire.taskId(task),name,t.getValue("versionCode").jsonPrimitive.long,
                t.getValue("versionName").jsonPrimitive.content,t.getValue("sizeBytes").jsonPrimitive.long,t.getValue("sha256").jsonPrimitive.content,
                t.getValue("signerSha256").jsonPrimitive.content,t.getValue("minSdk").jsonPrimitive.int,
                t.getValue("abis").jsonArray.map { it.jsonPrimitive.content }.toSet(),self)
        }
    }
}

/** Count and hash while copying, without keeping the archive in memory. */
internal object AppOpsApkBytes {
    const val MAX_BYTES = 268435456L
    fun copyVerified(input: InputStream, output: OutputStream, size: Long, hash: String, current: () -> Boolean) {
        require(size in 1..MAX_BYTES && hash.matches(Regex("[a-f0-9]{64}")))
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            if (!current()) throw AppOpsApkRejected("STOP_REQUESTED")
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            count += n
            if (count > size) throw AppOpsApkRejected("INVALID_APK")
            digest.update(buffer,0,n)
            output.write(buffer,0,n)
        }
        if (count != size) throw AppOpsApkRejected("INVALID_APK")
        if (digest.digest().toHex() != hash) throw AppOpsApkRejected("HASH_MISMATCH")
        if (!current()) throw AppOpsApkRejected("STOP_REQUESTED")
    }
    fun ByteArray.toHex() = joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Private, per-credential/per-task staging. No reusable unverified cache. */
internal class AppOpsApkFiles(context: Context, scope: String) {
    private val root = File(context.noBackupFilesDir,"appops-apk-$scope")
    init { require(scope.matches(Regex("[a-f0-9]{64}"))) }
    fun temporary(target: AppOpsApkTarget): File {
        require(parseDeviceUuid(target.taskId) != null)
        if (!root.isDirectory && !root.mkdirs()) throw AppOpsApkRejected("INSUFFICIENT_STORAGE")
        // Reserve room for both the private archive and the native installer session.
        if (StatFs(root.path).availableBytes < target.sizeBytes * 2 + 16L * 1024 * 1024)
            throw AppOpsApkRejected("INSUFFICIENT_STORAGE")
                // Single runner owns the scope; remove only this task's previous unverified downloads.
        root.listFiles()?.filter { it.name.startsWith(target.taskId+"-") && it.name.endsWith(".apk") }
            ?.forEach { if(!it.delete()) throw AppOpsApkRejected("SYSTEM_FAILURE") }
        return try { File.createTempFile(target.taskId+"-", ".apk", root) }
            catch (_: java.io.IOException) { throw AppOpsApkRejected("SYSTEM_FAILURE") }
    }
}

internal object AppOpsArchive {
    fun verify(context: Context, file: File, target: AppOpsApkTarget) {
        if (target.minSdk > Build.VERSION.SDK_INT ||
            target.abis.isNotEmpty() && target.abis.none { it in Build.SUPPORTED_ABIS })
            throw AppOpsApkRejected("INCOMPATIBLE")
        if (file.length() != target.sizeBytes) throw AppOpsApkRejected("INVALID_APK")
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath,if(target.selfUpdate) PackageManager.GET_SIGNING_CERTIFICATES else 0)
            ?: throw AppOpsApkRejected("INVALID_APK")
        val app = info.applicationInfo ?: throw AppOpsApkRejected("INVALID_APK")
        if (info.packageName != target.packageName || (info.packageName == context.packageName) != target.selfUpdate ||
            info.longVersionCode != target.versionCode || info.versionName != target.versionName) throw AppOpsApkRejected("VERSION_CONFLICT")
        if(target.selfUpdate) {
            val signature=info.signingInfo?.apkContentsSigners?.singleOrNull() ?: throw AppOpsApkRejected("SIGNATURE_MISMATCH")
            val digest=with(AppOpsApkBytes) { MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).toHex() }
            val installed=AppOpsPackageInspector.inspect(context,context.packageName)
            if(digest!=target.signerSha256 || digest!=installed.signer) throw AppOpsApkRejected("SIGNATURE_MISMATCH")
        }
        if (app.flags and ApplicationInfo.FLAG_TEST_ONLY != 0 ||
            !info.splitNames.isNullOrEmpty() || app.minSdkVersion != target.minSdk)
            throw AppOpsApkRejected("INVALID_APK")
        val abis = try {
            ZipFile(file).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") == null) throw AppOpsApkRejected("INVALID_APK")
                // The platform rejects a package declaring code when the base DEX is missing.
                if(app.flags and ApplicationInfo.FLAG_HAS_CODE != 0) {
                    val dex=zip.getEntry("classes.dex")
                    if(dex==null || dex.isDirectory || dex.size<=0) throw AppOpsApkRejected("INVALID_APK")
                }
                zip.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("lib/") && it.name.endsWith(".so") }
                    .map { it.name.split('/').also { parts -> if(parts.size != 3) throw AppOpsApkRejected("INVALID_APK") }[1] }
                    .toSet()
            }
        } catch (e: AppOpsApkRejected) { throw e }
          catch (_: Exception) { throw AppOpsApkRejected("INVALID_APK") }
        if (abis != target.abis) throw AppOpsApkRejected("INVALID_APK")
    }
}
