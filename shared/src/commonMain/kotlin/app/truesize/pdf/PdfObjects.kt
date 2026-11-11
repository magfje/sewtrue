package app.truesize.pdf

/** Minimal PDF object model: just enough to read cross-reference data and rewrite optional-content config. */
sealed class PdfObject

data object PdfNull : PdfObject()

data class PdfBoolean(val value: Boolean) : PdfObject()

/** Numbers keep their original token text so we write them back byte-for-byte. */
data class PdfNumber(val raw: String) : PdfObject() {
    val double: Double get() = raw.toDoubleOrNull() ?: 0.0
    val long: Long get() = raw.toDoubleOrNull()?.toLong() ?: 0L
    val int: Int get() = long.toInt()

    companion object {
        fun of(value: Long) = PdfNumber(value.toString())
        fun of(value: Int) = PdfNumber(value.toString())
    }
}

class PdfString(val bytes: ByteArray) : PdfObject() {
    /** Text strings: UTF-16BE with BOM, UTF-8 with BOM, otherwise PDFDocEncoding (~Latin-1). */
    fun text(): String {
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            val sb = StringBuilder()
            var i = 2
            while (i + 1 < bytes.size) {
                sb.append((((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)).toChar())
                i += 2
            }
            return sb.toString()
        }
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return bytes.copyOfRange(3, bytes.size).decodeToString()
        }
        return buildString { bytes.forEach { append((it.toInt() and 0xFF).toChar()) } }
    }

    override fun equals(other: Any?) = other is PdfString && other.bytes.contentEquals(bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "PdfString(${text()})"
}

data class PdfName(val name: String) : PdfObject()

data class PdfArray(val items: List<PdfObject>) : PdfObject()

class PdfDict(val entries: LinkedHashMap<String, PdfObject>) : PdfObject() {
    operator fun get(key: String): PdfObject? = entries[key]
    fun copy(): PdfDict = PdfDict(LinkedHashMap(entries))
    override fun equals(other: Any?) = other is PdfDict && other.entries == entries
    override fun hashCode() = entries.hashCode()
    override fun toString() = "PdfDict($entries)"
}

data class PdfRef(val num: Int, val gen: Int) : PdfObject()

class PdfStream(val dict: PdfDict, val rawData: ByteArray) : PdfObject()

/** Serialises objects back to PDF syntax. Strings are always written as hex (safe for any byte). */
object PdfWriter {
    fun write(obj: PdfObject, out: StringBuilder) {
        when (obj) {
            PdfNull -> out.append("null")
            is PdfBoolean -> out.append(if (obj.value) "true" else "false")
            is PdfNumber -> out.append(obj.raw)
            is PdfString -> {
                out.append('<')
                obj.bytes.forEach { out.append(HEX[(it.toInt() shr 4) and 0xF]).append(HEX[it.toInt() and 0xF]) }
                out.append('>')
            }
            is PdfName -> out.append(nameToken(obj.name))
            is PdfArray -> {
                out.append('[')
                obj.items.forEachIndexed { i, item ->
                    if (i > 0) out.append(' ')
                    write(item, out)
                }
                out.append(']')
            }
            is PdfDict -> {
                out.append("<<")
                for ((k, v) in obj.entries) {
                    out.append(nameToken(k)).append(' ')
                    write(v, out)
                    out.append(' ')
                }
                out.append(">>")
            }
            is PdfRef -> out.append(obj.num).append(' ').append(obj.gen).append(" R")
            is PdfStream -> error("Streams are written by the caller")
        }
    }

    fun toString(obj: PdfObject): String = StringBuilder().also { write(obj, it) }.toString()

    fun nameToken(name: String): String {
        val sb = StringBuilder("/")
        for (b in name.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (c < 0x21 || c > 0x7E || ch in "#()<>[]{}/%") {
                sb.append('#').append(HEX[c shr 4]).append(HEX[c and 0xF])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}
