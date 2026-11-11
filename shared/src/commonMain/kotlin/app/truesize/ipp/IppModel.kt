package app.truesize.ipp

/** Delimiter and value tags from RFC 8010 §3.5. */
object IppTag {
    // Delimiters (groups)
    const val OPERATION_ATTRIBUTES = 0x01
    const val JOB_ATTRIBUTES = 0x02
    const val END_OF_ATTRIBUTES = 0x03
    const val PRINTER_ATTRIBUTES = 0x04
    const val UNSUPPORTED_ATTRIBUTES = 0x05

    // Out-of-band
    const val UNSUPPORTED = 0x10
    const val UNKNOWN = 0x12
    const val NO_VALUE = 0x13

    // Integer types
    const val INTEGER = 0x21
    const val BOOLEAN = 0x22
    const val ENUM = 0x23

    // Octet-string types
    const val OCTET_STRING = 0x30
    const val DATE_TIME = 0x31
    const val RESOLUTION = 0x32
    const val RANGE_OF_INTEGER = 0x33
    const val BEGIN_COLLECTION = 0x34
    const val TEXT_WITH_LANGUAGE = 0x35
    const val NAME_WITH_LANGUAGE = 0x36
    const val END_COLLECTION = 0x37

    // Character-string types
    const val TEXT_WITHOUT_LANGUAGE = 0x41
    const val NAME_WITHOUT_LANGUAGE = 0x42
    const val KEYWORD = 0x44
    const val URI = 0x45
    const val URI_SCHEME = 0x46
    const val CHARSET = 0x47
    const val NATURAL_LANGUAGE = 0x48
    const val MIME_MEDIA_TYPE = 0x49
    const val MEMBER_ATTR_NAME = 0x4A

    const val EXTENSION = 0x7F

    fun isDelimiter(tag: Int) = tag in 0x00..0x0F
    fun isStringType(tag: Int) = tag in 0x40..0x5F
}

object IppOperation {
    const val PRINT_JOB = 0x0002
    const val VALIDATE_JOB = 0x0004
    const val CANCEL_JOB = 0x0008
    const val GET_JOB_ATTRIBUTES = 0x0009
    const val GET_PRINTER_ATTRIBUTES = 0x000B
}

object IppStatus {
    const val SUCCESSFUL_OK = 0x0000
    const val SUCCESSFUL_OK_IGNORED_OR_SUBSTITUTED = 0x0001
    const val SUCCESSFUL_OK_CONFLICTING = 0x0002
    const val CLIENT_ERROR_BAD_REQUEST = 0x0400
    const val CLIENT_ERROR_NOT_FOUND = 0x0406
    const val CLIENT_ERROR_DOCUMENT_FORMAT_NOT_SUPPORTED = 0x040A
    const val CLIENT_ERROR_ATTRIBUTES_OR_VALUES_NOT_SUPPORTED = 0x040B
    const val CLIENT_ERROR_CONFLICTING_ATTRIBUTES = 0x040D
    const val SERVER_ERROR_BUSY = 0x0507
    const val SERVER_ERROR_NOT_ACCEPTING_JOBS = 0x0506

    fun isSuccess(code: Int) = code in 0x0000..0x00FF
}

sealed class IppValue {
    abstract val tag: Int

    data class IntValue(override val tag: Int, val value: Int) : IppValue()
    data class BoolValue(val value: Boolean) : IppValue() { override val tag = IppTag.BOOLEAN }
    data class StringValue(override val tag: Int, val value: String) : IppValue()
    data class StringWithLanguage(override val tag: Int, val language: String, val value: String) : IppValue()
    data class Resolution(val x: Int, val y: Int, val units: Int = DPI) : IppValue() {
        override val tag = IppTag.RESOLUTION
        companion object { const val DPI = 3; const val DPCM = 4 }
    }
    data class Range(val lower: Int, val upper: Int) : IppValue() { override val tag = IppTag.RANGE_OF_INTEGER }
    data class Collection(val members: List<IppAttribute>) : IppValue() {
        override val tag = IppTag.BEGIN_COLLECTION
        operator fun get(name: String) = members.firstOrNull { it.name == name }
    }
    data class OutOfBand(override val tag: Int) : IppValue()

    /** dateTime and octetString, or any tag we do not interpret. */
    class Raw(override val tag: Int, val bytes: ByteArray) : IppValue() {
        override fun equals(other: Any?) = other is Raw && other.tag == tag && other.bytes.contentEquals(bytes)
        override fun hashCode() = tag * 31 + bytes.contentHashCode()
        override fun toString() = "Raw(0x${tag.toString(16)}, ${bytes.size} bytes)"
    }

    /** Plain-text view, handy for logs and the "Advanced" screen. */
    fun display(): String = when (this) {
        is IntValue -> value.toString()
        is BoolValue -> value.toString()
        is StringValue -> value
        is StringWithLanguage -> value
        is Resolution -> "${x}x$y${if (units == Resolution.DPI) "dpi" else "dpcm"}"
        is Range -> "$lower-$upper"
        is Collection -> members.joinToString(prefix = "{", postfix = "}") { "${it.name}=${it.values.joinToString(",") { v -> v.display() }}" }
        is OutOfBand -> when (tag) { IppTag.NO_VALUE -> "no-value"; IppTag.UNKNOWN -> "unknown"; else -> "unsupported" }
        is Raw -> bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }
}

data class IppAttribute(val name: String, val values: List<IppValue>) {
    constructor(name: String, vararg values: IppValue) : this(name, values.toList())

    val value: IppValue? get() = values.firstOrNull()
    val strings: List<String> get() = values.mapNotNull {
        when (it) {
            is IppValue.StringValue -> it.value
            is IppValue.StringWithLanguage -> it.value
            else -> null
        }
    }
    val ints: List<Int> get() = values.mapNotNull { (it as? IppValue.IntValue)?.value }

    companion object {
        fun keyword(name: String, vararg v: String) = IppAttribute(name, v.map { IppValue.StringValue(IppTag.KEYWORD, it) })
        fun text(name: String, v: String) = IppAttribute(name, IppValue.StringValue(IppTag.TEXT_WITHOUT_LANGUAGE, v))
        fun nameValue(name: String, v: String) = IppAttribute(name, IppValue.StringValue(IppTag.NAME_WITHOUT_LANGUAGE, v))
        fun uri(name: String, v: String) = IppAttribute(name, IppValue.StringValue(IppTag.URI, v))
        fun charset(name: String, v: String) = IppAttribute(name, IppValue.StringValue(IppTag.CHARSET, v))
        fun language(name: String, v: String) = IppAttribute(name, IppValue.StringValue(IppTag.NATURAL_LANGUAGE, v))
        fun mime(name: String, v: String) = IppAttribute(name, IppValue.StringValue(IppTag.MIME_MEDIA_TYPE, v))
        fun integer(name: String, v: Int) = IppAttribute(name, IppValue.IntValue(IppTag.INTEGER, v))
        fun enumValue(name: String, v: Int) = IppAttribute(name, IppValue.IntValue(IppTag.ENUM, v))
        fun bool(name: String, v: Boolean) = IppAttribute(name, IppValue.BoolValue(v))
        fun collection(name: String, vararg members: IppAttribute) = IppAttribute(name, IppValue.Collection(members.toList()))
    }
}

data class IppGroup(val tag: Int, val attributes: MutableList<IppAttribute> = mutableListOf()) {
    operator fun get(name: String): IppAttribute? = attributes.firstOrNull { it.name == name }
}

/**
 * An IPP request or response. [code] is the operation-id for requests and the status-code for responses.
 */
data class IppMessage(
    val versionMajor: Int = 1,
    val versionMinor: Int = 1,
    val code: Int,
    val requestId: Int,
    val groups: List<IppGroup>,
) {
    fun group(tag: Int): IppGroup? = groups.firstOrNull { it.tag == tag }
    fun groupsOf(tag: Int): List<IppGroup> = groups.filter { it.tag == tag }
    val operationAttributes: IppGroup? get() = group(IppTag.OPERATION_ATTRIBUTES)
    val printerAttributes: IppGroup? get() = group(IppTag.PRINTER_ATTRIBUTES)
    val jobAttributes: IppGroup? get() = group(IppTag.JOB_ATTRIBUTES)
    val unsupportedAttributes: IppGroup? get() = group(IppTag.UNSUPPORTED_ATTRIBUTES)

    /** First attribute with that name in any group. */
    fun attribute(name: String): IppAttribute? = groups.firstNotNullOfOrNull { it[name] }
}
