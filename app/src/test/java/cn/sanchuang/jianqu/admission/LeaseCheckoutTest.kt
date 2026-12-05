package cn.sanchuang.jianqu.admission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeaseCheckoutTest {
    @Test fun rentalNoticeDistinguishesMockTestAndProd() {
        val mock = cn.sanchuang.jianqu.environment.RuntimeEnvironment.MOCK
        val test = cn.sanchuang.jianqu.environment.RuntimeEnvironment.TEST
        val prod = cn.sanchuang.jianqu.environment.RuntimeEnvironment.PROD
        assertEquals("本地开发 · 所有订单与授权均为模拟", rentalEnvironmentNotice(mock))
        assertEquals("TEST · 订单与租约由服务端记录，模拟支付不产生真实扣款", rentalEnvironmentNotice(test))
        assertEquals(null, rentalEnvironmentNotice(prod))
        assertEquals(null, rentalEnvironmentNotice(null))
    }

    @Test fun phasesMarkBusyAndFinishedFactsSeparately() {
        assertTrue(CheckoutPhase.CREATING.busy)
        assertTrue(CheckoutPhase.CONFIRMING.busy)
        assertFalse(CheckoutPhase.PENDING.busy)
        assertTrue(CheckoutPhase.FULFILLED.finished)
        assertTrue(CheckoutPhase.PAYMENT_EXCEPTION.finished)
        assertFalse(CheckoutPhase.PENDING.finished)
    }

    @Test fun onlySimulatedCheckoutAllowsExplicitProviderSimulation() {
        // The interface exposes no amount or status setter; a UI can only ask the
        // server-side TEST provider to settle the intent it already created.
        val methods = LeaseCheckout::class.java.methods.map { it.name }.toSet()
        assertTrue("simulate" in methods)
        assertFalse("confirmPaid" in methods)
        assertFalse("setPaid" in methods)
    }
}
