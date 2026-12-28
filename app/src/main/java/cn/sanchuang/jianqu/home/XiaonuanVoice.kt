package cn.sanchuang.jianqu.home

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast

/** The voice app owns its TEST enrollment, audio permission, and session. */
internal object XiaonuanVoice {
    private const val PACKAGE = "cn.jianqu.xiaonuan.voice"
    private const val ACTIVITY = "cn.jianqu.xiaonuan.poc.MainActivity"
    private const val MIN_VERSION = 16L // 0.9.3 releases speech engines on stop.
    private const val UNAVAILABLE = "暂时无法打开小暖，请联系现场人员。"
    private val testSigner = "ca5bb1eacc3335f4eb2bd3e85f8e7c0c6d65f25a40ce5afe60e07198d5d76dab"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun open(activity: Activity) {
        fun notice(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        val pm = activity.packageManager
        try {
            val version = pm.getPackageInfo(PACKAGE, 0).longVersionCode
            val trusted = pm.hasSigningCertificate(PACKAGE, testSigner, PackageManager.CERT_INPUT_SHA256)
            val problem = problem(version, trusted)
            if (problem != null) return notice(problem)

            // A fresh screen in the HOME task. Back or HOME discards it, with no
            // task switch to an earlier standalone conversation and no shared extras.
            activity.startActivity(Intent().setClassName(PACKAGE, ACTIVITY)
                .addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: PackageManager.NameNotFoundException) {
            notice("还没有安装小暖，请联系现场人员安装。")
        } catch (_: ActivityNotFoundException) {
            notice(UNAVAILABLE)
        } catch (_: SecurityException) {
            notice(UNAVAILABLE)
        }
    }

    internal fun problem(version: Long, trusted: Boolean): String? = when {
        !trusted -> "无法确认小暖的来源，请联系现场人员。"
        version < MIN_VERSION -> "小暖需要更新，请联系现场人员。"
        else -> null
    }
}
