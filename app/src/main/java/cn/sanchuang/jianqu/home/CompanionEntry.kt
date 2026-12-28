package cn.sanchuang.jianqu.home

import cn.sanchuang.jianqu.environment.RuntimeEnvironment

/** HOME admission is checked by the activity before dispatch. */
internal enum class CompanionEntry(val description: String, val about: String) {
    PROTOTYPE("小暖，进入本地模拟陪伴交互", "当前为预览版本，小暖与租赁尚未接入真实服务。"),
    TEST_VOICE("小暖，打开语音对话", "小暖使用独立的测试应用。进入后，点一下说话。"),
    UNAVAILABLE("小暖，服务暂未开放", "小暖服务暂未开放。");

    companion object {
        fun resolve(environment: RuntimeEnvironment?, allowsPrototype: Boolean) = when {
            environment == RuntimeEnvironment.TEST -> TEST_VOICE
            environment == RuntimeEnvironment.PROD -> UNAVAILABLE
            allowsPrototype -> PROTOTYPE
            else -> UNAVAILABLE
        }
    }
}
