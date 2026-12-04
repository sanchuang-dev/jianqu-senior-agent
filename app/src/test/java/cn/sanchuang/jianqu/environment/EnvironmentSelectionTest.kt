package cn.sanchuang.jianqu.environment

import org.junit.Assert.*
import org.junit.Test

class EnvironmentSelectionTest {
    private fun policy(identity: BuildIdentity = BuildIdentity.DEV) =
        EnvironmentPolicy(identity, "https://test.example.invalid", "https://prod.example.invalid")

    @Test fun restoresOnlyLegalSelection() {
        assertEquals(RuntimeEnvironment.MOCK, EnvironmentSelection(policy(), null).environment)
        assertEquals(RuntimeEnvironment.TEST, EnvironmentSelection(policy(), "TEST").environment)
        val invalid = EnvironmentSelection(policy(), "arbitrary-url")
        assertTrue(invalid.invalidSavedSelection)
        assertEquals(RuntimeEnvironment.MOCK, invalid.environment)
        assertEquals(RuntimeEnvironment.TEST, EnvironmentSelection(policy(BuildIdentity.TEST), "MOCK").environment)
        assertEquals(RuntimeEnvironment.PROD, EnvironmentSelection(policy(BuildIdentity.PROD), "TEST").environment)
        assertNull(EnvironmentSelection(policy(BuildIdentity.PREVIEW), "MOCK").environment)
    }

    @Test fun rejectsPendingMissingInvalidAndFixed() {
        val state = EnvironmentSelection(EnvironmentPolicy(BuildIdentity.DEV, "", "http://example.invalid"), null)
        assertNotNull(state.rejection(RuntimeEnvironment.TEST, false))
        assertNotNull(state.rejection(RuntimeEnvironment.PROD, false))
        assertFalse(state.switch(RuntimeEnvironment.TEST, false))
        assertEquals(0L, state.generation)
        val allowed = EnvironmentSelection(policy(), null)
        assertFalse(allowed.switch(RuntimeEnvironment.TEST, true))
        val fixed = EnvironmentSelection(policy(BuildIdentity.TEST), "MOCK")
        assertFalse(fixed.switch(RuntimeEnvironment.PROD, false))
        assertEquals(RuntimeEnvironment.TEST, fixed.environment)
    }

    @Test fun changesNamespaceAndRejectsOldGenerationEvenWhenReturning() {
        val state = EnvironmentSelection(policy(), null)
        assertEquals("mock_orders", state.namespace("orders"))
        assertTrue(state.owns(0, RuntimeEnvironment.MOCK))
        assertTrue(state.switch(RuntimeEnvironment.TEST, false))
        assertEquals("test_orders", state.namespace("orders"))
        assertFalse(state.owns(0, RuntimeEnvironment.MOCK))
        assertTrue(state.owns(1, RuntimeEnvironment.TEST))
        assertTrue(state.switch(RuntimeEnvironment.MOCK, false))
        assertFalse(state.owns(0, RuntimeEnvironment.MOCK))
        assertTrue(state.owns(2, RuntimeEnvironment.MOCK))
    }
}
