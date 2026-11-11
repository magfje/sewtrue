package app.truesize

/**
 * Builds byte fixtures from readable parts: Int -> one byte, Short16(n) -> 2 bytes big-endian,
 * Int32(n) -> 4 bytes, String -> ASCII bytes, Lp(s) -> 2-byte length + bytes.
 */
data class Short16(val v: Int)
data class Int32(val v: Int)
data class Lp(val s: String)

fun bytesOf(vararg parts: Any): ByteArray {
    val out = ArrayList<Byte>()
    for (p in parts) when (p) {
        is Int -> out.add(p.toByte())
        is Short16 -> { out.add((p.v shr 8).toByte()); out.add(p.v.toByte()) }
        is Int32 -> { out.add((p.v shr 24).toByte()); out.add((p.v shr 16).toByte()); out.add((p.v shr 8).toByte()); out.add(p.v.toByte()) }
        is String -> p.encodeToByteArray().forEach { out.add(it) }
        is Lp -> { val b = p.s.encodeToByteArray(); out.add((b.size shr 8).toByte()); out.add(b.size.toByte()); b.forEach { out.add(it) } }
        is ByteArray -> p.forEach { out.add(it) }
        else -> error("Unsupported part $p")
    }
    return out.toByteArray()
}

fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
