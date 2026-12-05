package cn.sanchuang.jianqu

/** Navigation copy is shared by all full-screen second-level pages. */
internal object JianquPageNavigation {
    fun backLabel(description: String, parent: String): String =
        when (description) {
            "返回", "返回上一级" -> "返回$parent"
            else -> description
        }

    fun path(parent: String): String =
        if (parent == "桌面") "桌面" else "桌面 › $parent"
}
