package cn.sanchuang.jianqu.device

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal fun isNativePaymentCode(value: String): Boolean =
    value.length in 1..2048 && value.startsWith("weixin://wxpay/bizpayurl?") &&
        value.length > "weixin://wxpay/bizpayurl?".length && value.none { it.isWhitespace() || it.isISOControl() }

/** Encode only the server-owned Native payload; never invent a payment address. */
internal fun nativePaymentQr(value: String, pixels: Int): BitMatrix? {
    if (!isNativePaymentCode(value) || pixels !in 128..2048) return null
    return try {
        QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, pixels, pixels,
            mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.CHARACTER_SET to "UTF-8")).takeIf { it.width == pixels && it.height == pixels }
    } catch (_: com.google.zxing.WriterException) { null }
      catch (_: IllegalArgumentException) { null }
}
