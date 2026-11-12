package app.truesize.print

import app.truesize.i18n.tr
import app.truesize.ipp.IppAttribute
import app.truesize.ipp.IppClient
import app.truesize.ipp.IppException
import app.truesize.ipp.IppOperation
import app.truesize.ipp.IppRequests
import app.truesize.ipp.IppStatus
import app.truesize.ipp.JobOptions
import app.truesize.ipp.PrinterCapabilities
import app.truesize.ipp.RasterFormat
import app.truesize.paper.PaperSize
import app.truesize.raster.ByteSink
import app.truesize.raster.ColorSpace
import app.truesize.raster.PwgRasterWriter
import app.truesize.raster.RasterDocumentWriter
import app.truesize.raster.UrfWriter
import app.truesize.render.DocumentSource
import app.truesize.render.SheetComposer
import app.truesize.render.SheetPlan
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.coroutines.coroutineContext

enum class FormatPreference { AUTO, URF, PWG }

data class DirectSettings(
    val formatPreference: FormatPreference = FormatPreference.AUTO,
    val highQuality: Boolean = false,
    val borderless: Boolean = true,
    val forceGray: Boolean = false,
)

/** How we will talk to this printer, decided from its capabilities. */
data class DirectPlan(
    val format: RasterFormat,
    val dpi: Int,
    val colorSpace: ColorSpace,
    val borderless: Boolean,
    val scalingNoneSupported: Boolean,
)

sealed class PrintProgress {
    data class Preparing(val sheet: Int, val total: Int) : PrintProgress()
    data class Sending(val bytes: Long) : PrintProgress()
    data object Printing : PrintProgress()
    data object Done : PrintProgress()
}

data class PrintReport(val jobId: Int?, val completed: Boolean, val notes: List<String>)

/**
 * The main print path: our own pixels at the printer's resolution and the exact paper size, sent straight to the
 * printer with scaling turned off. The printer has nothing left to "fit".
 */
class DirectPrinter(private val client: IppClient, private val tempDir: String) {

    fun planFor(caps: PrinterCapabilities, paper: PaperSize, settings: DirectSettings): DirectPlan? {
        val format = when (settings.formatPreference) {
            FormatPreference.URF -> if (caps.supportsUrf) RasterFormat.URF else null
            FormatPreference.PWG -> if (caps.supportsPwg) RasterFormat.PWG else null
            FormatPreference.AUTO -> when {
                // Canon inkjets are tested most with AirPrint's URF.
                caps.supportsUrf && (caps.isCanon || !caps.supportsPwg) -> RasterFormat.URF
                caps.supportsPwg -> RasterFormat.PWG
                caps.supportsUrf -> RasterFormat.URF
                else -> null
            }
        } ?: return null
        val dpi = caps.chooseResolution(format, settings.highQuality)
        val colorOk = when (format) {
            RasterFormat.URF -> caps.urfSupported.isEmpty() || caps.urfSupported.any { it.startsWith("SRGB24") }
            RasterFormat.PWG -> caps.pwgRasterTypes.isEmpty() || caps.pwgRasterTypes.any { it == "srgb_8" }
            RasterFormat.PDF -> true
        }
        val grayOk = when (format) {
            RasterFormat.URF -> caps.urfSupported.isEmpty() || caps.urfSupported.any { it.startsWith("W8") }
            RasterFormat.PWG -> caps.pwgRasterTypes.isEmpty() || caps.pwgRasterTypes.any { it == "sgray_8" }
            RasterFormat.PDF -> true
        }
        val color = when {
            settings.forceGray && grayOk -> ColorSpace.SGRAY
            caps.supportsColor && colorOk -> ColorSpace.SRGB
            grayOk -> ColorSpace.SGRAY
            else -> ColorSpace.SRGB
        }
        return DirectPlan(
            format = format,
            dpi = dpi,
            colorSpace = color,
            borderless = settings.borderless && caps.supportsBorderless(paper),
            scalingNoneSupported = caps.supportsPrintScalingNone,
        )
    }

    /** Writes all sheets as one raster document file and returns its path. */
    suspend fun renderDocument(
        sheets: List<SheetPlan>,
        source: DocumentSource,
        plan: DirectPlan,
        paper: PaperSize,
        mediaName: String,
        onProgress: (PrintProgress) -> Unit,
    ): String {
        val path = "$tempDir/truesize-job-${app.truesize.platform.currentTimeMillis()}.${if (plan.format == RasterFormat.URF) "urf" else "pwg"}"
        SystemFileSystem.sink(Path(path)).buffered().use { sink ->
            val out = SinkAdapter(sink)
            val writer: RasterDocumentWriter = when (plan.format) {
                RasterFormat.URF -> UrfWriter(out, sheets.size)
                else -> PwgRasterWriter(out)
            }
            val composer = SheetComposer(source)
            sheets.forEachIndexed { i, sheet ->
                coroutineContext.ensureActive()
                onProgress(PrintProgress.Preparing(i + 1, sheets.size))
                require(sheet.sheet.approxEquals(paper.size, 0.5)) { "Sheet is not ${paper.displayName}" }
                composer.writeRasterPage(sheet, plan.dpi, plan.colorSpace, mediaName, writer, if (plan.dpi >= 600) 5 else 4, sheets.size)
            }
            writer.finish()
        }
        return path
    }

    /**
     * Sends a prepared raster file. Tries the strictest settings first (exact media-col, margins, no scaling) and
     * relaxes only what the printer says it does not support.
     */
    suspend fun send(
        printerUri: String,
        caps: PrinterCapabilities,
        plan: DirectPlan,
        paper: PaperSize,
        documentPath: String,
        jobName: String,
        onProgress: (PrintProgress) -> Unit,
    ): PrintReport {
        val notes = ArrayList<String>()
        val margins = caps.marginsFor(paper)
        val marginArray = intArrayOf(
            (margins.top * 100).roundToInt(), (margins.bottom * 100).roundToInt(),
            (margins.left * 100).roundToInt(), (margins.right * 100).roundToInt(),
        )
        val base = JobOptions(
            jobName = jobName,
            format = plan.format,
            paper = paper,
            borderless = plan.borderless,
            color = plan.colorSpace == ColorSpace.SRGB,
            highQuality = plan.dpi >= 600,
            printScalingNone = true,
            useMediaCol = true,
            mediaKeyword = caps.mediaKeywordFor(paper),
            marginsHundredths = marginArray,
        )
        val variants = listOf(
            base,
            base.copy(marginsHundredths = null),
            base.copy(useMediaCol = false),
            base.copy(useMediaCol = false, printScalingNone = false),
        ).distinct()

        var chosen = base
        if (caps.supportsValidateJob) {
            var found: JobOptions? = null
            for (v in variants) {
                val resp = runCatching { client.send(printerUri, IppRequests.validateJob(printerUri, client.newRequestId(), v)) }.getOrNull()
                if (resp == null) { found = v; break } // network hiccup: just try printing
                if (IppStatus.isSuccess(resp.code)) { found = v; break }
                val unsupported = IppRequests.unsupportedNames(resp)
                if (resp.code == IppStatus.CLIENT_ERROR_DOCUMENT_FORMAT_NOT_SUPPORTED) {
                    throw IppException(tr("The printer does not accept this page format."), resp.code, resp)
                }
                if (unsupported.isNotEmpty()) notes.add("Printer did not accept: ${unsupported.joinToString()}")
            }
            chosen = found ?: variants.last()
        }
        if (!chosen.printScalingNone) notes.add("Printer has no 'actual size' switch; raster is sent at exact size anyway.")

        var lastError: IppException? = null
        val tryOrder = listOf(chosen) + variants.filter { it != chosen && variants.indexOf(it) > variants.indexOf(chosen) }
        for (v in tryOrder) {
            onProgress(PrintProgress.Sending(0))
            val resp = client.send(printerUri, IppRequests.printJob(printerUri, client.newRequestId(), v), documentPath)
            if (IppStatus.isSuccess(resp.code)) {
                if (resp.code != IppStatus.SUCCESSFUL_OK) {
                    val ignored = IppRequests.unsupportedNames(resp)
                    if (ignored.isNotEmpty()) notes.add("Printer substituted: ${ignored.joinToString()}")
                }
                val jobId = resp.jobAttributes?.get("job-id")?.ints?.firstOrNull()
                onProgress(PrintProgress.Printing)
                val completed = jobId?.let { waitForJob(printerUri, it, caps) } ?: false
                onProgress(PrintProgress.Done)
                return PrintReport(jobId, completed, notes)
            }
            lastError = IppException(friendlyStatus(resp.code), resp.code, resp)
            if (resp.code != IppStatus.CLIENT_ERROR_ATTRIBUTES_OR_VALUES_NOT_SUPPORTED &&
                resp.code != IppStatus.CLIENT_ERROR_CONFLICTING_ATTRIBUTES
            ) break
        }
        throw lastError ?: IppException(tr("The printer did not accept the job."))
    }

    /** Polls the job for a while so we can say "done" honestly. Returns true when the printer reports completion. */
    private suspend fun waitForJob(printerUri: String, jobId: Int, caps: PrinterCapabilities, timeoutMs: Long = 120_000): Boolean {
        if (IppOperation.GET_JOB_ATTRIBUTES !in caps.operationsSupported && caps.operationsSupported.isNotEmpty()) return false
        var waited = 0L
        while (waited < timeoutMs) {
            val resp = runCatching { client.send(printerUri, IppRequests.getJobAttributes(printerUri, jobId, client.newRequestId())) }.getOrNull()
                ?: return false
            when (resp.jobAttributes?.get("job-state")?.ints?.firstOrNull()) {
                9 -> return true // completed
                7, 8 -> throw IppException((tr("The printer stopped the job.") + " " + (resp.jobAttributes?.get("job-state-reasons")?.strings?.joinToString() ?: "")).trim())
                null -> return false
            }
            delay(2000)
            waited += 2000
        }
        return false
    }

    companion object {
        fun friendlyStatus(code: Int): String = when (code) {
            IppStatus.CLIENT_ERROR_DOCUMENT_FORMAT_NOT_SUPPORTED -> tr("The printer does not accept this page format.")
            IppStatus.CLIENT_ERROR_ATTRIBUTES_OR_VALUES_NOT_SUPPORTED -> tr("The printer does not support these settings.")
            IppStatus.SERVER_ERROR_BUSY -> tr("The printer is busy. Please try again in a moment.")
            IppStatus.SERVER_ERROR_NOT_ACCEPTING_JOBS -> tr("The printer is not accepting jobs right now. Check it for messages.")
            IppStatus.CLIENT_ERROR_NOT_FOUND -> tr("The printer could not find that address.")
            else -> tr("The printer said no (code 0x{0}).", code.toString(16))
        }

        /** For the Advanced screen. */
        fun describeAttributes(attrs: List<IppAttribute>): String = attrs.joinToString("\n") { a -> "${a.name}: ${a.values.joinToString(", ") { it.display() }}" }
    }
}

private class SinkAdapter(private val sink: Sink) : ByteSink {
    override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, offset + length)
    override fun writeByte(b: Int) = sink.writeByte(b.toByte())
}
