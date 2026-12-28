package cn.sanchuang.jianqu.home

import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CompanionEntryTest {
    @Test fun routesByCurrentEnvironment() {
        assertEquals(CompanionEntry.PROTOTYPE, CompanionEntry.resolve(null, true))
        assertEquals(CompanionEntry.PROTOTYPE, CompanionEntry.resolve(RuntimeEnvironment.MOCK, true))
        assertEquals(CompanionEntry.TEST_VOICE, CompanionEntry.resolve(RuntimeEnvironment.TEST, false))
        assertEquals(CompanionEntry.UNAVAILABLE, CompanionEntry.resolve(RuntimeEnvironment.PROD, false))
    }

    @Test fun unavailableNeverFallsBackToDemo() {
        assertEquals(CompanionEntry.UNAVAILABLE, CompanionEntry.resolve(null, false))
        assertEquals(CompanionEntry.UNAVAILABLE, CompanionEntry.resolve(RuntimeEnvironment.PROD, true))
        assertEquals(CompanionEntry.TEST_VOICE, CompanionEntry.resolve(RuntimeEnvironment.TEST, true))
    }

    @Test fun onlyTrustedAppWithStopReleaseIsEligible() {
        assertNotNull(XiaonuanVoice.problem(15, true))
        assertNotNull(XiaonuanVoice.problem(16, false))
        assertNotNull(XiaonuanVoice.problem(99, false))
        assertNull(XiaonuanVoice.problem(16, true))
        assertNull(XiaonuanVoice.problem(17, true))
    }
}
