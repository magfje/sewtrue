package app.truesize.pdf

/** A PDF layer (optional content group). In sewing patterns these are usually the sizes. */
data class PdfLayer(
    val ref: PdfRef,
    val name: String,
    /** Visible by default when the file is opened. */
    val defaultOn: Boolean,
    /** Locked layers cannot be changed in desktop viewers; often the "info"/"instructions" layer. */
    val locked: Boolean,
)

/**
 * Reads layers from /OCProperties and writes a copy of the PDF where only chosen layers are visible.
 *
 * The rewrite is an *incremental update*: the original bytes are kept unchanged and a new revision of the
 * object that holds the default configuration (/D) is appended, together with a new cross-reference section
 * whose /Prev points at the old one. This avoids re-serialising the whole file, keeps fonts/images untouched,
 * and also works for encrypted files (we replace an object under its own number, so string encryption keys stay
 * valid; we never add new strings).
 */
object OptionalContent {

    fun listLayers(bytes: ByteArray): List<PdfLayer> = listLayers(PdfDocumentReader(bytes))

    fun listLayers(reader: PdfDocumentReader): List<PdfLayer> {
        val catalog = reader.catalog ?: return emptyList()
        val ocProps = reader.resolveDict(catalog["OCProperties"]) ?: return emptyList()
        val ocgs = (reader.resolve(ocProps["OCGs"]) as? PdfArray)?.items?.filterIsInstance<PdfRef>() ?: return emptyList()
        val config = reader.resolveDict(ocProps["D"])
        val baseOff = (reader.resolve(config?.get("BaseState")) as? PdfName)?.name == "OFF"
        val onSet = refSet(reader, config?.get("ON"))
        val offSet = refSet(reader, config?.get("OFF"))
        val locked = refSet(reader, config?.get("Locked"))

        val byRef = LinkedHashMap<PdfRef, PdfLayer>()
        for (ref in ocgs) {
            if (ref in byRef) continue
            val dict = reader.resolveDict(ref) ?: continue
            val name = (reader.resolve(dict["Name"]) as? PdfString)?.text()?.trim().orEmpty()
                .ifEmpty { "Layer ${byRef.size + 1}" }
            val on = if (baseOff) ref in onSet else ref !in offSet
            byRef[ref] = PdfLayer(ref, name, on, ref in locked)
        }
        // Prefer the order the author chose for the layers panel (/Order), then anything left over.
        val ordered = ArrayList<PdfLayer>()
        val order = reader.resolve(config?.get("Order"))
        fun walk(o: PdfObject?, depth: Int) {
            if (depth > 16) return
            when (o) {
                is PdfRef -> {
                    val layer = byRef[o]
                    if (layer != null && layer !in ordered) ordered.add(layer)
                    else if (layer == null) walk(reader.resolve(o), depth + 1)
                }
                is PdfArray -> o.items.forEach { walk(it, depth + 1) }
                else -> {}
            }
        }
        walk(order, 0)
        byRef.values.forEach { if (it !in ordered) ordered.add(it) }
        return ordered
    }

    private fun refSet(reader: PdfDocumentReader, obj: PdfObject?): Set<PdfRef> =
        (reader.resolve(obj) as? PdfArray)?.items?.filterIsInstance<PdfRef>()?.toSet() ?: emptySet()

    /**
     * Returns a new PDF (original bytes + appended revision) in which exactly [visible] layers are on.
     * Layers not in the list are turned off. Returns the input unchanged if the file has no layers.
     */
    fun withVisibleLayers(bytes: ByteArray, visible: Set<PdfRef>): ByteArray {
        val reader = PdfDocumentReader(bytes)
        val catalog = reader.catalog ?: throw PdfParseException("No document catalog")
        val rootRef = reader.rootRef ?: throw PdfParseException("No /Root reference")
        val ocPropsRaw = catalog["OCProperties"] ?: return bytes
        val ocProps = reader.resolveDict(ocPropsRaw) ?: return bytes
        val allOcgs = (reader.resolve(ocProps["OCGs"]) as? PdfArray)?.items?.filterIsInstance<PdfRef>()?.distinct()
            ?: return bytes
        val dRaw = ocProps["D"]
        val d = reader.resolveDict(dRaw)?.copy() ?: PdfDict(LinkedHashMap())

        d.entries["BaseState"] = PdfName("ON")
        d.entries["ON"] = PdfArray(allOcgs.filter { it in visible })
        d.entries["OFF"] = PdfArray(allOcgs.filter { it !in visible })
        // Auto-state (/AS) can flip layers based on /Usage when viewing or printing: remove it so our choice wins.
        d.entries.remove("AS")
        // Radio-button groups could force other layers off when one is on; the person's choice wins.
        d.entries.remove("RBGroups")

        // Replace the smallest object that directly contains /D, keeping its object number.
        val (targetNum, targetObj) = when {
            dRaw is PdfRef -> dRaw.num to (d as PdfObject)
            ocPropsRaw is PdfRef -> {
                val newOc = ocProps.copy()
                newOc.entries["D"] = d
                ocPropsRaw.num to newOc
            }
            else -> {
                val newOc = ocProps.copy()
                newOc.entries["D"] = d
                val newCatalog = catalog.copy()
                newCatalog.entries["OCProperties"] = newOc
                rootRef.num to newCatalog
            }
        }
        val targetGen = reader.generationOf(targetNum)
        return appendRevision(reader, bytes, mapOf(targetNum to (targetGen to targetObj)))
    }

    /** Appends an incremental update replacing the given objects (num -> (gen, object)). */
    fun appendRevision(reader: PdfDocumentReader, bytes: ByteArray, objects: Map<Int, Pair<Int, PdfObject>>): ByteArray {
        val out = ByteArrayBuilder(bytes.size + 4096)
        out.append(bytes)
        if (bytes.isNotEmpty() && bytes.last() != '\n'.code.toByte() && bytes.last() != '\r'.code.toByte()) out.append("\n")

        val offsets = LinkedHashMap<Int, Pair<Int, Int>>() // num -> (offset, gen)
        for ((num, pair) in objects.toSortedMap()) {
            val (gen, obj) = pair
            offsets[num] = out.size to gen
            out.append("$num $gen obj\n")
            out.append(PdfWriter.toString(obj))
            out.append("\nendobj\n")
        }

        val oldSize = maxOf((reader.trailer["Size"] as? PdfNumber)?.int ?: 0, reader.maxObjectNumber + 1)
        val prev = reader.startXref
        val canChain = prev >= 0 && !reader.repaired

        if (reader.usesXrefStream && canChain) {
            // New xref stream as a brand-new object.
            val xrefNum = oldSize
            val xrefOffset = out.size
            val entries = offsets.entries.map { Triple(it.key, it.value.first, it.value.second) } + Triple(xrefNum, xrefOffset, 0)
            val sorted = entries.sortedBy { it.first }
            val index = ArrayList<PdfObject>()
            val rows = ByteArrayBuilder(sorted.size * 7)
            // Group consecutive numbers into subsections.
            var i = 0
            while (i < sorted.size) {
                var j = i
                while (j + 1 < sorted.size && sorted[j + 1].first == sorted[j].first + 1) j++
                index.add(PdfNumber.of(sorted[i].first)); index.add(PdfNumber.of(j - i + 1))
                for (k in i..j) {
                    val (_, off, gen) = sorted[k]
                    rows.appendByte(1)
                    rows.appendByte(off ushr 24); rows.appendByte(off ushr 16); rows.appendByte(off ushr 8); rows.appendByte(off)
                    rows.appendByte(gen ushr 8); rows.appendByte(gen)
                }
                i = j + 1
            }
            val rowBytes = rows.toByteArray()
            val dict = LinkedHashMap<String, PdfObject>()
            dict["Type"] = PdfName("XRef")
            dict["Size"] = PdfNumber.of(xrefNum + 1)
            dict["W"] = PdfArray(listOf(PdfNumber.of(1), PdfNumber.of(4), PdfNumber.of(2)))
            dict["Index"] = PdfArray(index)
            dict["Prev"] = PdfNumber.of(prev)
            copyTrailerKeys(reader.trailer, dict)
            dict["Length"] = PdfNumber.of(rowBytes.size)
            out.append("$xrefNum 0 obj\n")
            out.append(PdfWriter.toString(PdfDict(dict)))
            out.append("\nstream\n")
            out.append(rowBytes)
            out.append("\nendstream\nendobj\n")
            out.append("startxref\n$xrefOffset\n%%EOF\n")
        } else {
            val xrefOffset = out.size
            out.append("xref\n")
            val sorted = offsets.entries.sortedBy { it.key }
            var i = 0
            if (!canChain) {
                // Damaged file: write a complete table so readers don't need the broken one.
                return rewriteFullTable(reader, bytes, objects)
            }
            while (i < sorted.size) {
                var j = i
                while (j + 1 < sorted.size && sorted[j + 1].key == sorted[j].key + 1) j++
                out.append("${sorted[i].key} ${j - i + 1}\n")
                for (k in i..j) {
                    val (off, gen) = sorted[k].value
                    out.append("${off.toString().padStart(10, '0')} ${gen.toString().padStart(5, '0')} n\r\n")
                }
                i = j + 1
            }
            val dict = LinkedHashMap<String, PdfObject>()
            dict["Size"] = PdfNumber.of(oldSize)
            dict["Prev"] = PdfNumber.of(prev)
            copyTrailerKeys(reader.trailer, dict)
            out.append("trailer\n")
            out.append(PdfWriter.toString(PdfDict(dict)))
            out.append("\nstartxref\n$xrefOffset\n%%EOF\n")
        }
        return out.toByteArray()
    }

    /** For damaged files without a usable xref chain: append a full classic table built from our scan. */
    private fun rewriteFullTable(reader: PdfDocumentReader, bytes: ByteArray, objects: Map<Int, Pair<Int, PdfObject>>): ByteArray {
        val out = ByteArrayBuilder(bytes.size + 8192)
        out.append(bytes)
        out.append("\n")
        val table = HashMap<Int, Pair<Int, Int>>()
        for ((num, e) in reader.xref) if (e is XrefEntry.InFile) table[num] = e.offset to e.gen
        for ((num, pair) in objects.toSortedMap()) {
            table[num] = out.size to pair.first
            out.append("$num ${pair.first} obj\n")
            out.append(PdfWriter.toString(pair.second))
            out.append("\nendobj\n")
        }
        // Objects living in object streams can't be addressed by a classic table: materialise them.
        for ((num, e) in reader.xref) {
            if (e is XrefEntry.InObjectStream && num !in table) {
                val obj = reader.loadObject(num) ?: continue
                if (obj is PdfStream) continue
                table[num] = out.size to 0
                out.append("$num 0 obj\n")
                out.append(PdfWriter.toString(obj))
                out.append("\nendobj\n")
            }
        }
        val size = (table.keys.maxOrNull() ?: 0) + 1
        val xrefOffset = out.size
        out.append("xref\n0 $size\n")
        for (n in 0 until size) {
            val e = table[n]
            if (e == null) out.append("0000000000 65535 f\r\n")
            else out.append("${e.first.toString().padStart(10, '0')} ${e.second.toString().padStart(5, '0')} n\r\n")
        }
        val dict = LinkedHashMap<String, PdfObject>()
        dict["Size"] = PdfNumber.of(size)
        copyTrailerKeys(reader.trailer, dict)
        out.append("trailer\n")
        out.append(PdfWriter.toString(PdfDict(dict)))
        out.append("\nstartxref\n$xrefOffset\n%%EOF\n")
        return out.toByteArray()
    }

    private fun copyTrailerKeys(from: PdfDict, to: LinkedHashMap<String, PdfObject>) {
        for (key in listOf("Root", "Info", "ID", "Encrypt")) from[key]?.let { to[key] = it }
    }
}

/** Small growable byte buffer for building PDF output in common code. */
class ByteArrayBuilder(initial: Int = 1024) {
    private var buf = ByteArray(maxOf(16, initial))
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) {
            var n = buf.size * 2
            while (n < size + extra) n *= 2
            buf = buf.copyOf(n)
        }
    }

    fun append(bytes: ByteArray, off: Int = 0, len: Int = bytes.size - off) {
        ensure(len)
        bytes.copyInto(buf, size, off, off + len)
        size += len
    }

    fun append(text: String) = append(text.encodeToByteArray())

    fun appendByte(b: Int) {
        ensure(1)
        buf[size++] = b.toByte()
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}
