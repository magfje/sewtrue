package app.truesize.android

import app.truesize.i18n.tr
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintJob
import android.print.PrintManager
import app.truesize.paper.PaperSize
import app.truesize.paper.SizeMm
import app.truesize.print.SystemPrintResult
import app.truesize.print.SystemPrintService
import app.truesize.render.DocumentSource
import app.truesize.render.SheetComposer
import app.truesize.render.SheetPlan
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Fallback path through Android's PrintManager. Every page we hand over is exactly the paper size the person picks,
 * with our calibration pre-applied, because the print service may still "fit" it to the printable area.
 */
class AndroidSystemPrint(private val activity: () -> Activity?) : SystemPrintService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override suspend fun print(jobName: String, source: DocumentSource, plan: suspend (PaperSize) -> List<SheetPlan>): SystemPrintResult {
        val act = activity() ?: return SystemPrintResult.Failed(tr("The app isn't in front."))
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                var lastPaper: PaperSize? = null
                var printJob: PrintJob? = null
                val adapter = object : PrintDocumentAdapter() {
                    var sheets: List<SheetPlan> = emptyList()
                    var layoutJob: Job? = null
                    var writeJob: Job? = null

                    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, signal: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
                        layoutJob?.cancel()
                        val media = new.mediaSize ?: PrintAttributes.MediaSize.ISO_A4
                        val paper = paperFrom(media)
                        lastPaper = paper
                        layoutJob = scope.launch {
                            try {
                                sheets = plan(paper)
                                withContext(Dispatchers.Main) {
                                    if (signal.isCanceled) callback.onLayoutCancelled()
                                    else callback.onLayoutFinished(
                                        PrintDocumentInfo.Builder("${jobName.take(60)}.pdf")
                                            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                                            .setPageCount(sheets.size).build(),
                                        true,
                                    )
                                }
                            } catch (e: Exception) {
                                withContext(Dispatchers.Main) { callback.onLayoutFailed(e.message) }
                            }
                        }
                        signal.setOnCancelListener { layoutJob?.cancel() }
                    }

                    override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, signal: CancellationSignal, callback: WriteResultCallback) {
                        writeJob?.cancel()
                        val current = sheets
                        writeJob = scope.launch {
                            try {
                                writePdf(current, source, destination, pages, signal)
                                withContext(Dispatchers.Main) {
                                    if (signal.isCanceled) callback.onWriteCancelled() else callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                                }
                            } catch (e: Exception) {
                                withContext(Dispatchers.Main) { callback.onWriteFailed(e.message) }
                            }
                        }
                        signal.setOnCancelListener { writeJob?.cancel() }
                    }

                    override fun onFinish() {
                        scope.launch {
                            delay(400)
                            val job = printJob
                            val result = when {
                                job == null -> SystemPrintResult.Cancelled
                                job.isCancelled -> SystemPrintResult.Cancelled
                                job.isFailed -> SystemPrintResult.Failed(tr("The print service reported a problem."))
                                job.isQueued || job.isStarted || job.isCompleted || job.isBlocked -> SystemPrintResult.Sent(lastPaper)
                                else -> SystemPrintResult.Cancelled
                            }
                            if (cont.isActive) cont.resume(result)
                        }
                    }
                }
                val pm = act.getSystemService(Context.PRINT_SERVICE) as PrintManager
                val attrs = PrintAttributes.Builder()
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                    .build()
                printJob = pm.print(jobName, adapter, attrs)
            }
        }
    }

    private fun paperFrom(media: PrintAttributes.MediaSize): PaperSize {
        val w = media.widthMils * 25.4 / 1000
        val h = media.heightMils * 25.4 / 1000
        val portrait = SizeMm(minOf(w, h), maxOf(w, h))
        return PaperSize.match(portrait, 2.5) ?: PaperSize("custom", media.id ?: "Custom", portrait.width, portrait.height, "custom_${portrait.width.roundToInt()}x${portrait.height.roundToInt()}mm")
    }

    private suspend fun writePdf(sheets: List<SheetPlan>, source: DocumentSource, destination: ParcelFileDescriptor, pages: Array<out PageRange>, signal: CancellationSignal) {
        val dpi = 200
        val pdf = PdfDocument()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        try {
            val composer = SheetComposer(source)
            sheets.forEachIndexed { i, sheet ->
                if (signal.isCanceled || !kotlinx.coroutines.currentCoroutineContext().isActive) return
                val wPt = (sheet.sheet.width / 25.4 * 72).roundToInt()
                val hPt = (sheet.sheet.height / 25.4 * 72).roundToInt()
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(wPt, hPt, i + 1).create())
                val canvas = page.canvas
                // Page units are points; scale our exact-size pixels into them.
                val ptPerPx = wPt.toFloat() / composer.sheetPixelSize(sheet, dpi).first
                val ptPerPxY = hPt.toFloat() / composer.sheetPixelSize(sheet, dpi).second
                composer.compose(sheet, dpi, bandHeight = 200) { top, rows, px ->
                    val w = composer.sheetPixelSize(sheet, dpi).first
                    val bmp = Bitmap.createBitmap(px, 0, w, w, rows, Bitmap.Config.ARGB_8888)
                    canvas.drawBitmap(bmp, null, RectF(0f, top * ptPerPxY, w * ptPerPx, (top + rows) * ptPerPxY), paint)
                    bmp.recycle()
                }
                pdf.finishPage(page)
            }
            FileOutputStream(destination.fileDescriptor).use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }
}
