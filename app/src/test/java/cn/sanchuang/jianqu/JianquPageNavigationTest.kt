package cn.sanchuang.jianqu

import org.junit.Assert.assertEquals
import org.junit.Test

class JianquPageNavigationTest {
    @Test
    fun rootPageOmitsVisualDesktopButKeepsReturnDescription() {
        assertEquals("返回桌面", JianquPageNavigation.backLabel("返回桌面", "桌面"))
        assertEquals("", JianquPageNavigation.path("桌面"))
    }

    @Test
    fun detailPageShowsItsActualParent() {
        assertEquals("返回内容详情", JianquPageNavigation.backLabel("返回上一级", "内容详情"))
        assertEquals("内容详情", JianquPageNavigation.path("内容详情"))
        assertEquals("返回家人通话", JianquPageNavigation.backLabel("返回", "家人通话"))
        assertEquals("影视节目 › 内容详情",
            JianquPageNavigation.path("影视节目", "内容详情"))
        assertEquals("家人通话 › 演示家人列表",
            JianquPageNavigation.path("家人通话", "演示家人列表"))
    }

    @Test
    fun explicitSafetyReturnIsNotOverridden() {
        assertEquals("返回桌面", JianquPageNavigation.backLabel("返回桌面", "家人通话"))
        assertEquals("关闭搜索", JianquPageNavigation.backLabel("关闭搜索", "桌面"))
    }
}
