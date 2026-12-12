package cn.sanchuang.jianqu.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.sanchuang.jianqu.device.LauncherUpgradePolicy.Decision

class LauncherUpgradePolicyTest {
    private fun decide(from: String, to: String, force: Boolean = false, test: Boolean = false,
                       currentCode: Long = 10190, targetCode: Long = 10191) =
        LauncherUpgradePolicy.decide(from, currentCode, to, targetCode, test, force)

    @Test fun patchIncrementIsSilent() {
        assertEquals(Decision.SILENT_PATCH, decide("0.2.2", "0.2.3"))
        assertEquals(Decision.SILENT_PATCH, decide("0.2.9", "0.2.10"))
    }

    @Test fun minorAndMajorRequirePrompt() {
        assertEquals(Decision.REQUIRED_PROMPT, decide("0.2.3", "0.3.0"))
        assertEquals(Decision.REQUIRED_PROMPT, decide("0.9.0", "1.0.0"))
        assertEquals(Decision.REQUIRED_PROMPT, decide("0.2.3", "0.2.3"))
    }

    @Test fun securityPatchOverrideRequiresPrompt() {
        assertEquals(Decision.REQUIRED_PROMPT, decide("0.2.2", "0.2.3", force = true))
    }

    @Test fun testSuffixIsEnvironmentScoped() {
        assertEquals(Decision.SILENT_PATCH, decide("0.2.2-test", "0.2.3-test", test = true))
        assertEquals(Decision.REQUIRED_PROMPT, decide("0.2.2-test", "0.3.0-test", test = true))
        assertEquals(Decision.REJECT_VERSION, decide("0.2.2", "0.2.3-test"))
        assertEquals(Decision.REJECT_VERSION, decide("0.2.2-test", "0.2.3", test = true))
    }

    @Test fun oldProcessCannotAttestReplacement() {
        assertFalse(LauncherUpgradePolicy.runningReplacement(10190,10190,10191,10191))
        assertFalse(LauncherUpgradePolicy.runningReplacement(null,10191,10191,10191))
        assertFalse(LauncherUpgradePolicy.runningReplacement(10191,10191,10191,10191))
        assertFalse(LauncherUpgradePolicy.runningReplacement(10190,10191,10190,10191))
        assertTrue(LauncherUpgradePolicy.runningReplacement(10190,10191,10191,10191))
    }

    @Test fun promptAndIdleAreSeparateFromSafety() {
        assertFalse(LauncherUpgradePolicy.maySubmit(Decision.SILENT_PATCH,true,false,false))
        assertTrue(LauncherUpgradePolicy.maySubmit(Decision.SILENT_PATCH,true,true,false))
        assertFalse(LauncherUpgradePolicy.maySubmit(Decision.REQUIRED_PROMPT,true,true,false))
        assertTrue(LauncherUpgradePolicy.maySubmit(Decision.REQUIRED_PROMPT,true,false,true))
        assertFalse(LauncherUpgradePolicy.maySubmit(Decision.REQUIRED_PROMPT,false,true,true))
        assertFalse(LauncherUpgradePolicy.maySubmit(Decision.SILENT_PATCH,false,true,true))
        assertFalse(LauncherUpgradePolicy.maySubmit(Decision.REJECT_VERSION,true,true,true))
    }

    @Test fun invalidOrDowngradedVersionsCannotInstall() {
        for (target in listOf("0.2", "0.2.03", "0.2.1", "0.2.3-local", "0.2.999999999999999999999999"))
            assertEquals(Decision.REJECT_VERSION, decide("0.2.2", target))
        assertEquals(Decision.REJECT_VERSION, decide("0.2.2", "0.2.3", targetCode = 10190))
        assertEquals(Decision.REJECT_VERSION, decide("0.2.2", "0.2.3", targetCode = 10189))
        assertEquals(Decision.REJECT_VERSION, decide("0.2.2", "0.2.3", targetCode = 2100000001))
    }
}
