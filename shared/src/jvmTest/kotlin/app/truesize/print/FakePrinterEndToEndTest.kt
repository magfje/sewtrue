package app.truesize.print

import app.truesize.ipp.IppAttribute
import app.truesize.ipp.IppClient
import app.truesize.ipp.IppDecoder
import app.truesize.ipp.IppEncoder
import app.truesize.ipp.IppGroup
import app.truesize.ipp.IppMessage
import app.truesize.ipp.IppOperation
import app.truesize.ipp.IppStatus
import app.truesize.ipp.IppTag
import app.truesize.ipp.IppValue
import app.truesize.ipp.RasterFormat
import app.truesize.layout.FakeSource
import app.truesize.layout.PrintOptions
import app.truesize.layout.PrintPlanner
import app.truesize.paper.Margins
import app.truesize.paper.PaperSize
import app.truesize.paper.RectMm
import app.truesize.paper.SizeMm
import app.truesize.raster.PackBits
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A tiny IPP Everywhere / AirPrint-like printer on localhost. It answers Get-Printer-Attributes like a Canon
 * PIXMA, accepts Validate-Job and Print-Job, and keeps every request for inspection.
 */
class FakeIppPrinter(
    private val formats: List<String> = listOf("application/octet-stream", "image/urf", "image/pwg-raster"),
    private val rejectMediaCol: Boolean = false,
) : AutoCloseable {
    private val server = ServerSocket(0)
    val port get() = server.localPort
    val requests = mutableListOf<Pair<IppMessage, ByteArray>>()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { s ->
                        val input = BufferedInputStream(s.getInputStream())
                        while (true) {
                            val body = readHttpRequest(input) ?: break
                            val msg = IppDecoder.decode(body)
                            val doc = body.copyOfRange(IppDecoder.endOfAttributes(body), body.size)
                            synchronized(requests) { requests.add(msg to doc) }
                            val reply = IppEncoder.encode(respond(msg))
                            val head = "HTTP/1.1 200 OK\r\nContent-Type: application/ipp\r\nContent-Length: ${reply.size}\r\n\r\n"
                            s.getOutputStream().write(head.toByteArray() + reply)
                            s.getOutputStream().flush()
                        }
                    }
                }
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    private fun readHttpRequest(input: InputStream): ByteArray? {
        readLine(input) ?: return null // request line
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
        }
        val out = ByteArrayOutputStream()
        if (headers["transfer-encoding"]?.contains("chunked") == true) {
            while (true) {
                val size = readLine(input)!!.substringBefore(';').trim().toInt(16)
                if (size == 0) { readLine(input); break }
                out.write(input.readNBytes(size)); readLine(input)
            }
        } else {
            out.write(input.readNBytes(headers["content-length"]!!.toInt()))
        }
        return out.toByteArray()
    }

    private fun mediaCol(x: Int, y: Int, margin: Int) = IppValue.Collection(
        listOf(
            IppAttribute.collection("media-size", IppAttribute.integer("x-dimension", x), IppAttribute.integer("y-dimension", y)),
            IppAttribute.integer("media-top-margin", margin), IppAttribute.integer("media-bottom-margin", margin),
            IppAttribute.integer("media-left-margin", margin), IppAttribute.integer("media-right-margin", margin),
        ),
    )

    private fun respond(req: IppMessage): IppMessage {
        val op = IppGroup(
            IppTag.OPERATION_ATTRIBUTES,
            mutableListOf(IppAttribute.charset("attributes-charset", "utf-8"), IppAttribute.language("attributes-natural-language", "en")),
        )
        fun reply(status: Int, vararg groups: IppGroup) = IppMessage(1, 1, status, req.requestId, listOf(op, *groups))
        return when (req.code) {
            IppOperation.GET_PRINTER_ATTRIBUTES -> reply(
                IppStatus.SUCCESSFUL_OK,
                IppGroup(
                    IppTag.PRINTER_ATTRIBUTES,
                    mutableListOf(
                        IppAttribute.text("printer-make-and-model", "Canon PIXMA Fake"),
                        IppAttribute.enumValue("printer-state", 3),
                        IppAttribute.keyword("printer-state-reasons", "none"),
                        IppAttribute("document-format-supported", formats.map { IppValue.StringValue(IppTag.MIME_MEDIA_TYPE, it) }),
                        IppAttribute.keyword("media-supported", "iso_a4_210x297mm", "na_letter_8.5x11in"),
                        IppAttribute.keyword("media-ready", "iso_a4_210x297mm"),
                        IppAttribute("media-col-database", listOf(mediaCol(21000, 29700, 300), mediaCol(21000, 29700, 0), mediaCol(21590, 27940, 300))),
                        IppAttribute.keyword("print-scaling-supported", "auto", "fit", "fill", "none"),
                        IppAttribute("pwg-raster-document-resolution-supported", IppValue.Resolution(300, 300), IppValue.Resolution(600, 600)),
                        IppAttribute.keyword("pwg-raster-document-type-supported", "sgray_8", "srgb_8"),
                        IppAttribute.keyword("print-color-mode-supported", "auto", "color", "monochrome"),
                        IppAttribute("operations-supported", listOf(2, 4, 8, 9, 11).map { IppValue.IntValue(IppTag.ENUM, it) }),
                    ).apply {
                        if ("image/urf" in formats) add(IppAttribute.keyword("urf-supported", "V1.4", "CP1", "PQ3-4-5", "RS300-600", "SRGB24", "W8", "DM3"))
                    },
                ),
            )
            IppOperation.VALIDATE_JOB, IppOperation.PRINT_JOB -> {
                if (rejectMediaCol && req.jobAttributes?.get("media-col") != null) {
                    reply(
                        IppStatus.CLIENT_ERROR_ATTRIBUTES_OR_VALUES_NOT_SUPPORTED,
                        IppGroup(IppTag.UNSUPPORTED_ATTRIBUTES, mutableListOf(IppAttribute("media-col", IppValue.OutOfBand(IppTag.UNSUPPORTED)))),
                    )
                } else if (req.code == IppOperation.VALIDATE_JOB) {
                    reply(IppStatus.SUCCESSFUL_OK)
                } else {
                    reply(
                        IppStatus.SUCCESSFUL_OK,
                        IppGroup(IppTag.JOB_ATTRIBUTES, mutableListOf(IppAttribute.integer("job-id", 42), IppAttribute.enumValue("job-state", 3))),
                    )
                }
            }
            IppOperation.GET_JOB_ATTRIBUTES -> reply(
                IppStatus.SUCCESSFUL_OK,
                IppGroup(IppTag.JOB_ATTRIBUTES, mutableListOf(IppAttribute.enumValue("job-state", 9))),
            )
            else -> reply(0x0501)
        }
    }

    override fun close() = server.close()
}

class FakePrinterEndToEndTest {

    private fun readInt(b: ByteArray, off: Int) =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private fun printSquare(printer: FakeIppPrinter, settings: DirectSettings): Pair<PrintReport, DirectPlan> = runBlocking {
        val tmp = Files.createTempDirectory("truesize").toString()
        HttpClient(CIO).use { http ->
            val client = IppClient(http)
            val uri = "ipp://127.0.0.1:${printer.port}/ipp/print"
            val caps = client.getPrinterAttributes(uri)
            assertTrue(caps.isCanon)
            val direct = DirectPrinter(client, tmp)
            val plan = direct.planFor(caps, PaperSize.A4, settings)!!
            // A4 pattern page with a 50 mm test square at (30, 40) mm.
            val source = FakeSource(listOf(SizeMm(210.0, 297.0) to listOf(RectMm(30.0, 40.0, 50.0, 50.0))))
            val sheets = PrintPlanner.planPage(source, 0, PrintOptions(PaperSize.A4, caps.marginsFor(PaperSize.A4))).sheets
            val path = direct.renderDocument(sheets, source, plan, PaperSize.A4, caps.mediaKeywordFor(PaperSize.A4)) {}
            direct.send(uri, caps, plan, PaperSize.A4, path, "Test square") {} to plan
        }
    }

    @Test
    fun urfJobArrivesAtExactSize() {
        FakeIppPrinter().use { printer ->
            val (report, plan) = printSquare(printer, DirectSettings())
            assertEquals(RasterFormat.URF, plan.format) // Canon → URF
            assertEquals(300, plan.dpi)
            assertTrue(plan.borderless)
            assertEquals(42, report.jobId)
            assertTrue(report.completed)

            val ops = printer.requests.map { it.first.code }
            assertEquals(listOf(IppOperation.GET_PRINTER_ATTRIBUTES, IppOperation.VALIDATE_JOB, IppOperation.PRINT_JOB, IppOperation.GET_JOB_ATTRIBUTES), ops)
            val (job, doc) = printer.requests.first { it.first.code == IppOperation.PRINT_JOB }
            assertEquals("none", job.jobAttributes!!["print-scaling"]!!.strings.single())
            val mediaCol = job.jobAttributes!!["media-col"]!!.value as IppValue.Collection
            val size = mediaCol["media-size"]!!.value as IppValue.Collection
            assertEquals(21000, (size["x-dimension"]!!.value as IppValue.IntValue).value)
            assertEquals(0, (mediaCol["media-left-margin"]!!.value as IppValue.IntValue).value)

            // Decode the raster and measure the square.
            assertEquals("UNIRAST", doc.decodeToString(0, 7))
            val w = readInt(doc, 12 + 12)
            val h = readInt(doc, 12 + 16)
            assertEquals(2480, w) // 210 mm @ 300 dpi
            assertEquals(3508, h) // 297 mm @ 300 dpi
            val (lines, end) = PackBits.decodePage(doc, 44, w, h, 3)
            assertEquals(doc.size, end)
            var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
            lines.forEachIndexed { y, line ->
                for (x in 0 until w) if (line[x * 3].toInt() == 0) {
                    if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
            val widthMm = (maxX - minX + 1) * 25.4 / 300
            val heightMm = (maxY - minY + 1) * 25.4 / 300
            assertTrue(abs(widthMm - 50.0) < 0.1, "square is $widthMm mm wide")
            assertTrue(abs(heightMm - 50.0) < 0.1, "square is $heightMm mm tall")
            assertTrue(abs(minX * 25.4 / 300 - 30.0) < 0.1)
        }
    }

    @Test
    fun pwgFallbackWhenMediaColRejected() {
        FakeIppPrinter(formats = listOf("image/pwg-raster"), rejectMediaCol = true).use { printer ->
            val (report, plan) = printSquare(printer, DirectSettings(borderless = false))
            assertEquals(RasterFormat.PWG, plan.format)
            assertEquals(42, report.jobId)
            val (job, doc) = printer.requests.last { it.first.code == IppOperation.PRINT_JOB }
            // Relaxed to the media keyword, but still no scaling.
            assertEquals("iso_a4_210x297mm", job.jobAttributes!!["media"]!!.strings.single())
            assertEquals("none", job.jobAttributes!!["print-scaling"]!!.strings.single())
            assertEquals("RaS2", doc.decodeToString(0, 4))
            assertTrue(report.notes.any { it.contains("media-col") })
        }
    }
}
