package cn.sanchuang.jianqu.device

import android.content.Context
import cn.sanchuang.jianqu.environment.*
import kotlinx.serialization.json.*
import java.io.File

/** Real system session staging; never manufactures a BCM permit or calls commit. */
internal object AppOpsNativeChecks {
    fun run(context: Context, ownerExpected: Boolean, verify: (String,Boolean)->Unit) {
        verify("dedicated DEV package",BuildEnvironment.policy.identity==BuildIdentity.DEV &&
            context.packageName.endsWith(".appops08check") &&
            DeviceBinding.from(BuildEnvironment.policy,RuntimeEnvironment.TEST)?.origin=="https://appops08-isolated.example.invalid")
        val scope="9".repeat(64)
        val native=AppOpsNative(context,scope)
        verify("actual owner state",native.owner()==ownerExpected)
        verify("own package protected",native.inspect(context.packageName).protected)
        verify("system package protected",native.inspect("android").protected)
        verify("fixture conclusively absent",native.inspect("com.example.appops08").state=="ABSENT")
        if(!ownerExpected) return
        val target=AppOpsApkTarget("00000000-0000-4000-8000-000000000011","com.example.appops08",101,"1.0.1",8538,
            "7223b906fe8d356e3718c059ef52afa8beb9fae42177c32359849ddf5cc984cb",
            "221248e20a09302f3230fe02895cf1ddc7266f8826d4d25a2bbc3d40bb930ccc",30,emptySet())
        val task=AppOpsWire.parseObject("""{"taskId":"${target.taskId}","action":"INSTALL","appId":"00000000-0000-4000-8000-000000000012","packageName":"${target.packageName}","versionId":"00000000-0000-4000-8000-000000000013","target":{"versionCode":101,"versionName":"1.0.1","sizeBytes":8538,"sha256":"${target.sha256}","signerSha256":"${target.signerSha256}","minSdk":30,"abis":[]},"expectedInstalledVersionCode":null,"expectedSignerSha256":null,"status":"READY","stopRequested":false,"lastEventSeq":2,"createdAt":100,"updatedAt":200}""")
        val fixture=File(context.noBackupFilesDir,"appops08-fixture.apk")
        val journal=AppOpsJournal(AtomicAppOpsStorage(context,scope),scope)
        verify("fresh isolated journal",journal.load()==null)
        journal.accept(task)
        var session:Int?=null
        try {
            AppOpsArchive.verify(context,fixture,target)
            session=native.prepare(AppOpsDownloadResult.Verified(fixture,target),{true}) { id ->
                session=id
                journal.prepareSession(id)
            }
            val persisted=AppOpsJournal(AtomicAppOpsStorage(context,scope),scope).load()!!
            verify("session persisted before commit",persisted.sessionId==session && !persisted.submitIntent)
            val actual=context.packageManager.packageInstaller.getSessionInfo(session!!)
            verify("actual unsealed native session",actual!=null && !actual.isSealed && actual.appPackageName==target.packageName)
            native.abandonUnsubmitted(session!!)
            verify("native session abandoned",context.packageManager.packageInstaller.getSessionInfo(session!!)==null)
            journal.clearPreparedSession()
            verify("no installation",native.inspect(target.packageName).state=="ABSENT")
            android.util.Log.i("AppOpsNativeCheck","NATIVE_SESSION_PREPARE_PASS id="+session)
        } finally {
            session?.let(native::abandonUnsubmitted)
            AtomicAppOpsStorage(context,scope).clear()
            fixture.delete()
        }
    }
}
