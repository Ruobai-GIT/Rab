package dev.m0browser.scan

import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import androidx.annotation.Keep
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.m0browser.browser.AppLinks
import dev.m0browser.browser.NavigationSecurityPolicy
import java.nio.ByteBuffer

/** One instance per camera analyzer or image import. No frames, results or URLs go to disk. */
@Keep
internal class QrReader {
    private var y = ByteArray(0)
    private val reader = QRCodeReader()

    // YUV_420_888 has one byte per luma pixel, but rows may contain padding. Read only
    // the visible crop. Orientation is handled by ZXing's QR finder patterns.
    fun readFrame(buffer: ByteBuffer, rowStride: Int, crop: Rect): String? {
        val width = crop.width()
        val height = crop.height()
        if (crop.isEmpty || crop.left < 0 || crop.top < 0 || crop.right > rowStride) return null
        val data = buffer.duplicate()
        val base = data.position()
        if ((crop.bottom - 1L) * rowStride + crop.right > data.remaining()) return null
        if (y.size != width * height) y = ByteArray(width * height)
        for (row in 0 until height) {
            data.position(base + (crop.top + row) * rowStride + crop.left)
            data.get(y, row * width, width)
        }
        return decode(PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false))
    }

    fun readImage(resolver: ContentResolver, uri: Uri): String? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        val source = ImageDecoder.createSource(resolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (w, h) = info.size.run { width to height }
            val scale = 1440.0 / maxOf(w, h)
            if (scale < 1) decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
        }
        return try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            // Transparent PNGs often have black modules on an empty background.
            // ZXing reads only RGB, so transparent black would hide the whole code.
            if (bitmap.hasAlpha()) for (i in pixels.indices) {
                if ((pixels[i] ushr 24) < 128) pixels[i] = -1
            }
            decode(RGBLuminanceSource(bitmap.width, bitmap.height, pixels))
        } finally {
            bitmap.recycle()
        }
    }

    private fun decode(source: LuminanceSource): String? {
        fun read(input: LuminanceSource): String? = try {
            reader.decode(BinaryBitmap(HybridBinarizer(input))).text.takeIf { it.isNotBlank() }
        } catch (_: ReaderException) {
            null // A camera frame usually contains no decodable QR code.
        }
        return read(source) ?: read(source.invert())
    }
}

// Do not route arbitrary QR text through address-bar guessing or an external intent.
internal fun confirmedWebCandidate(text: String): String? {
    val address = text.trim()
    if (!NavigationSecurityPolicy.isWebUrl(address) || address.any { it.category == CharCategory.FORMAT }) return null
    return AppLinks.parse(address)?.webUrl
}
