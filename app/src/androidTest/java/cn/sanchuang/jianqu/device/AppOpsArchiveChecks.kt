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
        val target = AppOpsApkTarget("00000000-0000-4000-8000-000000000001","com.example.appops08",101,"1.0.1",8538,
            "7223b906fe8d356e3718c059ef52afa8beb9fae42177c32359849ddf5cc984cb",
            "221248e20a09302f3230fe02895cf1ddc7266f8826d4d25a2bbc3d40bb930ccc",30,emptySet())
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
            // The downloaded bytes are already bound by SHA-256; Android decides effective signer.
            AppOpsArchive.verify(context,file,target.copy(signerSha256="0".repeat(64)))
            reject("VERSION_CONFLICT",target.copy(versionCode=102))
            reject("VERSION_CONFLICT",target.copy(packageName="com.example.other"))
            reject("INVALID_APK",target.copy(sizeBytes=8539))
            reject("INCOMPATIBLE",target.copy(minSdk=10000))
            reject("INCOMPATIBLE",target.copy(abis=setOf("not_a_real_abi")))
            // Optional real local APK: never uploaded, launched or installed.
            val real = File(context.noBackupFilesDir,"appops08-arm-negative.apk")
            if(real.exists()) {
                try {
                    val arm=AppOpsApkTarget("00000000-0000-4000-8000-000000000014",
                        "com.jifen.qukan",20826,"2.8.26.0314.1016",10900857,
                        "f7ed6a7d5f08defc838bb361513311f63f07a20b127e751dc136aa12eb1d0b2b",
                        "30b4286ade85e619182c065bc99824eaa0690396550a8e6b50e8382b6b6b2618",
                        14,setOf("armeabi-v7a"))
                    verify("actual x86 device",android.os.Build.SUPPORTED_ABIS.none { it.startsWith("arm") })
                    val actual = try { AppOpsArchive.verify(context,real,arm); "ACCEPTED" }
                        catch(e: AppOpsApkRejected) { e.reason }
                    verify("real ARM APK refused before session",actual=="INCOMPATIBLE")
                    android.util.Log.i("AppOpsArchiveCheck","REAL_ARM_APK_REJECTED_INCOMPATIBLE")
                } finally { real.delete() }
            }
        } finally {
            file.delete()
            fixture.delete()
        }
    }
}
