package app.truesize.ipp

import app.truesize.Int32
import app.truesize.Lp
import app.truesize.Short16
import app.truesize.bytesOf
import app.truesize.hex
import app.truesize.paper.PaperSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IppCodecTest {

    /** Get-Printer-Attributes request as specified by RFC 8010 §3.1 / example A.1 layout. */
    private val getPrinterAttributesFixture = bytesOf(
        1, 1, Short16(0x000B), Int32(1),
        0x01,
        0x47, Lp("attributes-charset"), Lp("utf-8"),
        0x48, Lp("attributes-natural-language"), Lp("en"),
        0x45, Lp("printer-uri"), Lp("ipp://localhost/ipp/print"),
        0x44, Lp("requested-attributes"), Lp("media-supported"),
        0x44, Short16(0), Lp("urf-supported"),
        0x03,
    )

    @Test
    fun encodesRequestExactly() {
        val msg = IppRequests.getPrinterAttributes(
            "ipp://localhost/ipp/print", 1, listOf("media-supported", "urf-supported"),
        ).let { m ->
            // The builder also adds requesting-user-name; strip it to compare with the minimal fixture.
            m.copy(groups = listOf(IppGroup(IppTag.OPERATION_ATTRIBUTES, m.groups[0].attributes.filter { it.name != "requesting-user-name" }.toMutableList())))
        }
        assertEquals(getPrinterAttributesFixture.hex(), IppEncoder.encode(msg).hex())
    }

    @Test
    fun decodesFixtureAndRoundTrips() {
        val msg = IppDecoder.decode(getPrinterAttributesFixture)
        assertEquals(IppOperation.GET_PRINTER_ATTRIBUTES, msg.code)
        assertEquals(1, msg.requestId)
        val req = msg.operationAttributes!!["requested-attributes"]!!
        assertEquals(listOf("media-supported", "urf-supported"), req.strings)
        assertEquals(getPrinterAttributesFixture.hex(), IppEncoder.encode(msg).hex())
    }

    /** media-col collection encoding per RFC 8010 §3.1.6 (memberAttrName + values + endCollection). */
    private val mediaColFixture = bytesOf(
        2, 0, Short16(0x0002), Int32(7),
        0x01,
        0x47, Lp("attributes-charset"), Lp("utf-8"),
        0x02,
        0x34, Lp("media-col"), Short16(0),
        0x4A, Short16(0), Lp("media-size"),
        0x34, Short16(0), Short16(0),
        0x4A, Short16(0), Lp("x-dimension"),
        0x21, Short16(0), Short16(4), Int32(21000),
        0x4A, Short16(0), Lp("y-dimension"),
        0x21, Short16(0), Short16(4), Int32(29700),
        0x37, Short16(0), Short16(0),
        0x4A, Short16(0), Lp("media-top-margin"),
        0x21, Short16(0), Short16(4), Int32(0),
        0x37, Short16(0), Short16(0),
        0x44, Lp("print-scaling"), Lp("none"),
        0x03,
    )

    @Test
    fun collectionRoundTrip() {
        val msg = IppDecoder.decode(mediaColFixture)
        assertEquals(2, msg.versionMajor)
        val mediaCol = msg.jobAttributes!!["media-col"]!!.value as IppValue.Collection
        val size = mediaCol["media-size"]!!.value as IppValue.Collection
        assertEquals(21000, (size["x-dimension"]!!.value as IppValue.IntValue).value)
        assertEquals(29700, (size["y-dimension"]!!.value as IppValue.IntValue).value)
        assertEquals(0, (mediaCol["media-top-margin"]!!.value as IppValue.IntValue).value)
        assertEquals("none", msg.jobAttributes!!["print-scaling"]!!.strings.single())
        assertEquals(mediaColFixture.hex(), IppEncoder.encode(msg).hex())
    }

    @Test
    fun decodesPrinterResponseValueTypes() {
        val response = bytesOf(
            1, 1, Short16(0x0000), Int32(42),
            0x01,
            0x47, Lp("attributes-charset"), Lp("utf-8"),
            0x04,
            0x41, Lp("printer-make-and-model"), Lp("Canon TS8300 series"),
            0x49, Lp("document-format-supported"), Lp("application/octet-stream"),
            0x49, Short16(0), Lp("image/urf"),
            0x49, Short16(0), Lp("image/pwg-raster"),
            0x32, Lp("pwg-raster-document-resolution-supported"), Short16(9), Int32(300), Int32(300), 3,
            0x32, Short16(0), Short16(9), Int32(600), Int32(600), 3,
            0x33, Lp("copies-supported"), Short16(8), Int32(1), Int32(99),
            0x22, Lp("printer-is-accepting-jobs"), Short16(1), 1,
            0x23, Lp("printer-state"), Short16(4), Int32(3),
            0x35, Lp("printer-info"), Short16(12), Lp("en"), Lp("Studio"),
            0x44, Lp("urf-supported"), Lp("V1.4"),
            0x44, Short16(0), Lp("RS300-600"),
            0x44, Short16(0), Lp("SRGB24"),
            0x44, Short16(0), Lp("W8"),
            0x44, Lp("print-scaling-supported"), Lp("auto"),
            0x44, Short16(0), Lp("fit"),
            0x44, Short16(0), Lp("none"),
            0x44, Lp("media-supported"), Lp("iso_a4_210x297mm"),
            0x44, Short16(0), Lp("na_letter_8.5x11in"),
            0x13, Lp("printer-location"), Short16(0),
            0x03,
            "trailing document data is ignored",
        )
        val msg = IppDecoder.decode(response)
        val caps = PrinterCapabilities.fromResponse(msg)
        assertEquals("Canon TS8300 series", caps.makeAndModel)
        assertTrue(caps.isCanon)
        assertTrue(caps.supportsUrf && caps.supportsPwg && !caps.supportsPdf)
        assertTrue(caps.supportsPrintScalingNone)
        assertEquals(listOf(300, 600), caps.urfResolutions)
        assertEquals(300, caps.chooseResolution(RasterFormat.URF, preferHigh = false))
        assertEquals(600, caps.chooseResolution(RasterFormat.PWG, preferHigh = true))
        assertEquals(3, caps.state)
        assertEquals(true, caps.isAcceptingJobs)
        assertEquals("Studio", caps.info)
        assertEquals(IppValue.Range(1, 99), msg.attribute("copies-supported")!!.value)
        assertEquals(IppValue.OutOfBand(IppTag.NO_VALUE), msg.attribute("printer-location")!!.value)
        assertEquals(listOf(PaperSize.A4, PaperSize.LETTER), caps.knownPapers())
        // Round trip of everything up to end-of-attributes.
        val end = IppDecoder.endOfAttributes(response)
        assertEquals(response.copyOf(end).hex(), IppEncoder.encode(msg).hex())
    }

    @Test
    fun printJobCarriesExactSizeAndNoScaling() {
        val req = IppRequests.printJob(
            "ipp://p.local:631/ipp/print", 3,
            JobOptions("Pattern", RasterFormat.URF, PaperSize.LETTER, borderless = true, color = true),
        )
        val decoded = IppDecoder.decode(IppEncoder.encode(req))
        val job = decoded.jobAttributes!!
        assertEquals("none", job["print-scaling"]!!.strings.single())
        val mediaCol = job["media-col"]!!.value as IppValue.Collection
        val size = mediaCol["media-size"]!!.value as IppValue.Collection
        assertEquals(21590, (size["x-dimension"]!!.value as IppValue.IntValue).value)
        assertEquals(27940, (size["y-dimension"]!!.value as IppValue.IntValue).value)
        listOf("media-top-margin", "media-bottom-margin", "media-left-margin", "media-right-margin").forEach {
            assertEquals(0, (mediaCol[it]!!.value as IppValue.IntValue).value)
        }
        assertEquals("image/urf", decoded.operationAttributes!!["document-format"]!!.strings.single())
    }

    @Test
    fun mediaColDatabaseMarginsAndBorderless() {
        fun entry(x: Int, y: Int, m: Int) = IppValue.Collection(
            listOf(
                IppAttribute.collection("media-size", IppAttribute.integer("x-dimension", x), IppAttribute.integer("y-dimension", y)),
                IppAttribute.integer("media-top-margin", m), IppAttribute.integer("media-bottom-margin", m),
                IppAttribute.integer("media-left-margin", m), IppAttribute.integer("media-right-margin", m),
            ),
        )
        val msg = IppMessage(
            code = 0, requestId = 1,
            groups = listOf(
                IppGroup(
                    IppTag.PRINTER_ATTRIBUTES,
                    mutableListOf(IppAttribute("media-col-database", listOf(entry(21000, 29700, 300), entry(21000, 29700, 0), entry(21590, 27940, 500)))),
                ),
            ),
        )
        val caps = PrinterCapabilities.fromResponse(IppDecoder.decode(IppEncoder.encode(msg)))
        assertTrue(caps.supportsBorderless(PaperSize.A4))
        assertTrue(!caps.supportsBorderless(PaperSize.LETTER))
        assertEquals(3.0, caps.marginsFor(PaperSize.A4).top)
        assertEquals(5.0, caps.marginsFor(PaperSize.LETTER).left)
    }
}
