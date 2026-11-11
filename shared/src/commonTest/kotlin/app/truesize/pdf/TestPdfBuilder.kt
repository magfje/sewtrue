package app.truesize.pdf

import app.truesize.platform.Zlib

/**
 * Generates small multi-layer PDFs like sewing patterns: one OCG per size, each drawing in its own
 * marked-content section, plus an always-visible "info" layer.
 */
object TestPdfBuilder {
    data class Layer(val name: String, val on: Boolean = true)

    /**
     * @param compressed write a PDF 1.5 file: OCGs and catalog inside a Flate object stream, xref as a Flate
     *   stream with PNG Up predictor (what Illustrator/InDesign exports look like).
     * @param indirectD put the /D config in its own object (exercises replacing that object).
     */
    fun build(
        layers: List<Layer> = listOf(Layer("Size 8"), Layer("Size 10"), Layer("Size 12", on = false), Layer("Info")),
        compressed: Boolean = false,
        indirectD: Boolean = false,
        pageWidthPt: Int = 595,
        pageHeightPt: Int = 842,
        unicodeNames: Boolean = false,
    ): ByteArray {
        // Object numbers: 1 catalog, 2 pages, 3 page, 4 content, 5.. OCGs, then D (optional)
        val firstOcg = 5
        val ocgNums = layers.indices.map { firstOcg + it }
        val dNum = firstOcg + layers.size
        val ocgRefs = ocgNums.joinToString(" ") { "$it 0 R" }
        val offRefs = layers.indices.filter { !layers[it].on }.joinToString(" ") { "${ocgNums[it]} 0 R" }
        val dDict = "<< /Name (Default) /Order [$ocgRefs] /OFF [$offRefs] " +
            "/AS [<< /Event /Print /Category [/Print] /OCGs [$ocgRefs] >>] >>"
        val dValue = if (indirectD) "$dNum 0 R" else dDict

        val content = buildString {
            layers.indices.forEach { i ->
                append("/OC /oc$i BDC 0 0 0 RG ${50 + i * 40} 100 m ${50 + i * 40} 700 l S EMC\n")
            }
        }
        val props = layers.indices.joinToString(" ") { "/oc$it ${ocgNums[it]} 0 R" }
        val objects = LinkedHashMap<Int, String>()
        objects[1] = "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [$ocgRefs] /D $dValue >> >>"
        objects[2] = "<< /Type /Pages /Kids [3 0 R] /Count 1 >>"
        objects[3] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $pageWidthPt $pageHeightPt] /Contents 4 0 R " +
            "/Resources << /Properties << $props >> >> >>"
        layers.forEachIndexed { i, l ->
            val name = if (unicodeNames) "<FEFF" + l.name.map { it.code.toString(16).padStart(4, '0') }.joinToString("") + ">" else "(${l.name})"
            objects[ocgNums[i]] = "<< /Type /OCG /Name $name /Usage << /Print << /PrintState /ON >> >> >>"
        }
        if (indirectD) objects[dNum] = dDict
        val size = objects.keys.max() + 1

        val out = ByteArrayBuilder()
        out.append("%PDF-1.${if (compressed) 5 else 4}\n%âã\n")
        val offsets = HashMap<Int, Int>()
        fun writeObj(num: Int, body: String) { offsets[num] = out.size; out.append("$num 0 obj\n$body\nendobj\n") }
        fun writeStreamObj(num: Int, dict: String, data: ByteArray) {
            offsets[num] = out.size
            out.append("$num 0 obj\n<< $dict /Length ${data.size} >>\nstream\n")
            out.append(data)
            out.append("\nendstream\nendobj\n")
        }

        if (!compressed) {
            objects.forEach { (n, body) -> writeObj(n, body) }
            writeStreamObj(4, "", content.encodeToByteArray())
            val xrefAt = out.size
            out.append("xref\n0 $size\n0000000000 65535 f\r\n")
            for (n in 1 until size) out.append("${offsets.getValue(n).toString().padStart(10, '0')} 00000 n\r\n")
            out.append("trailer\n<< /Size $size /Root 1 0 R /ID [<0102> <0102>] >>\nstartxref\n$xrefAt\n%%EOF\n")
            return out.toByteArray()
        }

        // PDF 1.5: page tree + content as plain objects, catalog + OCGs (+ D) packed in an object stream.
        writeObj(2, objects.getValue(2))
        writeObj(3, objects.getValue(3))
        writeStreamObj(4, "/Filter /FlateDecode", Zlib.deflate(content.encodeToByteArray()))
        val packed = listOf(1) + ocgNums + (if (indirectD) listOf(dNum) else emptyList())
        val bodies = StringBuilder()
        val header = StringBuilder()
        for (n in packed) {
            header.append("$n ${bodies.length} ")
            bodies.append(objects.getValue(n)).append('\n')
        }
        val objStmNum = size
        val first = header.length
        val objStmData = (header.toString() + bodies.toString()).encodeToByteArray()
        writeStreamObj(objStmNum, "/Type /ObjStm /N ${packed.size} /First $first /Filter /FlateDecode", Zlib.deflate(objStmData))

        val xrefNum = objStmNum + 1
        val total = xrefNum + 1
        val xrefAt = out.size
        // Rows: type(1) field2(2) field3(1), PNG Up predictor with 4 columns.
        val rows = ArrayList<ByteArray>()
        for (n in 0 until total) {
            val row = when {
                n == 0 -> byteArrayOf(0, 0, 0, 0)
                n in packed -> byteArrayOf(2, (objStmNum shr 8).toByte(), objStmNum.toByte(), packed.indexOf(n).toByte())
                n == xrefNum -> byteArrayOf(1, (xrefAt shr 8).toByte(), xrefAt.toByte(), 0)
                else -> { val o = offsets.getValue(n); byteArrayOf(1, (o shr 8).toByte(), o.toByte(), 0) }
            }
            rows.add(row)
        }
        val predicted = ByteArrayBuilder()
        var prev = ByteArray(4)
        for (r in rows) {
            predicted.appendByte(2) // PNG Up
            for (i in 0 until 4) predicted.appendByte((r[i] - prev[i]) and 0xFF)
            prev = r
        }
        val xrefData = Zlib.deflate(predicted.toByteArray())
        out.append(
            "$xrefNum 0 obj\n<< /Type /XRef /Size $total /W [1 2 1] /Root 1 0 R /ID [<0102> <0102>] " +
                "/Filter /FlateDecode /DecodeParms << /Predictor 12 /Columns 4 >> /Length ${xrefData.size} >>\nstream\n",
        )
        out.append(xrefData)
        out.append("\nendstream\nendobj\nstartxref\n$xrefAt\n%%EOF\n")
        return out.toByteArray()
    }
}
