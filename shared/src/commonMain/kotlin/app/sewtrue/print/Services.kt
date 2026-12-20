package app.sewtrue.print

import app.sewtrue.calibration.Correction
import app.sewtrue.paper.PaperSize
import app.sewtrue.render.DocumentSource
import app.sewtrue.render.SheetPlan
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A printer found on the network (mDNS) or typed in by hand. */
@Serializable
data class PrinterInfo(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 631,
    val resourcePath: String = "ipp/print",
    val secure: Boolean = false,
    val makeAndModel: String? = null,
    val manual: Boolean = false,
) {
    val uri: String get() = app.sewtrue.ipp.IppClient.printerUri(host, port, resourcePath, secure)
    val isCanon: Boolean get() = (makeAndModel ?: name).contains("canon", ignoreCase = true)
}

/** Finds printers on the local network. */
interface PrinterDiscovery {
    val printers: StateFlow<List<PrinterInfo>>
    val isSearching: StateFlow<Boolean>
    fun start()
    fun stop()
}

/** A file the person picked or shared with us. */
data class DocumentRef(val uri: String, val name: String, val mimeType: String?)

data class ImageInfo(val widthPx: Int, val heightPx: Int, val dpi: Double?)

interface DocumentLoader {
    suspend fun readBytes(ref: DocumentRef): ByteArray
    suspend fun openPdf(bytes: ByteArray): DocumentSource
    suspend fun imageInfo(bytes: ByteArray): ImageInfo
    suspend fun openImage(bytes: ByteArray, widthMm: Double): DocumentSource
    val tempDir: String
}

sealed class SystemPrintResult {
    data class Sent(val paper: PaperSize?) : SystemPrintResult()
    data object Cancelled : SystemPrintResult()
    data class Failed(val message: String) : SystemPrintResult()
}

/**
 * The fallback path: the phone's own print dialog (Mopria, Canon Print Service…). Those plugins may shrink pages,
 * so we pre-scale with the calibration for the paper the person picks there.
 */
interface SystemPrintService {
    /**
     * @param plan builds the sheets for the paper chosen in the system dialog, with calibration applied.
     */
    suspend fun print(jobName: String, source: DocumentSource, plan: suspend (PaperSize) -> List<SheetPlan>): SystemPrintResult
}

/**
 * Keeps the phone from pausing the app while a print job is being sent. Printers take in a job only as fast as
 * they print, so sending can take many minutes; if the phone sleeps or freezes the app meanwhile, the connection
 * drops and the printer abandons the job halfway.
 */
interface KeepAwake {
    fun start(title: String, text: String)
    fun stop()

    object None : KeepAwake {
        override fun start(title: String, text: String) {}
        override fun stop() {}
    }
}

/** Everything the shared app needs from the platform. */
class PlatformServices(
    val loader: DocumentLoader,
    val discovery: PrinterDiscovery,
    val httpClient: HttpClient,
    val systemPrint: SystemPrintService?,
    val settings: Settings,
    val isImperialLocale: Boolean,
    val keepAwake: KeepAwake = KeepAwake.None,
)

enum class Backend { DIRECT, SYSTEM }

@Serializable
data class PrinterProfile(
    val printerId: String,
    val printerName: String,
    val paperId: String,
    val scaleX: Double,
    val scaleY: Double,
    val backend: String,
    val borderless: Boolean,
    val lastVerifiedMillis: Long,
    /** True once a test print was confirmed correct (or a correction was measured). */
    val verified: Boolean,
) {
    val correction: Correction get() = Correction(scaleX, scaleY)
}

/** Calibration profiles per printer and paper, stored as JSON in key-value settings. */
class ProfileStore(private val settings: Settings) {
    private val json = Json { ignoreUnknownKeys = true }
    private val key = "profiles.v1"

    fun all(): List<PrinterProfile> = settings.getStringOrNull(key)?.let {
        runCatching { json.decodeFromString(ListSerializer(PrinterProfile.serializer()), it) }.getOrNull()
    } ?: emptyList()

    fun get(printerId: String, paperId: String): PrinterProfile? = all().firstOrNull { it.printerId == printerId && it.paperId == paperId }

    /** A profile only applies if it was made with the same print path and borderless setting. */
    fun applicable(printerId: String, paperId: String, backend: Backend, borderless: Boolean): PrinterProfile? =
        get(printerId, paperId)?.takeIf { it.backend == backend.name && (backend == Backend.SYSTEM || it.borderless == borderless) }

    fun save(profile: PrinterProfile) {
        val list = all().filterNot { it.printerId == profile.printerId && it.paperId == profile.paperId } + profile
        settings.putString(key, json.encodeToString(ListSerializer(PrinterProfile.serializer()), list))
    }

    fun remove(printerId: String) {
        settings.putString(key, json.encodeToString(ListSerializer(PrinterProfile.serializer()), all().filterNot { it.printerId == printerId }))
    }

    fun clear() = settings.remove(key)
}

/** Small app preferences. */
class AppPrefs(private val settings: Settings) {
    var onboardingDone: Boolean
        get() = settings.getBoolean("onboardingDone", false)
        set(v) = settings.putBoolean("onboardingDone", v)
    var lastPrinterId: String?
        get() = settings.getStringOrNull("lastPrinterId")
        set(v) { if (v == null) settings.remove("lastPrinterId") else settings.putString("lastPrinterId", v) }
    /** Paper normally in the printer, chosen during setup (falls back to the older "last used" key). */
    var defaultPaperId: String?
        get() = settings.getStringOrNull("defaultPaperId") ?: settings.getStringOrNull("lastPaperId")
        set(v) { if (v == null) settings.remove("defaultPaperId") else settings.putString("defaultPaperId", v) }
    /** true = inches, false = cm/mm, null = not chosen yet (use the phone's region). */
    var imperialUnits: Boolean?
        get() = when (settings.getStringOrNull("units")) { "imperial" -> true; "metric" -> false; else -> null }
        set(v) { if (v == null) settings.remove("units") else settings.putString("units", if (v) "imperial" else "metric") }
    var forceSystemDialog: Boolean
        get() = settings.getBoolean("forceSystemDialog", false)
        set(v) = settings.putBoolean("forceSystemDialog", v)
    var formatPreference: FormatPreference
        get() = runCatching { FormatPreference.valueOf(settings.getString("formatPreference", "AUTO")) }.getOrDefault(FormatPreference.AUTO)
        set(v) = settings.putString("formatPreference", v.name)
    var highQuality: Boolean
        get() = settings.getBoolean("highQuality", false)
        set(v) = settings.putBoolean("highQuality", v)
    var borderless: Boolean
        get() = settings.getBoolean("borderless", true)
        set(v) = settings.putBoolean("borderless", v)
    var language: app.sewtrue.i18n.AppLanguage
        get() = runCatching { app.sewtrue.i18n.AppLanguage.valueOf(settings.getString("language", "SYSTEM")) }.getOrDefault(app.sewtrue.i18n.AppLanguage.SYSTEM)
        set(v) = settings.putString("language", v.name)
    var useMaterialYou: Boolean
        get() = settings.getBoolean("materialYou", false)
        set(v) = settings.putBoolean("materialYou", v)

    private val json = Json { ignoreUnknownKeys = true }
    var manualPrinters: List<PrinterInfo>
        get() = settings.getStringOrNull("manualPrinters")?.let {
            runCatching { json.decodeFromString(ListSerializer(PrinterInfo.serializer()), it) }.getOrNull()
        } ?: emptyList()
        set(v) = settings.putString("manualPrinters", json.encodeToString(ListSerializer(PrinterInfo.serializer()), v))
}
