package com.muedsa.plugscape.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.floor

internal expect fun encodeQrCode(data: String): List<BooleanArray>

/** 用整像素绘制二维码区块，保留编码器提供的留白，方便 TV 上扫码。 */
@Composable
internal fun QrCode(data: String, description: String) {
    val rows = remember(data) { runCatching { encodeQrCode(data) }.getOrNull() }
    if (rows.isNullOrEmpty()) {
        Text("二维码无法生成")
        return
    }
    Canvas(Modifier.size(224.dp).semantics { contentDescription = description }) {
        val moduleSize = floor(size.minDimension / rows.size)
        if (moduleSize < 1f) return@Canvas
        val extent = moduleSize * rows.size
        val x = floor((size.width - extent) / 2f)
        val y = floor((size.height - extent) / 2f)
        drawRect(Color.White)
        rows.forEachIndexed { row, modules ->
            modules.forEachIndexed { col, dark ->
                if (dark) {
                    drawRect(
                        Color.Black,
                        topLeft = Offset(x + col * moduleSize, y + row * moduleSize),
                        size = Size(moduleSize, moduleSize),
                    )
                }
            }
        }
    }
}
