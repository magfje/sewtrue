package app.truesize.ipp

import app.truesize.pdf.ByteArrayBuilder

class IppFormatException(message: String) : Exception(message)

/** Binary encoding of IPP messages (RFC 8010). */
object IppEncoder {
    fun encode(message: IppMessage): ByteArray {
        val out = ByteArrayBuilder(512)
        out.appendByte(message.versionMajor)
        out.appendByte(message.versionMinor)
        writeShort(out, message.code)
        writeInt(out, message.requestId)
        for (group in message.groups) {
            out.appendByte(group.tag)
            for (attr in group.attributes) writeAttribute(out, attr)
        }
        out.appendByte(IppTag.END_OF_ATTRIBUTES)
        return out.toByteArray()
    }

    private fun writeAttribute(out: ByteArrayBuilder, attr: IppAttribute) {
        require(attr.values.isNotEmpty()) { "Attribute ${attr.name} has no values" }
        attr.values.forEachIndexed { i, v -> writeValue(out, if (i == 0) attr.name else "", v) }
    }

    private fun writeValue(out: ByteArrayBuilder, name: String, value: IppValue) {
        out.appendByte(value.tag)
        writeString(out, name)
        when (value) {
            is IppValue.IntValue -> { writeShort(out, 4); writeInt(out, value.value) }
            is IppValue.BoolValue -> { writeShort(out, 1); out.appendByte(if (value.value) 1 else 0) }
            is IppValue.StringValue -> writeString(out, value.value)
            is IppValue.StringWithLanguage -> {
                val lang = value.language.encodeToByteArray()
                val text = value.value.encodeToByteArray()
                writeShort(out, 4 + lang.size + text.size)
                writeShort(out, lang.size); out.append(lang)
                writeShort(out, text.size); out.append(text)
            }
            is IppValue.Resolution -> { writeShort(out, 9); writeInt(out, value.x); writeInt(out, value.y); out.appendByte(value.units) }
            is IppValue.Range -> { writeShort(out, 8); writeInt(out, value.lower); writeInt(out, value.upper) }
            is IppValue.Collection -> {
                writeShort(out, 0)
                for (member in value.members) {
                    // memberAttrName value carries the member name; its values follow with empty names.
                    out.appendByte(IppTag.MEMBER_ATTR_NAME)
                    writeShort(out, 0)
                    writeString(out, member.name)
                    member.values.forEach { writeValue(out, "", it) }
                }
                out.appendByte(IppTag.END_COLLECTION)
                writeShort(out, 0)
                writeShort(out, 0)
            }
            is IppValue.OutOfBand -> writeShort(out, 0)
            is IppValue.Raw -> { writeShort(out, value.bytes.size); out.append(value.bytes) }
        }
    }

    private fun writeString(out: ByteArrayBuilder, s: String) {
        val b = s.encodeToByteArray()
        writeShort(out, b.size)
        out.append(b)
    }

    private fun writeShort(out: ByteArrayBuilder, v: Int) { out.appendByte(v ushr 8); out.appendByte(v) }
    private fun writeInt(out: ByteArrayBuilder, v: Int) {
        out.appendByte(v ushr 24); out.appendByte(v ushr 16); out.appendByte(v ushr 8); out.appendByte(v)
    }
}

object IppDecoder {
    /** Decodes a message. Any document data after end-of-attributes is ignored (see [endOfAttributes]). */
    fun decode(bytes: ByteArray): IppMessage = Reader(bytes).readMessage()

    /** Offset of the first byte after the end-of-attributes tag, i.e. where document data begins. */
    fun endOfAttributes(bytes: ByteArray): Int {
        val r = Reader(bytes)
        r.readMessage()
        return r.pos
    }

    private class Reader(val b: ByteArray) {
        var pos = 0

        fun u8(): Int {
            if (pos >= b.size) throw IppFormatException("Truncated IPP message")
            return b[pos++].toInt() and 0xFF
        }
        fun u16(): Int = (u8() shl 8) or u8()
        fun i32(): Int = (u8() shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
        fun bytes(n: Int): ByteArray {
            if (n < 0 || pos + n > b.size) throw IppFormatException("Truncated IPP value")
            return b.copyOfRange(pos, pos + n).also { pos += n }
        }
        fun string(n: Int) = bytes(n).decodeToString()

        fun readMessage(): IppMessage {
            val major = u8()
            val minor = u8()
            val code = u16()
            val requestId = i32()
            val groups = ArrayList<IppGroup>()
            var current: IppGroup? = null
            while (true) {
                val tag = u8()
                if (tag == IppTag.END_OF_ATTRIBUTES) break
                if (IppTag.isDelimiter(tag)) {
                    current = IppGroup(tag).also { groups.add(it) }
                    continue
                }
                val group = current ?: throw IppFormatException("Attribute before any group")
                val name = string(u16())
                val value = readValue(tag)
                if (name.isEmpty()) {
                    val last = group.attributes.removeLastOrNull() ?: throw IppFormatException("Additional value without attribute")
                    group.attributes.add(last.copy(values = last.values + value))
                } else {
                    group.attributes.add(IppAttribute(name, listOf(value)))
                }
            }
            return IppMessage(major, minor, code, requestId, groups)
        }

        fun readValue(tag: Int): IppValue {
            if (tag == IppTag.EXTENSION) {
                // Extended tag: value starts with a 4-byte type code. Keep it raw.
                val len = u16()
                return IppValue.Raw(tag, bytes(len))
            }
            if (tag == IppTag.BEGIN_COLLECTION) {
                val len = u16(); bytes(len)
                return readCollection()
            }
            val len = u16()
            return when {
                tag == IppTag.UNSUPPORTED || tag == IppTag.UNKNOWN || tag == IppTag.NO_VALUE || tag in 0x10..0x1F -> {
                    bytes(len); IppValue.OutOfBand(tag)
                }
                tag == IppTag.INTEGER || tag == IppTag.ENUM -> {
                    if (len != 4) IppValue.Raw(tag, bytes(len)) else IppValue.IntValue(tag, i32())
                }
                tag == IppTag.BOOLEAN -> {
                    if (len != 1) IppValue.Raw(tag, bytes(len)) else IppValue.BoolValue(u8() != 0)
                }
                tag == IppTag.RESOLUTION && len == 9 -> IppValue.Resolution(i32(), i32(), u8())
                tag == IppTag.RANGE_OF_INTEGER && len == 8 -> IppValue.Range(i32(), i32())
                tag == IppTag.TEXT_WITH_LANGUAGE || tag == IppTag.NAME_WITH_LANGUAGE -> {
                    val end = pos + len
                    val lang = string(u16())
                    val text = string(u16())
                    pos = end
                    IppValue.StringWithLanguage(tag, lang, text)
                }
                IppTag.isStringType(tag) -> IppValue.StringValue(tag, string(len))
                else -> IppValue.Raw(tag, bytes(len))
            }
        }

        fun readCollection(): IppValue.Collection {
            val members = ArrayList<IppAttribute>()
            var currentName: String? = null
            var currentValues = ArrayList<IppValue>()
            fun flush() {
                currentName?.let { members.add(IppAttribute(it, currentValues.toList())) }
                currentName = null
                currentValues = ArrayList()
            }
            while (true) {
                val tag = u8()
                if (tag == IppTag.END_COLLECTION) {
                    val nl = u16(); bytes(nl)
                    val vl = u16(); bytes(vl)
                    flush()
                    return IppValue.Collection(members)
                }
                if (IppTag.isDelimiter(tag)) throw IppFormatException("Unterminated collection")
                val nl = u16(); bytes(nl)
                if (tag == IppTag.MEMBER_ATTR_NAME) {
                    flush()
                    currentName = string(u16())
                } else {
                    currentValues.add(readValue(tag))
                }
            }
        }
    }
}
