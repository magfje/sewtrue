package app.truesize.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

// iOS has no wallpaper colours: always the brand palette.
@Composable
actual fun platformDynamicColors(dark: Boolean): ColorScheme? = null

actual fun pixelsToImageBitmap(pixels: IntArray, width: Int, height: Int): ImageBitmap {
    val bytes = ByteArray(pixels.size * 4)
    for (i in pixels.indices) {
        val c = pixels[i]
        // Skia N32 on iOS is BGRA little-endian.
        bytes[i * 4] = c.toByte()
        bytes[i * 4 + 1] = (c shr 8).toByte()
        bytes[i * 4 + 2] = (c shr 16).toByte()
        bytes[i * 4 + 3] = (c ushr 24).toByte()
    }
    return Image.makeRaster(ImageInfo.makeN32(width, height, ColorAlphaType.OPAQUE), bytes, width * 4).toComposeImageBitmap()
}
