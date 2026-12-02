package com.muedsa.plugscape.ui.components

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

internal actual fun encodeQrCode(data: String): List<BooleanArray> {
    val matrix = QRCodeWriter().encode(
        data, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"),
    )
    return List(matrix.height) { row -> BooleanArray(matrix.width) { col -> matrix[col, row] } }
}
