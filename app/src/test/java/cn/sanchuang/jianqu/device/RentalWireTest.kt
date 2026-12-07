package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.BuildIdentity
import cn.sanchuang.jianqu.environment.EnvironmentPolicy
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RentalWireTest {
    private val binding = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.TEST, "https://test.example.com/", ""), RuntimeEnvironment.TEST)!!
    private val deviceId = "00000000-0000-4000-8000-000000000002"
    private val credential = DeviceCredential.parse(binding, deviceId, "A".repeat(43))!!
    private val requestId = "00000000-0000-4000-8000-000000000003"

    private fun orderBody(codeUrl: String? = null, fulfillment: String = "pending", payment: String = "pending", order: String = "open") = """
        {"orderId":"00000000-0000-4000-8000-000000000010","deviceId":"$deviceId","deviceAssetCode":"RENT-01","deviceDisplayName":"测试设备",
         "planId":"00000000-0000-4000-8000-000000000011","planName":"测试月租","planVersion":1,"termMonths":1,"amountCents":18000,
         "currency":"CNY","orderState":"$order","paymentState":"$payment","fulfillmentState":"$fulfillment","expiresAt":1796368000000,
         "createdAt":1796367000000,"updatedAt":1796367000000,"paidAt":null,"fulfilledAt":null,"closedAt":null,
         "lease":null,"payment":{"intentId":"00000000-0000-4000-8000-000000000012","channel":"simulated_test","simulated":true,
         "state":"pending","codeUrl":${if (codeUrl == null) "null" else "\"$codeUrl\""},"expiresAt":1796368000000,"succeededAt":null}}
    """.trimIndent()

    @Test fun acceptsOnlyServerShapedSimulatedOrder() {
        val result = RentalWire.order(credential, 201, requestId, true, true, null, orderBody())
        assertTrue(result is RentalResult.Success)
        val value = (result as RentalResult.Success).value
        assertEquals(18000, value.amountCents)
        assertEquals("RENT-01", value.deviceAssetCode)
        assertEquals(true, value.payment?.simulated)
    }

    @Test fun rejectsScannableCodeFromSimulatedChannel() {
        val result = RentalWire.order(credential, 201, requestId, true, true, null, orderBody(codeUrl = "weixin://wxpay/bizpayurl?pr=x"))
        assertTrue(result is RentalResult.Failure)
        assertEquals(RentalFailure.RESPONSE, (result as RentalResult.Failure).reason)
    }

    private fun nativeBody(codeUrl: String? = "weixin://wxpay/bizpayurl?pr=fixture",
                           provider: String = "payable", simulated: Boolean = false): String =
        orderBody(codeUrl = codeUrl)
            .replace("\"channel\":\"simulated_test\",\"simulated\":true", "\"channel\":\"wechat_native\",\"simulated\":$simulated,\"providerState\":\"$provider\"")

    @Test fun nativeCodeRequiresPayableUnpaidOrder() {
        val result = RentalWire.order(credential, 201, requestId, true, true, null, nativeBody())
        assertTrue(result is RentalResult.Success)
        val payment = (result as RentalResult.Success).value.payment!!
        assertEquals(false, payment.simulated)
        assertEquals("weixin://wxpay/bizpayurl?pr=fixture", payment.codeUrl)
        assertEquals("payable", payment.providerState)
        assertTrue(RentalWire.order(credential, 200, requestId, true, true, null, nativeBody(null, "uncertain")) is RentalResult.Success)
        for (body in listOf(nativeBody(provider = "uncertain"), nativeBody(simulated = true),
            nativeBody("https://example.com/fake"), nativeBody("weixin://wxpay/bizpayurl?pr=x y"),
            nativeBody().replace("\"paymentState\":\"pending\"", "\"paymentState\":\"paid\""),
            nativeBody().replace("\"orderState\":\"open\"", "\"orderState\":\"closed\""))) {
            assertTrue(RentalWire.order(credential, 200, requestId, true, true, null, body) is RentalResult.Failure)
        }
    }

    @Test fun rejectsAnotherDevicesOrderAndMissingNoStore() {
        val other = DeviceCredential.parse(binding, "00000000-0000-4000-8000-000000000099", "B".repeat(43))!!
        assertTrue(RentalWire.order(other, 201, requestId, true, true, null, orderBody()) is RentalResult.Failure)
        assertTrue(RentalWire.order(credential, 201, requestId, false, true, null, orderBody()) is RentalResult.Failure)
    }

    @Test fun mapsDefinedErrorsAndRetryAfter() {
        val conflict = """{"error":{"code":"order_not_payable","message":"Order not payable","requestId":"$requestId"}}"""
        assertEquals(RentalFailure.CONFLICT, (RentalWire.order(credential, 409, requestId, true, true, null, conflict) as RentalResult.Failure).reason)
        val limited = """{"error":{"code":"rate_limited","message":"Too many requests","requestId":"$requestId"}}"""
        val result = RentalWire.order(credential, 429, requestId, true, true, "7", limited)
        assertEquals(RentalFailure.LIMITED, (result as RentalResult.Failure).reason)
        assertEquals(7L, result.retrySeconds)
    }
}
