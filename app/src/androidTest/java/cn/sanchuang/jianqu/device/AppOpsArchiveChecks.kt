package cn.sanchuang.jianqu.device

import android.content.Context
import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.BuildIdentity
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import java.io.File

/** Explicit isolated test only. Fixture is the same inert signed BCM upload sample;
 * the operator stages it in the dedicated test package's no_backup directory. */
internal object AppOpsArchiveChecks {
    fun run(context: Context, verify: (String,Boolean)->Unit) {
        verify("isolated DEV archive test",BuildEnvironment.policy.identity==BuildIdentity.DEV &&
            context.packageName.endsWith(".appops08check") &&
            DeviceBinding.from(BuildEnvironment.policy,RuntimeEnvironment.TEST)?.origin=="https://appops08-isolated.example.invalid")
        val fixture = File(context.noBackupFilesDir,"appops08-fixture.apk")
        val target = AppOpsApkTarget("00000000-0000-4000-8000-000000000001","com.example.appops",101,"1.0.1",8536,
            "3a55c943bd7d0a33efd2c724392ac0774c30450d01659cbb40f48ed2150b2557",
            "8cf874a66d261d97c8ce64dbc1afc82ce06aea29ecec2248a43340e2412bbe99",30,emptySet())
        val scope = "8".repeat(64)
        val file = AppOpsApkFiles(context,scope).temporary(target)
        try {
            fixture.inputStream().use { input -> file.outputStream().use { output ->
                AppOpsApkBytes.copyVerified(input,output,target.sizeBytes,target.sha256){true}
            } }
            AppOpsArchive.verify(context,file,target)
            fun reject(expected: String, wrong: AppOpsApkTarget) {
                val actual = try { AppOpsArchive.verify(context,file,wrong); "ACCEPTED" }
                    catch(e: AppOpsApkRejected) { e.reason }
                verify("reject "+expected,actual==expected)
            }
            reject("SIGNATURE_MISMATCH",target.copy(signerSha256="0".repeat(64)))
            reject("VERSION_CONFLICT",target.copy(versionCode=102))
            reject("VERSION_CONFLICT",target.copy(packageName="com.example.other"))
            reject("INVALID_APK",target.copy(sizeBytes=8537))
            reject("INCOMPATIBLE",target.copy(minSdk=10000))
            reject("INCOMPATIBLE",target.copy(abis=setOf("not_a_real_abi")))
        } finally {
            file.delete()
            fixture.delete()
        }
    }
}
