package cn.sanchuang.jianqu.device

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativePaymentQrTest {
    @Test fun exactServerPayloadRoundTrips() {
        // Offline fixture only; not a payable WeChat order.
        val value = "weixin://wxpay/bizpayurl?pr=fixture-native"
        val matrix = nativePaymentQr(value, 220)!!
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val source = RGBLuminanceSource(matrix.width, matrix.height, pixels)
        assertEquals(value, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
    }

    @Test fun rejectsOtherSchemesAndEmptyOrOversizedCodes() {
        assertNull(nativePaymentQr("https://example.com", 220))
        assertNull(nativePaymentQr("weixin://wxpay/bizpayurl?", 220))
        assertNull(nativePaymentQr("weixin://wxpay/bizpayurl?pr=x y", 220))
        assertNull(nativePaymentQr("weixin://wxpay/bizpayurl?pr=" + "x".repeat(2048), 220))
    }
}
