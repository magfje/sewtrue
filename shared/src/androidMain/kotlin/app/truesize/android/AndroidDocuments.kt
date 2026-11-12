package app.truesize.android

import app.truesize.i18n.tr
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import app.truesize.paper.SizeMm
import app.truesize.print.DocumentLoader
import app.truesize.print.DocumentRef
import app.truesize.print.ImageInfo
import app.truesize.render.DocumentSource
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfiumCore
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Renders PDF pages with PDFium (BSD licence). */
class PdfiumDocumentSource(private val doc: PdfDocument) : DocumentSource {
    override val pageCount: Int = doc.getPageCount()
    private val sizes = HashMap<Int, SizeMm>()
    private var bitmap: Bitmap? = null

    override fun pageSize(index: Int): SizeMm = sizes.getOrPut(index) {
        doc.openPage(index).use { page ->
            // At 7200 "dpi" the size comes back in hundredths of a point, after the page's /Rotate.
            val s = page.getPageSize(7200)
            SizeMm.fromPoints(s.width / 100.0, s.height / 100.0)
        }
    }

    override fun render(index: Int, widthPx: Int, heightPx: Int, pxPerMmX: Double, pxPerMmY: Double, originX: Double, originY: Double): IntArray {
        val size = pageSize(index)
        val bmp = bitmap?.takeIf { it.width == widthPx && it.height == heightPx }
            ?: Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
        bmp.eraseColor(Color.WHITE)
        val drawW = (size.width * pxPerMmX).roundToInt().coerceAtLeast(1)
        val drawH = (size.height * pxPerMmY).roundToInt().coerceAtLeast(1)
        doc.openPage(index).use { page ->
            page.renderPageBitmap(
                bmp,
                originX.roundToInt(), originY.roundToInt(), drawW, drawH,
                renderAnnot = true, textMask = false,
                canvasColor = Color.WHITE, pageBackgroundColor = Color.WHITE,
            )
        }
        val out = IntArray(widthPx * heightPx)
        bmp.getPixels(out, 0, widthPx, 0, 0, widthPx, heightPx)
        return out
    }

    override fun close() {
        bitmap?.recycle()
        bitmap = null
        doc.close()
    }
}

/** A picture with a physical width chosen by the person. */
class ImageDocumentSource(private val image: Bitmap, widthMm: Double) : DocumentSource {
    private val size = SizeMm(widthMm, widthMm * image.height / image.width)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    override val pageCount = 1
    override fun pageSize(index: Int) = size

    override fun render(index: Int, widthPx: Int, heightPx: Int, pxPerMmX: Double, pxPerMmY: Double, originX: Double, originY: Double): IntArray {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val canvas = Canvas(bmp)
        val m = Matrix()
        m.setScale((size.width * pxPerMmX / image.width).toFloat(), (size.height * pxPerMmY / image.height).toFloat())
        m.postTranslate(originX.toFloat(), originY.toFloat())
        canvas.drawBitmap(image, m, paint)
        val out = IntArray(widthPx * heightPx)
        bmp.getPixels(out, 0, widthPx, 0, 0, widthPx, heightPx)
        bmp.recycle()
        // Transparent areas of PNGs become white paper.
        for (i in out.indices) {
            val a = out[i] ushr 24
            if (a < 255) {
                val inv = 255 - a
                val r = ((out[i] shr 16) and 0xFF) * a / 255 + inv
                val g = ((out[i] shr 8) and 0xFF) * a / 255 + inv
                val b = (out[i] and 0xFF) * a / 255 + inv
                out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    override fun close() = image.recycle()
}

class AndroidDocumentLoader(private val context: Context) : DocumentLoader {
    private val pdfium by lazy { PdfiumCore(context) }

    override val tempDir: String get() = context.cacheDir.absolutePath

    override suspend fun readBytes(ref: DocumentRef): ByteArray = withContext(Dispatchers.IO) {
        val uri = Uri.parse(ref.uri)
        try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException(tr("Couldn't open {0}.", ref.name))
        } catch (e: SecurityException) {
            throw IllegalStateException(tr("We weren't allowed to open {0}. Try \"Pick your pattern\" and choose the file there.", ref.name))
        } catch (e: java.io.FileNotFoundException) {
            throw IllegalStateException(tr("{0} couldn't be found. It may have been moved or deleted.", ref.name))
        }
    }

    override suspend fun openPdf(bytes: ByteArray): DocumentSource {
        val doc = try {
            pdfium.newDocument(bytes)
        } catch (e: io.legere.pdfiumandroid.PdfPasswordException) {
            throw IllegalStateException(tr("This PDF is protected with a password. Open it in another app, save an unlocked copy, and try again."))
        } catch (e: Exception) {
            throw IllegalStateException(tr("This file couldn't be opened as a PDF."))
        }
        return PdfiumDocumentSource(doc)
    }

    override suspend fun imageInfo(bytes: ByteArray): ImageInfo {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0) throw IllegalStateException(tr("This file isn't a PDF or a picture we can read."))
        return ImageInfo(opts.outWidth, opts.outHeight, ImageDpi.read(bytes))
    }

    override suspend fun openImage(bytes: ByteArray, widthMm: Double): DocumentSource = withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        // Keep big scans under ~60 megapixels to stay within memory.
        var sample = 1
        while (bounds.outWidth.toLong() / sample * (bounds.outHeight / sample) > 60_000_000L) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: throw IllegalStateException(tr("This picture couldn't be read."))
        ImageDocumentSource(bmp, widthMm)
    }
}

/** Reads the resolution stored in JPEG (JFIF) or PNG (pHYs) files, if any. */
object ImageDpi {
    fun read(b: ByteArray): Double? = runCatching {
        if (b.size > 20 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) jfif(b) else if (b.size > 8 && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte()) png(b) else null
    }.getOrNull()

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, i: Int) = (u16(b, i).toLong() shl 16) or u16(b, i + 2).toLong()

    private fun jfif(b: ByteArray): Double? {
        // APP0 segment right after SOI.
        if (b[2] != 0xFF.toByte() || b[3] != 0xE0.toByte()) return null
        if (String(b, 6, 4, Charsets.US_ASCII) != "JFIF") return null
        val units = b[13].toInt()
        val x = u16(b, 14)
        return when (units) {
            1 -> x.toDouble()
            2 -> x * 2.54
            else -> null
        }?.takeIf { it > 1 }
    }

    private fun png(b: ByteArray): Double? {
        var i = 8
        while (i + 12 <= b.size) {
            val len = u32(b, i).toInt()
            val type = String(b, i + 4, 4, Charsets.US_ASCII)
            if (type == "pHYs" && len >= 9) {
                val ppuX = u32(b, i + 8)
                val unit = b[i + 16].toInt()
                return if (unit == 1) ppuX * 0.0254 else null
            }
            if (type == "IDAT" || type == "IEND") return null
            i += 12 + len
        }
        return null
    }
}
