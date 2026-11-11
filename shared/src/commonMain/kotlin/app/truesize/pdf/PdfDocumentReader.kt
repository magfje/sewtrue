package app.truesize.pdf

import app.truesize.platform.Zlib

/** Where an object lives. */
sealed class XrefEntry {
    data class InFile(val offset: Int, val gen: Int) : XrefEntry()
    data class InObjectStream(val streamNum: Int, val index: Int) : XrefEntry()
    data object Free : XrefEntry()
}

/**
 * Reads the structure of a PDF: cross-reference tables or streams (with /Prev chains and hybrid files),
 * object streams, and the trailer. Falls back to scanning for "n g obj" when the xref is broken.
 */
class PdfDocumentReader(val data: ByteArray) {
    val xref = HashMap<Int, XrefEntry>()

    /** The newest trailer (for xref streams: the stream dictionary). */
    lateinit var trailer: PdfDict
        private set

    /** Offset of the newest cross-reference section, used as /Prev for incremental updates. */
    var startXref: Int = -1
        private set

    /** True if the newest cross-reference section is an xref stream (PDF 1.5+). */
    var usesXrefStream: Boolean = false
        private set

    /** True if we had to rebuild the xref by scanning (file was damaged). */
    var repaired: Boolean = false
        private set

    val isEncrypted: Boolean get() = trailer["Encrypt"] != null

    private val cache = HashMap<Int, PdfObject>()
    private val objectStreamCache = HashMap<Int, Pair<IntArray, PdfLexer>>()

    init {
        try {
            loadXrefChain()
            if (trailer["Root"] == null) throw PdfParseException("Trailer has no /Root")
        } catch (e: Exception) {
            rebuildXrefByScanning()
        }
    }

    // ---------------------------------------------------------------- xref loading

    private fun loadXrefChain() {
        val lexer = PdfLexer(data)
        val sx = lexer.lastIndexOf("startxref".encodeToByteArray())
        if (sx < 0) throw PdfParseException("No startxref")
        lexer.pos = sx + "startxref".length
        val offset = lexer.readRegularToken().toIntOrNull() ?: throw PdfParseException("Bad startxref")
        startXref = offset
        val visited = HashSet<Int>()
        var next: Int? = offset
        var first = true
        while (next != null && next in data.indices && visited.add(next)) {
            val (sectionTrailer, isStream) = readXrefSection(next)
            if (first) {
                trailer = sectionTrailer
                usesXrefStream = isStream
                first = false
            }
            // Hybrid-reference files: classic table plus /XRefStm for compressed objects.
            (sectionTrailer["XRefStm"] as? PdfNumber)?.int?.let { stm ->
                if (stm in data.indices && visited.add(stm)) runCatching { readXrefSection(stm) }
            }
            next = (sectionTrailer["Prev"] as? PdfNumber)?.int
        }
        if (first) throw PdfParseException("No xref section")
    }

    private fun readXrefSection(offset: Int): Pair<PdfDict, Boolean> {
        val lexer = PdfLexer(data, offset)
        lexer.skipWhitespaceAndComments()
        return if (lexer.peekKeyword("xref")) {
            lexer.pos += 4
            readClassicTable(lexer) to false
        } else {
            readXrefStream(lexer) to true
        }
    }

    private fun readClassicTable(lexer: PdfLexer): PdfDict {
        while (true) {
            lexer.skipWhitespaceAndComments()
            if (lexer.peekKeyword("trailer")) {
                lexer.pos += "trailer".length
                return lexer.parseObject() as? PdfDict ?: throw PdfParseException("Bad trailer")
            }
            val start = lexer.readRegularToken().toIntOrNull() ?: throw PdfParseException("Bad xref subsection")
            val count = lexer.readRegularToken().toIntOrNull() ?: throw PdfParseException("Bad xref subsection")
            for (i in 0 until count) {
                val off = lexer.readRegularToken().toLongOrNull() ?: throw PdfParseException("Bad xref entry")
                val gen = lexer.readRegularToken().toIntOrNull() ?: throw PdfParseException("Bad xref entry")
                val type = lexer.readRegularToken()
                val num = start + i
                if (num !in xref) {
                    xref[num] = if (type == "n" && off > 0) XrefEntry.InFile(off.toInt(), gen) else XrefEntry.Free
                }
            }
        }
    }

    private fun readXrefStream(lexer: PdfLexer): PdfDict {
        val (_, _, obj) = lexer.parseIndirectObject { (it as? PdfNumber)?.int }
        val stream = obj as? PdfStream ?: throw PdfParseException("Expected xref stream")
        val dict = stream.dict
        val w = (dict["W"] as? PdfArray)?.items?.map { (it as PdfNumber).int } ?: throw PdfParseException("No /W")
        val size = (dict["Size"] as? PdfNumber)?.int ?: 0
        val index = (dict["Index"] as? PdfArray)?.items?.map { (it as PdfNumber).int } ?: listOf(0, size)
        val bytes = decodeStream(stream)
        val rowLen = w.sum()
        var p = 0
        var i = 0
        while (i + 1 < index.size) {
            val start = index[i]
            val count = index[i + 1]
            for (k in 0 until count) {
                if (p + rowLen > bytes.size) break
                val type = if (w[0] == 0) 1L else readField(bytes, p, w[0])
                val f2 = readField(bytes, p + w[0], w[1])
                val f3 = readField(bytes, p + w[0] + w[1], w[2])
                p += rowLen
                val num = start + k
                if (num in xref) continue
                xref[num] = when (type) {
                    1L -> XrefEntry.InFile(f2.toInt(), f3.toInt())
                    2L -> XrefEntry.InObjectStream(f2.toInt(), f3.toInt())
                    else -> XrefEntry.Free
                }
            }
            i += 2
        }
        return dict
    }

    private fun readField(b: ByteArray, at: Int, width: Int): Long {
        var v = 0L
        for (i in 0 until width) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    /** Last-resort recovery: find every "n g obj" in the file. Later definitions win. */
    private fun rebuildXrefByScanning() {
        repaired = true
        xref.clear()
        cache.clear()
        val lexer = PdfLexer(data)
        val objBytes = "obj".encodeToByteArray()
        var i = lexer.indexOf(objBytes, 0)
        var lastTrailer: PdfDict? = null
        while (i >= 0) {
            // Walk back over "num gen " before "obj".
            var p = i - 1
            while (p >= 0 && lexer.isWhitespace(data[p].toInt() and 0xFF)) p--
            val genEnd = p + 1
            while (p >= 0 && data[p].toInt().toChar().isDigit()) p--
            val genStart = p + 1
            while (p >= 0 && lexer.isWhitespace(data[p].toInt() and 0xFF)) p--
            val numEnd = p + 1
            while (p >= 0 && data[p].toInt().toChar().isDigit()) p--
            val numStart = p + 1
            if (genStart < genEnd && numStart < numEnd && genStart > numEnd) {
                val num = data.decodeToString(numStart, numEnd).toIntOrNull()
                val gen = data.decodeToString(genStart, genEnd).toIntOrNull()
                if (num != null && gen != null) xref[num] = XrefEntry.InFile(numStart, gen)
            }
            i = lexer.indexOf(objBytes, i + 3)
        }
        // Objects inside object streams.
        for ((num, entry) in xref.toMap()) {
            val obj = runCatching { resolve(PdfRef(num, (entry as XrefEntry.InFile).gen)) }.getOrNull()
            if (obj is PdfStream && (obj.dict["Type"] as? PdfName)?.name == "ObjStm") {
                runCatching {
                    val (header, _) = loadObjectStream(num)
                    for (k in 0 until header.size / 2) {
                        val n = header[k * 2]
                        if (n !in xref) xref[n] = XrefEntry.InObjectStream(num, k)
                    }
                }
            }
            if (obj is PdfStream && (obj.dict["Type"] as? PdfName)?.name == "XRef" && obj.dict["Root"] != null) {
                lastTrailer = obj.dict
            }
        }
        // Classic trailers.
        var t = lexer.indexOf("trailer".encodeToByteArray(), 0)
        while (t >= 0) {
            runCatching {
                val l = PdfLexer(data, t + "trailer".length)
                val d = l.parseObject() as PdfDict
                if (d["Root"] != null) lastTrailer = d
            }
            t = lexer.indexOf("trailer".encodeToByteArray(), t + 7)
        }
        if (lastTrailer == null) {
            // Find a catalog by type.
            val catalogNum = xref.keys.sorted().firstOrNull { num ->
                val o = runCatching { resolve(PdfRef(num, 0)) }.getOrNull()
                o is PdfDict && (o["Type"] as? PdfName)?.name == "Catalog"
            } ?: throw PdfParseException("This file does not look like a PDF")
            lastTrailer = PdfDict(linkedMapOf("Root" to PdfRef(catalogNum, 0)))
        }
        trailer = lastTrailer!!
        val sx = lexer.lastIndexOf("startxref".encodeToByteArray())
        startXref = if (sx >= 0) PdfLexer(data, sx + 9).readRegularToken().toIntOrNull() ?: -1 else -1
        usesXrefStream = false
    }

    // ---------------------------------------------------------------- object access

    val maxObjectNumber: Int get() = maxOf(xref.keys.maxOrNull() ?: 0, ((trailer["Size"] as? PdfNumber)?.int ?: 1) - 1)

    fun generationOf(num: Int): Int = when (val e = xref[num]) {
        is XrefEntry.InFile -> e.gen
        else -> 0
    }

    /** Follows references (up to a sane depth) and returns the direct object. */
    fun resolve(obj: PdfObject?): PdfObject? {
        var o = obj
        var depth = 0
        while (o is PdfRef && depth < 32) {
            o = loadObject(o.num)
            depth++
        }
        return o
    }

    fun resolveDict(obj: PdfObject?): PdfDict? = when (val r = resolve(obj)) {
        is PdfDict -> r
        is PdfStream -> r.dict
        else -> null
    }

    fun loadObject(num: Int): PdfObject? {
        cache[num]?.let { return it }
        val obj = when (val entry = xref[num]) {
            is XrefEntry.InFile -> {
                val lexer = PdfLexer(data, entry.offset)
                runCatching { lexer.parseIndirectObject { (resolve(it) as? PdfNumber)?.int }.third }.getOrNull()
            }
            is XrefEntry.InObjectStream -> runCatching { loadFromObjectStream(entry) }.getOrNull()
            else -> null
        } ?: return PdfNull
        cache[num] = obj
        return obj
    }

    private fun loadFromObjectStream(entry: XrefEntry.InObjectStream): PdfObject {
        if (isEncrypted) throw PdfParseException("Encrypted object streams are not supported")
        val (header, lexer) = loadObjectStream(entry.streamNum)
        val offset = header[entry.index * 2 + 1]
        lexer.pos = offset
        return lexer.parseObject()
    }

    /** Returns (pairs of [objNum, absoluteOffset], lexer over decoded data). */
    private fun loadObjectStream(streamNum: Int): Pair<IntArray, PdfLexer> {
        objectStreamCache[streamNum]?.let { return it }
        val stream = loadObject(streamNum) as? PdfStream ?: throw PdfParseException("Object stream $streamNum missing")
        val n = (stream.dict["N"] as? PdfNumber)?.int ?: 0
        val first = (resolve(stream.dict["First"]) as? PdfNumber)?.int ?: 0
        val decoded = decodeStream(stream)
        val lexer = PdfLexer(decoded)
        val header = IntArray(n * 2)
        for (k in 0 until n) {
            header[k * 2] = lexer.readRegularToken().toInt()
            header[k * 2 + 1] = first + lexer.readRegularToken().toInt()
        }
        val result = header to lexer
        objectStreamCache[streamNum] = result
        return result
    }

    fun decodeStream(stream: PdfStream): ByteArray {
        val filters = when (val f = resolve(stream.dict["Filter"])) {
            is PdfName -> listOf(f.name)
            is PdfArray -> f.items.mapNotNull { (resolve(it) as? PdfName)?.name }
            else -> emptyList()
        }
        val parmsList = when (val p = resolve(stream.dict["DecodeParms"])) {
            is PdfDict -> listOf(p)
            is PdfArray -> p.items.map { resolve(it) as? PdfDict }
            else -> emptyList()
        }
        var bytes = stream.rawData
        filters.forEachIndexed { i, name ->
            bytes = when (name) {
                "FlateDecode", "Fl" -> {
                    val inflated = Zlib.inflate(bytes)
                    applyPredictor(inflated, parmsList.getOrNull(i))
                }
                else -> throw PdfParseException("Unsupported filter $name")
            }
        }
        return bytes
    }

    private fun applyPredictor(data: ByteArray, parms: PdfDict?): ByteArray {
        val predictor = (parms?.get("Predictor") as? PdfNumber)?.int ?: 1
        if (predictor < 10) return data
        val colors = (parms?.get("Colors") as? PdfNumber)?.int ?: 1
        val bpc = (parms?.get("BitsPerComponent") as? PdfNumber)?.int ?: 8
        val columns = (parms?.get("Columns") as? PdfNumber)?.int ?: 1
        val bpp = maxOf(1, (colors * bpc + 7) / 8)
        val rowLen = (columns * colors * bpc + 7) / 8
        val out = ArrayList<Byte>(data.size)
        val prev = ByteArray(rowLen)
        val cur = ByteArray(rowLen)
        var p = 0
        while (p + 1 + rowLen <= data.size) {
            val type = data[p].toInt() and 0xFF
            data.copyInto(cur, 0, p + 1, p + 1 + rowLen)
            for (i in 0 until rowLen) {
                val a = if (i >= bpp) cur[i - bpp].toInt() and 0xFF else 0
                val b = prev[i].toInt() and 0xFF
                val c = if (i >= bpp) prev[i - bpp].toInt() and 0xFF else 0
                val x = cur[i].toInt() and 0xFF
                val v = when (type) {
                    0 -> x
                    1 -> x + a
                    2 -> x + b
                    3 -> x + (a + b) / 2
                    4 -> {
                        val pp = a + b - c
                        val pa = kotlin.math.abs(pp - a)
                        val pb = kotlin.math.abs(pp - b)
                        val pc = kotlin.math.abs(pp - c)
                        x + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                    }
                    else -> x
                }
                cur[i] = v.toByte()
            }
            cur.forEach { out.add(it) }
            cur.copyInto(prev)
            p += 1 + rowLen
        }
        return out.toByteArray()
    }

    val catalog: PdfDict? get() = resolveDict(trailer["Root"])
    val rootRef: PdfRef? get() = trailer["Root"] as? PdfRef
}
