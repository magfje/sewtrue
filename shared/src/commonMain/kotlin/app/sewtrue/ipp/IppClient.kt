package app.sewtrue.ipp

import app.sewtrue.i18n.tr
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

class IppException(message: String, val status: Int? = null, val response: IppMessage? = null) : Exception(message)

/**
 * IPP over HTTP: each operation is an HTTP POST of "application/ipp" to the printer URI
 * (ipp://host:631/path → http://host:631/path, ipps → https).
 */
class IppClient(private val http: HttpClient) {
    private var nextRequestId = 1

    fun newRequestId(): Int = nextRequestId++

    suspend fun send(printerUri: String, request: IppMessage, documentFile: String? = null): IppMessage {
        val header = IppEncoder.encode(request)
        val url = httpUrl(printerUri)
        val docSize = documentFile?.let { SystemFileSystem.metadataOrNull(Path(it))?.size } ?: 0L
        val body = object : OutgoingContent.WriteChannelContent() {
            override val contentType = ContentType("application", "ipp")
            override val contentLength = header.size + docSize
            override suspend fun writeTo(channel: ByteWriteChannel) {
                channel.writeFully(header)
                if (documentFile != null) {
                    SystemFileSystem.source(Path(documentFile)).buffered().use { src ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = src.readAtMostTo(buf, 0, buf.size)
                            if (n <= 0) break
                            channel.writeFully(buf, 0, n)
                        }
                    }
                }
            }
        }
        val response = http.post(url) {
            setBody(body)
            if (documentFile != null) {
                // The printer reads the job only as fast as it prints, and may pause for minutes (drying, paper
                // feed, an empty tray). Dropping the connection then makes it abandon the job mid-page, so only
                // give up after a long silence, and never because the whole job takes long.
                timeout {
                    socketTimeoutMillis = JOB_SILENCE_TIMEOUT_MS
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                }
            }
        }
        if (response.status != HttpStatusCode.OK) {
            throw IppException(tr("The printer gave an unexpected answer (HTTP {0}).", response.status.value))
        }
        val bytes = response.bodyAsBytes()
        val msg = try {
            IppDecoder.decode(bytes)
        } catch (e: IppFormatException) {
            throw IppException(tr("The printer sent an answer we couldn't read."))
        }
        if (msg.requestId != request.requestId) {
            // Some printers echo 0; tolerate but don't accept a different non-zero id silently.
            if (msg.requestId != 0) throw IppException("Mismatched request id ${msg.requestId}")
        }
        return msg
    }

    suspend fun getPrinterAttributes(printerUri: String): PrinterCapabilities {
        val response = send(printerUri, IppRequests.getPrinterAttributes(printerUri, newRequestId()))
        if (!IppStatus.isSuccess(response.code)) {
            throw IppException(tr("The printer wouldn't tell us what it can do (code 0x{0}).", response.code.toString(16)), response.code, response)
        }
        return PrinterCapabilities.fromResponse(response)
    }

    companion object {
        /** How long a job upload may stall (no bytes taken by the printer) before we give up. */
        const val JOB_SILENCE_TIMEOUT_MS = 30 * 60_000L

        fun httpUrl(printerUri: String): String = when {
            printerUri.startsWith("ipps://") -> "https://" + printerUri.removePrefix("ipps://").let(::defaultPort)
            printerUri.startsWith("ipp://") -> "http://" + printerUri.removePrefix("ipp://").let(::defaultPort)
            else -> printerUri
        }

        /** IPP's default port is 631, not 80/443. */
        private fun defaultPort(rest: String): String {
            val hostPart = rest.substringBefore('/')
            val path = rest.removePrefix(hostPart)
            val hasPort = if (hostPart.startsWith("[")) hostPart.substringAfter("]").startsWith(":") else hostPart.contains(':')
            return if (hasPort) rest else "$hostPart:631$path"
        }

        /** Builds ipp://host:port/rp, bracketing IPv6 literals. */
        fun printerUri(host: String, port: Int, resourcePath: String?, secure: Boolean = false): String {
            val h = if (host.contains(':') && !host.startsWith("[")) "[${host.substringBefore('%')}]" else host
            val path = (resourcePath ?: "ipp/print").trim('/')
            return "${if (secure) "ipps" else "ipp"}://$h:$port/$path"
        }
    }
}
