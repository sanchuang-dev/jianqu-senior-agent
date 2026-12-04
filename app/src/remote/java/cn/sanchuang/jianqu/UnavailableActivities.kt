package cn.sanchuang.jianqu

import android.app.Activity
import android.os.Bundle
import android.widget.Toast

/** Fixed remote packages contain no writable legacy business prototype. */
abstract class UnavailableActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Toast.makeText(this, "服务尚未接入，请联系现场人员或设备提供方", Toast.LENGTH_LONG).show()
        finish()
    }
}
class DemoActivity : UnavailableActivity() {
    companion object { const val EXTRA_OPEN_CHAT = "cn.sanchuang.jianqu.extra.OPEN_CHAT" }
}
class ContentGalleryActivity : UnavailableActivity() {
    companion object {
        const val EXTRA_SECTION = "section"
        const val ALBUM = "album"
        const val VIDEO = "video"
        const val MUSIC = "music"
        const val HEALTH = "health"
        const val NEWS = "news"
    }
}
class FamilyCallActivity : UnavailableActivity()
class HealthCenterActivity : UnavailableActivity()
class StorefrontActivity : UnavailableActivity()
class SosActivity : UnavailableActivity()
