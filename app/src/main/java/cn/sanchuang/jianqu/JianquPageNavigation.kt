package cn.sanchuang.jianqu

/** Navigation copy is shared by all full-screen second-level pages. */
internal object JianquPageNavigation {
    fun backLabel(description: String, parent: String): String =
        when (description) {
            "返回", "返回上一级" -> "返回$parent"
            else -> description
        }

    fun path(vararg ancestors: String): String =
        (listOf("桌面") + ancestors.filter { it.isNotBlank() && it != "桌面" })
            .joinToString(" › ")
}
