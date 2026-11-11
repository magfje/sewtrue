package app.truesize.pdf

class PdfParseException(message: String) : Exception(message)

/**
 * Tokenises and parses PDF objects from a byte array. Lenient where real-world files are sloppy.
 */
class PdfLexer(val data: ByteArray, var pos: Int = 0) {

    fun isWhitespace(b: Int) = b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32
    fun isDelimiter(b: Int) = b == '('.code || b == ')'.code || b == '<'.code || b == '>'.code ||
        b == '['.code || b == ']'.code || b == '{'.code || b == '}'.code || b == '/'.code || b == '%'.code

    private fun at(i: Int): Int = if (i < data.size) data[i].toInt() and 0xFF else -1

    fun skipWhitespaceAndComments() {
        while (pos < data.size) {
            val b = at(pos)
            if (isWhitespace(b)) {
                pos++
            } else if (b == '%'.code) {
                while (pos < data.size && at(pos) != 10 && at(pos) != 13) pos++
            } else {
                return
            }
        }
    }

    /** Reads a regular token (keyword or number) without consuming the following delimiter. */
    fun readRegularToken(): String {
        skipWhitespaceAndComments()
        val start = pos
        while (pos < data.size) {
            val b = at(pos)
            if (isWhitespace(b) || isDelimiter(b)) break
            pos++
        }
        return data.decodeToString(start, pos)
    }

    fun peekKeyword(keyword: String): Boolean {
        skipWhitespaceAndComments()
        if (pos + keyword.length > data.size) return false
        for (i in keyword.indices) if (at(pos + i) != keyword[i].code) return false
        val after = at(pos + keyword.length)
        return after == -1 || isWhitespace(after) || isDelimiter(after)
    }

    fun expectKeyword(keyword: String) {
        if (!peekKeyword(keyword)) throw PdfParseException("Expected '$keyword' at $pos")
        pos += keyword.length
    }

    fun parseObject(): PdfObject {
        skipWhitespaceAndComments()
        if (pos >= data.size) throw PdfParseException("Unexpected end of data")
        val b = at(pos)
        return when {
            b == '/'.code -> parseName()
            b == '('.code -> parseLiteralString()
            b == '<'.code && at(pos + 1) == '<'.code -> parseDict()
            b == '<'.code -> parseHexString()
            b == '['.code -> parseArray()
            b == '+'.code || b == '-'.code || b == '.'.code || (b >= '0'.code && b <= '9'.code) -> parseNumberOrRef()
            else -> {
                val token = readRegularToken()
                when (token) {
                    "true" -> PdfBoolean(true)
                    "false" -> PdfBoolean(false)
                    "null" -> PdfNull
                    "" -> throw PdfParseException("Unexpected delimiter '${b.toChar()}' at $pos")
                    else -> throw PdfParseException("Unexpected token '$token' at $pos")
                }
            }
        }
    }

    private fun parseNumberOrRef(): PdfObject {
        val first = readRegularToken()
        if (first.toDoubleOrNull() == null && first != "-" && first != "+") throw PdfParseException("Bad number '$first'")
        val num = PdfNumber(if (first == "-" || first == "+") "0" else first)
        if (first.any { it == '.' || it == '-' || it == '+' }) return num
        // Look ahead for "gen R".
        val save = pos
        skipWhitespaceAndComments()
        val second = readRegularToken()
        if (second.isNotEmpty() && second.all { it.isDigit() }) {
            skipWhitespaceAndComments()
            if (at(pos) == 'R'.code && (pos + 1 >= data.size || isWhitespace(at(pos + 1)) || isDelimiter(at(pos + 1)))) {
                pos++
                return PdfRef(first.toInt(), second.toInt())
            }
        }
        pos = save
        return num
    }

    private fun parseName(): PdfName {
        pos++ // '/'
        val bytes = ArrayList<Byte>()
        while (pos < data.size) {
            val b = at(pos)
            if (isWhitespace(b) || isDelimiter(b)) break
            if (b == '#'.code && pos + 2 < data.size) {
                val hex = data.decodeToString(pos + 1, pos + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.add(hex.toByte()); pos += 3; continue
                }
            }
            bytes.add(b.toByte()); pos++
        }
        return PdfName(bytes.toByteArray().decodeToString())
    }

    private fun parseLiteralString(): PdfString {
        pos++ // '('
        val out = ArrayList<Byte>()
        var depth = 1
        while (pos < data.size) {
            var b = at(pos++)
            when (b) {
                '('.code -> { depth++; out.add(b.toByte()) }
                ')'.code -> {
                    depth--
                    if (depth == 0) return PdfString(out.toByteArray())
                    out.add(b.toByte())
                }
                '\\'.code -> {
                    b = at(pos++)
                    when (b) {
                        'n'.code -> out.add(10)
                        'r'.code -> out.add(13)
                        't'.code -> out.add(9)
                        'b'.code -> out.add(8)
                        'f'.code -> out.add(12)
                        13 -> if (at(pos) == 10) pos++ // line continuation
                        10 -> {}
                        in '0'.code..'7'.code -> {
                            var v = b - '0'.code
                            var n = 1
                            while (n < 3 && at(pos) in '0'.code..'7'.code) { v = v * 8 + (at(pos++) - '0'.code); n++ }
                            out.add(v.toByte())
                        }
                        -1 -> {}
                        else -> out.add(b.toByte())
                    }
                }
                else -> out.add(b.toByte())
            }
        }
        throw PdfParseException("Unterminated string")
    }

    private fun parseHexString(): PdfString {
        pos++ // '<'
        val out = ArrayList<Byte>()
        var high = -1
        while (pos < data.size) {
            val b = at(pos++)
            if (b == '>'.code) {
                if (high >= 0) out.add((high shl 4).toByte())
                return PdfString(out.toByteArray())
            }
            val v = hexVal(b)
            if (v < 0) continue
            if (high < 0) high = v else { out.add(((high shl 4) or v).toByte()); high = -1 }
        }
        throw PdfParseException("Unterminated hex string")
    }

    private fun hexVal(b: Int) = when (b) {
        in '0'.code..'9'.code -> b - '0'.code
        in 'a'.code..'f'.code -> b - 'a'.code + 10
        in 'A'.code..'F'.code -> b - 'A'.code + 10
        else -> -1
    }

    private fun parseArray(): PdfArray {
        pos++ // '['
        val items = ArrayList<PdfObject>()
        while (true) {
            skipWhitespaceAndComments()
            if (pos >= data.size) throw PdfParseException("Unterminated array")
            if (at(pos) == ']'.code) { pos++; return PdfArray(items) }
            items.add(parseObject())
        }
    }

    private fun parseDict(): PdfDict {
        pos += 2 // '<<'
        val map = LinkedHashMap<String, PdfObject>()
        while (true) {
            skipWhitespaceAndComments()
            if (pos >= data.size) throw PdfParseException("Unterminated dictionary")
            if (at(pos) == '>'.code && at(pos + 1) == '>'.code) { pos += 2; return PdfDict(map) }
            val key = parseObject() as? PdfName ?: throw PdfParseException("Dictionary key is not a name at $pos")
            skipWhitespaceAndComments()
            if (at(pos) == '>'.code && at(pos + 1) == '>'.code) { map[key.name] = PdfNull; continue }
            map[key.name] = parseObject()
        }
    }

    /**
     * Parses "num gen obj <object> [stream ... endstream] endobj" at the current position.
     * [lengthResolver] resolves an indirect /Length.
     */
    fun parseIndirectObject(lengthResolver: (PdfObject) -> Int?): Triple<Int, Int, PdfObject> {
        skipWhitespaceAndComments()
        val num = readRegularToken().toIntOrNull() ?: throw PdfParseException("Expected object number at $pos")
        val gen = readRegularToken().toIntOrNull() ?: throw PdfParseException("Expected generation at $pos")
        expectKeyword("obj")
        val obj = parseObject()
        if (obj is PdfDict && peekKeyword("stream")) {
            pos += "stream".length
            // The keyword is followed by CRLF or LF (sometimes a lone CR in broken files).
            if (at(pos) == 13) pos++
            if (at(pos) == 10) pos++
            val start = pos
            var length = obj["Length"]?.let(lengthResolver) ?: -1
            if (length < 0 || start + length > data.size || !endstreamFollows(start + length)) {
                length = findEndstream(start) - start
            }
            val raw = data.copyOfRange(start, start + length)
            pos = start + length
            skipWhitespaceAndComments()
            if (peekKeyword("endstream")) pos += "endstream".length
            return Triple(num, gen, PdfStream(obj, raw))
        }
        return Triple(num, gen, obj)
    }

    private fun endstreamFollows(at: Int): Boolean {
        var p = at
        while (p < data.size && isWhitespace(this.at(p))) p++
        return matches(p, "endstream")
    }

    private fun findEndstream(from: Int): Int {
        val idx = indexOf("endstream".encodeToByteArray(), from)
        if (idx < 0) throw PdfParseException("Missing endstream")
        var end = idx
        if (end > from && at(end - 1) == 10) end--
        if (end > from && at(end - 1) == 13) end--
        return end
    }

    fun matches(at: Int, s: String): Boolean {
        if (at < 0 || at + s.length > data.size) return false
        for (i in s.indices) if (this.at(at + i) != s[i].code) return false
        return true
    }

    fun indexOf(needle: ByteArray, from: Int): Int {
        outer@ for (i in from..data.size - needle.size) {
            for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    fun lastIndexOf(needle: ByteArray, before: Int = data.size): Int {
        var i = minOf(before, data.size) - needle.size
        outer@ while (i >= 0) {
            for (j in needle.indices) if (data[i + j] != needle[j]) { i--; continue@outer }
            return i
        }
        return -1
    }
}
