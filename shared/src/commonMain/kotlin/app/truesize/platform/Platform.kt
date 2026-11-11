package app.truesize.platform

/** zlib (RFC 1950) compression; java.util.zip on JVM/Android, platform.zlib on iOS. */
expect object Zlib {
    /** Inflates zlib data. Truncated/damaged input returns whatever could be decoded. */
    fun inflate(data: ByteArray): ByteArray
    fun deflate(data: ByteArray): ByteArray
}

expect fun currentTimeMillis(): Long

/** Short human date, for example "3 Nov 2026". */
expect fun formatDate(epochMillis: Long): String
