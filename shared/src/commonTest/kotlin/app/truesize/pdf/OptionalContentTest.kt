package app.truesize.pdf

import app.truesize.pdf.TestPdfBuilder.Layer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class OptionalContentTest {

    private val variants = listOf(
        "classic" to TestPdfBuilder.build(),
        "classic+indirectD" to TestPdfBuilder.build(indirectD = true),
        "objstm" to TestPdfBuilder.build(compressed = true),
        "objstm+indirectD" to TestPdfBuilder.build(compressed = true, indirectD = true),
    )

    @Test
    fun listsLayersWithDefaultVisibility() {
        for ((name, pdf) in variants) {
            val layers = OptionalContent.listLayers(pdf)
            assertEquals(listOf("Size 8", "Size 10", "Size 12", "Info"), layers.map { it.name }, name)
            assertEquals(listOf(true, true, false, true), layers.map { it.defaultOn }, name)
        }
    }

    @Test
    fun unicodeLayerNames() {
        val pdf = TestPdfBuilder.build(layers = listOf(Layer("Størrelse 38"), Layer("Größe 40")), unicodeNames = true)
        assertEquals(listOf("Størrelse 38", "Größe 40"), OptionalContent.listLayers(pdf).map { it.name })
    }

    @Test
    fun rewriteShowsOnlyChosenLayers() {
        for ((name, pdf) in variants) {
            val layers = OptionalContent.listLayers(pdf)
            val keep = setOf(layers[2].ref, layers[3].ref) // Size 12 (was off) + Info
            val out = OptionalContent.withVisibleLayers(pdf, keep)

            // Incremental update: original bytes untouched.
            assertContentEquals(pdf, out.copyOf(pdf.size), name)
            assertTrue(out.size > pdf.size)

            val reader = PdfDocumentReader(out)
            assertTrue(!reader.repaired, "$name: new xref chain must be readable without repair")
            val after = OptionalContent.listLayers(reader)
            assertEquals(listOf(false, false, true, true), after.map { it.defaultOn }, name)
            assertEquals(layers.map { it.name }, after.map { it.name }, name)

            // /AS removed so print usage can't override the choice; BaseState ON; /Name kept.
            val d = reader.resolveDict(reader.resolveDict(reader.catalog!!["OCProperties"])!!["D"])!!
            assertNull(d["AS"], name)
            assertEquals(PdfName("ON"), d["BaseState"])
            assertEquals("Default", (d["Name"] as PdfString).text())

            // Page tree still resolves through the new revision.
            val pages = reader.resolveDict(reader.catalog!!["Pages"])!!
            assertEquals(1, (pages["Count"] as PdfNumber).int, name)
            assertEquals(reader.usesXrefStream, name.startsWith("objstm"), name)
        }
    }

    @Test
    fun rewritingTwiceChainsRevisions() {
        for ((name, pdf) in variants) {
            val layers = OptionalContent.listLayers(pdf)
            val once = OptionalContent.withVisibleLayers(pdf, setOf(layers[0].ref))
            val twice = OptionalContent.withVisibleLayers(once, setOf(layers[1].ref, layers[3].ref))
            val after = OptionalContent.listLayers(twice)
            assertEquals(listOf(false, true, false, true), after.map { it.defaultOn }, name)
        }
    }

    @Test
    fun repairsBrokenXref() {
        val pdf = TestPdfBuilder.build()
        val text = pdf.decodeToString()
        // Corrupt the startxref offset.
        val broken = text.replace(Regex("startxref\n\\d+"), "startxref\n999999").encodeToByteArray()
        val reader = PdfDocumentReader(broken)
        assertTrue(reader.repaired)
        val layers = OptionalContent.listLayers(reader)
        assertEquals(4, layers.size)
        val out = OptionalContent.withVisibleLayers(broken, setOf(layers[0].ref))
        val after = OptionalContent.listLayers(out)
        assertEquals(listOf(true, false, false, false), after.map { it.defaultOn })
    }

    @Test
    fun noLayersLeavesFileUntouched() {
        val pdf = TestPdfBuilder.build(layers = emptyList()).decodeToString()
            .replace(Regex("/OCProperties << /OCGs \\[\\] /D << .*? >> >>"), "")
            .encodeToByteArray()
        if (OptionalContent.listLayers(pdf).isNotEmpty()) fail("expected no layers")
        assertContentEquals(pdf, OptionalContent.withVisibleLayers(pdf, emptySet()))
    }

    @Test
    fun lexerHandlesStringsAndNames() {
        val l = PdfLexer("<< /A#20B (x\\(y\\)\\101) /C [1 0 R -2.5 <48 49>] /D true /E null >>".encodeToByteArray())
        val d = l.parseObject() as PdfDict
        assertEquals("x(y)A", (d["A B"] as PdfString).text())
        val arr = d["C"] as PdfArray
        assertEquals(PdfRef(1, 0), arr.items[0])
        assertEquals("-2.5", (arr.items[1] as PdfNumber).raw)
        assertEquals("HI", (arr.items[2] as PdfString).text())
        assertEquals(PdfBoolean(true), d["D"])
        assertEquals(PdfNull, d["E"])
        assertEquals("<</A#20B <7828792941> /C [1 0 R -2.5 <4849>] /D true /E null >>", PdfWriter.toString(d))
    }
}
