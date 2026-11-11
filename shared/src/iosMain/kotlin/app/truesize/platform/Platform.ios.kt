@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.truesize.platform

import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.compressBound
import platform.zlib.compress
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit
import platform.zlib.z_stream

// NOTE: written for the iOS roadmap; not compiled on Linux CI (enable with -Ptruesize.enableIos=true on a Mac).
actual object Zlib {
    actual fun inflate(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val out = ArrayList<Byte>(data.size * 3)
        val chunk = ByteArray(16384)
        memScoped {
            val stream = alloc<z_stream>()
            if (inflateInit(stream.ptr) != Z_OK) return ByteArray(0)
            data.usePinned { input ->
                chunk.usePinned { buf ->
                    stream.next_in = input.addressOf(0).reinterpret<UByteVar>()
                    stream.avail_in = data.size.toUInt()
                    while (true) {
                        stream.next_out = buf.addressOf(0).reinterpret<UByteVar>()
                        stream.avail_out = chunk.size.toUInt()
                        val rc = inflate(stream.ptr, Z_NO_FLUSH)
                        val produced = chunk.size - stream.avail_out.toInt()
                        for (i in 0 until produced) out.add(chunk[i])
                        if (rc == Z_STREAM_END || rc != Z_OK || (produced == 0 && stream.avail_in == 0u)) break
                    }
                }
            }
            inflateEnd(stream.ptr)
        }
        return out.toByteArray()
    }

    actual fun deflate(data: ByteArray): ByteArray = memScoped {
        val bound = compressBound(data.size.toULong()).toInt()
        val out = ByteArray(bound)
        val len = alloc<platform.posix.uLongVar>()
        len.value = bound.toULong()
        out.usePinned { o ->
            data.usePinned { i ->
                compress(o.addressOf(0).reinterpret(), len.ptr, i.addressOf(0).reinterpret(), data.size.toULong())
            }
        }
        out.copyOf(len.value.toInt())
    }
}

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

actual fun formatDate(epochMillis: Long): String {
    val f = NSDateFormatter()
    f.dateStyle = NSDateFormatterMediumStyle
    f.timeStyle = NSDateFormatterNoStyle
    return f.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))
}

@Suppress("unused")
private val keepFinish = Z_FINISH
