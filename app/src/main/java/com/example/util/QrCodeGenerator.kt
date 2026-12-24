package com.example.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object QrCodeGenerator {

    fun buildWifiPayload(ssid: String, password: String, security: String = "WPA"): String {
        val sec = when {
            password.isBlank() || security.equals("nopass", ignoreCase = true) -> "nopass"
            security.contains("WEP", ignoreCase = true) -> "WEP"
            else -> "WPA"
        }
        val escapedSsid = escapeWifiField(ssid.trim())
        val escapedPass = escapeWifiField(password)
        return if (sec == "nopass") {
            "WIFI:T:nopass;S:$escapedSsid;;"
        } else {
            "WIFI:T:$sec;S:$escapedSsid;P:$escapedPass;;"
        }
    }

    fun generateBitmap(content: String, sizePx: Int = 512): Bitmap? {
        if (content.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }

    private fun escapeWifiField(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace(":", "\\:")
            .replace("\"", "\\\"")
    }
}
