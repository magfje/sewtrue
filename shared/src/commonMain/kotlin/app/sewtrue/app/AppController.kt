package app.sewtrue.app

import app.sewtrue.i18n.tr
import app.sewtrue.calibration.AxisMeasurement
import app.sewtrue.calibration.CalibrationMath
import app.sewtrue.calibration.CalibrationOutcome
import app.sewtrue.calibration.Correction
import app.sewtrue.ipp.IppClient
import app.sewtrue.ipp.PrinterCapabilities
import app.sewtrue.layout.PageFit
import app.sewtrue.layout.PagePlan
import app.sewtrue.layout.PrintOptions
import app.sewtrue.layout.PrintPlanner
import app.sewtrue.paper.Margins
import app.sewtrue.paper.PaperSize
import app.sewtrue.paper.SizeMm
import app.sewtrue.pdf.OptionalContent
import app.sewtrue.pdf.PdfLayer
import app.sewtrue.pdf.PdfRef
import app.sewtrue.platform.currentTimeMillis
import app.sewtrue.print.AppPrefs
import app.sewtrue.print.Backend
import app.sewtrue.print.DirectPlan
import app.sewtrue.print.DirectPrinter
import app.sewtrue.print.DirectSettings
import app.sewtrue.print.DocumentRef
import app.sewtrue.print.FormatPreference
import app.sewtrue.print.ImageInfo
import app.sewtrue.print.PlatformServices
import app.sewtrue.print.PrintProgress
import app.sewtrue.print.PrinterInfo
import app.sewtrue.print.PrinterProfile
import app.sewtrue.print.ProfileStore
import app.sewtrue.print.SystemPrintResult
import app.sewtrue.render.DocumentSource
import app.sewtrue.render.SheetComposer
import app.sewtrue.render.SheetPlan
import app.sewtrue.units.LengthUnit
import app.sewtrue.units.MeasurementParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

enum class Step { ONBOARDING, HOME, IMAGE_SIZE, LAYERS, PRINTER, TEST_PRINT, MEASURE, ADJUST, RESULT, PRINT_ALL, DONE, SETTINGS, ADVANCED }

/** Id used for profiles made through the phone's own print dialog. */
const val SYSTEM_PRINTER_ID = "system-dialog"

class LoadedDoc(
    val ref: DocumentRef,
    val bytes: ByteArray,
    val isImage: Boolean,
    val layers: List<PdfLayer>,
    val imageInfo: ImageInfo?,
    /** Original source (all layers as in the file). */
    val source: DocumentSource?,
) {
    val name: String get() = ref.name
}

/** The adjustment page: all values in mm, shown in [unit] (CM or INCH). */
data class MeasureForm(
    val unit: LengthUnit = LengthUnit.CM,
    /** What the square/line should measure; null until chosen (pattern pages). */
    val expectedMm: Double? = null,
    /** True when the expected size is fixed (our own test sheet). */
    val expectedFixed: Boolean = false,
    val widthMm: Double? = null,
    val heightMm: Double? = null,
    val heightSameAsWidth: Boolean = true,
    val error: String? = null,
)

data class Busy(val title: String, val detail: String? = null, val progress: Float? = null, val cancellable: Boolean = false)

data class Message(val title: String, val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

/** What we printed last as a test, so the measurement is interpreted against the right correction. */
data class TestContext(val printerId: String, val printerName: String, val paper: PaperSize, val backend: Backend, val borderless: Boolean, val correction: Correction, val calibrationSheet: Boolean)

data class UiState(
    val step: Step = Step.HOME,
    val doc: LoadedDoc? = null,
    val source: DocumentSource? = null,
    val pageSizes: List<SizeMm> = emptyList(),
    val selectedLayers: Set<PdfRef> = emptySet(),
    // Image size entry
    val imageWidth: String = "",
    val imageUnit: LengthUnit = LengthUnit.CM,
    val imageDpi: String = "",
    val imageByDpi: Boolean = false,
    // Printer choice
    val printers: List<PrinterInfo> = emptyList(),
    val searching: Boolean = false,
    val selectedPrinterId: String? = null,
    val paper: PaperSize = PaperSize.A4,
    val paperChosenByUser: Boolean = false,
    val caps: PrinterCapabilities? = null,
    val directPlan: DirectPlan? = null,
    val profile: PrinterProfile? = null,
    // Test print
    val testPage: Int = 0,
    val useCalibrationSheet: Boolean = false,
    val lastTest: TestContext? = null,
    val measure: MeasureForm = MeasureForm(),
    val outcome: CalibrationOutcome? = null,
    val suspicious: CalibrationOutcome.Suspicious? = null,
    // Print all
    val pagePlans: List<PagePlan>? = null,
    val pageSelection: String = "",
    val printedSheets: Int = 0,
    val doneCompleted: Boolean = false,
    val doneNotes: List<String> = emptyList(),
    // Global
    val busy: Busy? = null,
    val message: Message? = null,
    val prefs: PrefsSnapshot = PrefsSnapshot(),
    val imperial: Boolean = false,
) {
    val usingSystemDialog: Boolean get() = selectedPrinterId == SYSTEM_PRINTER_ID || prefs.forceSystemDialog
    val selectedPrinter: PrinterInfo? get() = printers.firstOrNull { it.id == selectedPrinterId }
    val backend: Backend get() = if (usingSystemDialog) Backend.SYSTEM else Backend.DIRECT
    val correction: Correction get() = profile?.correction ?: Correction.NONE
    /** Unprintable margins for previews and tiling. */
    val margins: Margins get() = when {
        directPlan?.borderless == true -> Margins.NONE
        caps != null && !usingSystemDialog -> caps.marginsFor(paper)
        else -> Margins.TYPICAL
    }
    val printerDisplayName: String get() = if (usingSystemDialog) tr("the phone's print dialog") else selectedPrinter?.name ?: tr("your printer")
    val totalSheets: Int get() = pagePlans?.sumOf { it.sheets.size } ?: 0
}

data class PrefsSnapshot(
    val language: app.sewtrue.i18n.AppLanguage = app.sewtrue.i18n.AppLanguage.SYSTEM,
    val defaultPaper: PaperSize = PaperSize.A4,
    val imperial: Boolean = false,
    val forceSystemDialog: Boolean = false,
    val formatPreference: FormatPreference = FormatPreference.AUTO,
    val highQuality: Boolean = false,
    val borderless: Boolean = true,
    val useMaterialYou: Boolean = false,
)

/**
 * Drives the guided flow: Pick pattern → (sizes) → printer → test page → measure → print all.
 * Platform-independent; the Android app hosts it in a ViewModel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppController(private val services: PlatformServices, private val scope: CoroutineScope) {
    private val prefs = AppPrefs(services.settings).also { app.sewtrue.i18n.I18n.language = it.language }
    val profiles = ProfileStore(services.settings)
    private val ipp = IppClient(services.httpClient)
    private val direct = DirectPrinter(ipp, services.loader.tempDir)
    private val renderDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val history = ArrayList<Step>()
    private var job: Job? = null

    private val _state = MutableStateFlow(
        UiState(
            step = if (prefs.onboardingDone) Step.HOME else Step.ONBOARDING,
            paper = defaultPaper(),
            paperChosenByUser = prefs.defaultPaperId != null,
            selectedPrinterId = prefs.lastPrinterId,
            prefs = snapshotPrefs(),
            imperial = imperial(),
            imageUnit = if (imperial()) LengthUnit.INCH else LengthUnit.CM,
            measure = MeasureForm(unit = if (imperial()) LengthUnit.INCH else LengthUnit.CM),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        scope.launch {
            combine(services.discovery.printers, services.discovery.isSearching) { found, searching -> found to searching }
                .collect { (found, searching) ->
                    _state.update { s ->
                        val manual = prefs.manualPrinters
                        val all = (found + manual.filter { m -> found.none { it.host == m.host } })
                        s.copy(printers = all.sortedWith(compareByDescending<PrinterInfo> { it.isCanon }.thenBy { it.name }), searching = searching)
                    }
                }
        }
    }

    private fun imperial() = prefs.imperialUnits ?: services.isImperialLocale
    private fun defaultPaper() = PaperSize.byId(prefs.defaultPaperId ?: "") ?: if (imperial()) PaperSize.LETTER else PaperSize.A4

    private fun snapshotPrefs() = PrefsSnapshot(prefs.language, defaultPaper(), imperial(), prefs.forceSystemDialog, prefs.formatPreference, prefs.highQuality, prefs.borderless, prefs.useMaterialYou)

    // ------------------------------------------------------------------ navigation

    private fun go(step: Step) {
        val current = _state.value.step
        if (current != step) {
            if (current != Step.ONBOARDING) history.add(current)
            _state.update { it.copy(step = step) }
        }
        if (step == Step.PRINTER) services.discovery.start()
    }

    /** Returns false when there is nowhere to go back to (the app should close). */
    fun back(): Boolean {
        val s = _state.value
        if (s.busy != null) { cancelJob(); return true }
        if (s.message != null) { dismissMessage(); return true }
        if (s.suspicious != null) { _state.update { it.copy(suspicious = null) }; return true }
        val prev = history.removeLastOrNull() ?: return false
        _state.update { it.copy(step = prev) }
        if (prev == Step.PRINTER) services.discovery.start()
        return true
    }

    fun goHome() {
        history.clear()
        _state.update { it.copy(step = Step.HOME) }
    }

    fun openAdvanced() = go(Step.ADVANCED)

    fun dismissMessage() = _state.update { it.copy(message = null) }

    private fun showError(title: String, text: String, actionLabel: String? = null, action: (() -> Unit)? = null) =
        _state.update { it.copy(busy = null, message = Message(title, text, actionLabel, action)) }

    fun cancelJob() {
        job?.cancel()
        job = null
        _state.update { it.copy(busy = null) }
    }

    private fun launchBusy(busy: Busy, block: suspend CoroutineScope.() -> Unit) {
        job?.cancel()
        _state.update { it.copy(busy = busy) }
        job = scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                showError(tr("Something went wrong"), friendly(e))
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun friendly(e: Throwable): String {
        if (e is app.sewtrue.pdf.PdfParseException) return tr("This PDF looks damaged and couldn't be read.")
        if (e is app.sewtrue.ipp.IppFormatException) return tr("The printer sent an answer we couldn't read.")
        val msg = e.message ?: e::class.simpleName ?: tr("Unknown problem")
        return when {
            msg.contains("timeout", true) || msg.contains("timed out", true) -> tr("The printer took too long to answer. Is it switched on and on the same Wi-Fi as this phone?")
            listOf("reset", "abort", "broken pipe", "end of stream", "closed").any { msg.contains(it, true) } ->
                tr("The connection to the printer was lost while sending the pages. Keep SewTrue open until the printer has finished, then try again.")
            msg.contains("connect", true) || msg.contains("refused", true) || msg.contains("unreachable", true) ->
                tr("We couldn't reach the printer. Is it switched on and on the same Wi-Fi as this phone?")
            else -> msg
        }
    }

    // ------------------------------------------------------------------ onboarding / home

    /** Last intro card: the paper normally in the printer and the units on the person's ruler. */
    fun finishSetup(paper: PaperSize, imperial: Boolean) {
        setDefaultPaper(paper)
        setImperial(imperial)
        finishOnboarding()
    }

    fun setDefaultPaper(paper: PaperSize) {
        prefs.defaultPaperId = paper.id
        _state.update { it.copy(paper = paper, paperChosenByUser = true, profile = null, pagePlans = null) }
        refreshPrefs()
    }

    fun setImperial(on: Boolean) {
        prefs.imperialUnits = on
        val unit = if (on) LengthUnit.INCH else LengthUnit.CM
        _state.update { it.copy(imperial = on, imageUnit = unit, measure = it.measure.copy(unit = unit)) }
        refreshPrefs()
    }

    fun openSettings() = go(Step.SETTINGS)

    fun setLanguage(language: app.sewtrue.i18n.AppLanguage) {
        prefs.language = language
        app.sewtrue.i18n.I18n.language = language
        // Previews and plans contain printed text: rebuild them in the new language.
        _state.update { it.copy(pagePlans = null) }
        refreshPrefs()
    }

    fun finishOnboarding() {
        prefs.onboardingDone = true
        history.clear()
        _state.update { it.copy(step = Step.HOME) }
    }

    /** A file shared to us skips the intro. */
    fun finishOnboardingIfNeeded() {
        if (!prefs.onboardingDone) prefs.onboardingDone = true
    }

    fun showOnboarding() = _state.update { it.copy(step = Step.ONBOARDING) }

    /** Calibrate without a pattern: our own test sheet. */
    fun startCalibrationOnly() {
        _state.update { it.copy(paper = defaultPaper(), doc = null, source = null, pageSizes = emptyList(), useCalibrationSheet = true, pagePlans = null) }
        go(Step.PRINTER)
    }

    // ------------------------------------------------------------------ document

    fun openDocument(ref: DocumentRef) {
        launchBusy(Busy(tr("Opening your pattern…"), ref.name)) {
            val bytes = services.loader.readBytes(ref)
            val isPdf = ref.mimeType == "application/pdf" || ref.name.endsWith(".pdf", true) ||
                (bytes.size > 4 && bytes.decodeToString(0, 4) == "%PDF")
            history.clear()
            if (!isPdf) {
                val info = services.loader.imageInfo(bytes)
                val dpiText = info.dpi?.takeIf { it in 50.0..2400.0 }?.let { kotlin.math.round(it).toInt().toString() } ?: ""
                _state.update {
                    it.copy(
                        paper = defaultPaper(), doc = LoadedDoc(ref, bytes, true, emptyList(), info, null), source = null, pageSizes = emptyList(),
                        imageDpi = dpiText, imageByDpi = dpiText.isNotEmpty(), imageWidth = "", testPage = 0,
                        useCalibrationSheet = false, pagePlans = null, step = Step.HOME,
                    )
                }
                go(Step.IMAGE_SIZE)
                return@launchBusy
            }
            val source = withContext(renderDispatcher) { services.loader.openPdf(bytes) }
            if (source.pageCount == 0) throw IllegalStateException(tr("This PDF has no pages."))
            val layers = withContext(Dispatchers.Default) { runCatching { OptionalContent.listLayers(bytes) }.getOrDefault(emptyList()) }
            val sizes = (0 until source.pageCount).map { source.pageSize(it) }
            _state.update {
                it.copy(
                    paper = defaultPaper(), doc = LoadedDoc(ref, bytes, false, layers, null, source), source = source, pageSizes = sizes,
                    selectedLayers = layers.filter { l -> l.defaultOn }.map { l -> l.ref }.toSet(),
                    testPage = 0, useCalibrationSheet = false, pagePlans = null, step = Step.HOME,
                )
            }
            go(if (layers.size > 1) Step.LAYERS else Step.PRINTER)
        }
    }

    // ------------------------------------------------------------------ image size

    fun setImageWidth(text: String) = _state.update { it.copy(imageWidth = text) }
    fun setImageUnit(unit: LengthUnit) = _state.update { it.copy(imageUnit = unit) }
    fun setImageDpi(text: String) = _state.update { it.copy(imageDpi = text) }
    fun setImageByDpi(byDpi: Boolean) = _state.update { it.copy(imageByDpi = byDpi) }

    /** Physical width from the inputs, or null with a reason. */
    fun imageWidthMm(s: UiState = _state.value): Double? {
        val info = s.doc?.imageInfo ?: return null
        return if (s.imageByDpi) {
            val dpi = s.imageDpi.replace(',', '.').toDoubleOrNull()?.takeIf { it in 10.0..10000.0 } ?: return null
            info.widthPx / dpi * 25.4
        } else {
            MeasurementParser.parse(s.imageWidth)?.toMm(s.imageUnit)?.takeIf { it in 5.0..5000.0 }
        }
    }

    fun confirmImageSize() {
        val s = _state.value
        val doc = s.doc ?: return
        val widthMm = imageWidthMm() ?: return showError(tr("Check the size"), tr("Please enter how wide the picture should be, or its DPI."))
        launchBusy(Busy(tr("Preparing your picture…"))) {
            val source = withContext(renderDispatcher) { services.loader.openImage(doc.bytes, widthMm) }
            _state.update { it.copy(source = source, pageSizes = listOf(source.pageSize(0))) }
            go(Step.PRINTER)
        }
    }

    // ------------------------------------------------------------------ layers

    fun toggleLayer(ref: PdfRef) = _state.update {
        it.copy(selectedLayers = if (ref in it.selectedLayers) it.selectedLayers - ref else it.selectedLayers + ref)
    }

    fun setAllLayers(on: Boolean) = _state.update { s ->
        s.copy(selectedLayers = if (on) s.doc?.layers?.map { it.ref }?.toSet() ?: emptySet() else emptySet())
    }

    fun confirmLayers() {
        val s = _state.value
        val doc = s.doc ?: return
        if (s.selectedLayers.isEmpty()) return showError(tr("Pick at least one"), tr("Choose the sizes (layers) you want to print."))
        launchBusy(Busy(tr("Hiding the sizes you don't need…"))) {
            val allDefault = doc.layers.all { (it.ref in s.selectedLayers) == it.defaultOn }
            val source = if (allDefault) doc.source!! else {
                val rewritten = withContext(Dispatchers.Default) { OptionalContent.withVisibleLayers(doc.bytes, s.selectedLayers) }
                withContext(renderDispatcher) { services.loader.openPdf(rewritten) }
            }
            _state.update { it.copy(source = source, pagePlans = null) }
            go(Step.PRINTER)
        }
    }

    // ------------------------------------------------------------------ printer

    fun selectPrinter(id: String) {
        _state.update { it.copy(selectedPrinterId = id, caps = null, directPlan = null, profile = null) }
    }

    /** Paper for this print only; the default is changed in Settings. */
    fun selectPaper(paper: PaperSize) {
        _state.update { it.copy(paper = paper, paperChosenByUser = true, profile = null, pagePlans = null) }
    }

    fun refreshPrinters() {
        services.discovery.stop()
        services.discovery.start()
    }

    /** Adds a printer by IP address or host name; checks common IPP paths. */
    fun addManualPrinter(address: String, onDone: (Boolean) -> Unit = {}) {
        val raw = address.trim().removePrefix("http://").removePrefix("ipp://").removePrefix("ipps://").trimEnd('/')
        if (raw.isEmpty()) return
        launchBusy(Busy(tr("Looking for a printer at {0}…", raw), cancellable = true)) {
            val hostPort = raw.substringBefore('/')
            val explicitPath = raw.substringAfter('/', "").takeIf { it.isNotEmpty() }
            val host = if (hostPort.count { it == ':' } == 1) hostPort.substringBefore(':') else hostPort
            val port = if (hostPort.count { it == ':' } == 1) hostPort.substringAfter(':').toIntOrNull() ?: 631 else 631
            val paths = listOfNotNull(explicitPath, "ipp/print", "ipp/printer", "ipp", "printers/printer").distinct()
            var found: Pair<String, PrinterCapabilities>? = null
            for (path in paths) {
                val uri = IppClient.printerUri(host, port, path)
                val caps = runCatching { withTimeout(8000) { ipp.getPrinterAttributes(uri) } }.getOrNull()
                if (caps != null) { found = path to caps; break }
            }
            if (found == null) {
                onDone(false)
                showError(tr("No printer found"), tr("We couldn't find a printer at {0}. Check the address on the printer's network settings page, and that the phone is on the same Wi-Fi.", raw))
                return@launchBusy
            }
            val (path, caps) = found
            val info = PrinterInfo(
                id = "manual:$host:$port/$path",
                name = caps.info?.takeIf { it.isNotBlank() } ?: caps.makeAndModel ?: host,
                host = host, port = port, resourcePath = path, makeAndModel = caps.makeAndModel, manual = true,
            )
            prefs.manualPrinters = prefs.manualPrinters.filterNot { it.id == info.id } + info
            _state.update { s -> s.copy(printers = (s.printers.filterNot { it.id == info.id } + info), selectedPrinterId = info.id, caps = caps) }
            onDone(true)
        }
    }

    fun removeManualPrinter(id: String) {
        prefs.manualPrinters = prefs.manualPrinters.filterNot { it.id == id }
        _state.update { s -> s.copy(printers = s.printers.filterNot { it.id == id }, selectedPrinterId = s.selectedPrinterId.takeUnless { it == id }) }
    }

    private fun directSettings() = DirectSettings(prefs.formatPreference, prefs.highQuality, prefs.borderless)

    /** Connects to the chosen printer, reads what it can do, and loads its calibration for this paper. */
    fun continueFromPrinter() {
        val s = _state.value
        val id = s.selectedPrinterId ?: return showError(tr("Choose a printer"), tr("Tap your printer in the list, or choose the phone's print dialog."))
        prefs.lastPrinterId = id
        if (s.usingSystemDialog) {
            if (services.systemPrint == null) return showError(tr("Not available"), tr("This device has no print dialog."))
            val profile = profiles.applicable(SYSTEM_PRINTER_ID, s.paper.id, Backend.SYSTEM, false)
            _state.update { it.copy(profile = profile, caps = null, directPlan = null) }
            enterTestPrint()
            return
        }
        val printer = s.selectedPrinter ?: return
        launchBusy(Busy(tr("Talking to {0}…", printer.name), cancellable = true)) {
            val caps = withTimeout(20_000) { ipp.getPrinterAttributes(printer.uri) }
            val paper = if (!s.paperChosenByUser) caps.defaultPaper()?.takeIf { it in PaperSize.HOME } ?: s.paper else s.paper
            val plan = direct.planFor(caps, paper, directSettings())
            if (plan == null) {
                _state.update { it.copy(caps = caps) }
                showError(
                    tr("Let's use the phone's print dialog"),
                    tr("{0} can't receive pages directly from us. You can still print through the phone's print dialog, and we'll correct the size after a test print.", printer.name),
                    tr("Use print dialog"),
                ) { selectPrinter(SYSTEM_PRINTER_ID); continueFromPrinter() }
                return@launchBusy
            }
            val profile = profiles.applicable(printer.id, paper.id, Backend.DIRECT, plan.borderless)
            _state.update { it.copy(caps = caps, directPlan = plan, paper = paper, profile = profile, pagePlans = null) }
            enterTestPrint()
        }
    }

    private fun enterTestPrint() {
        val s = _state.value
        // Default test page: page 1 of the pattern; our sheet if there's no pattern.
        _state.update { it.copy(useCalibrationSheet = s.source == null || s.useCalibrationSheet, testPage = s.testPage.coerceIn(0, maxOf(0, (s.source?.pageCount ?: 1) - 1))) }
        go(Step.TEST_PRINT)
    }

    // ------------------------------------------------------------------ test print

    fun setTestPage(index: Int) = _state.update { it.copy(testPage = index.coerceIn(0, maxOf(0, (it.source?.pageCount ?: 1) - 1))) }
    fun setUseCalibrationSheet(on: Boolean) = _state.update { it.copy(useCalibrationSheet = on || it.source == null) }

    /** Sheets for the test print, at the given paper and correction. */
    fun testSheets(s: UiState, paper: PaperSize, correction: Correction): List<SheetPlan> {
        if (s.useCalibrationSheet || s.source == null) {
            return listOf(PrintPlanner.calibrationSheet(paper, s.imperial, correction))
        }
        val plan = PrintPlanner.planPage(s.source, s.testPage, PrintOptions(paper, s.margins, correction, skipBlankTiles = true, addAssemblyMap = false))
        // For a huge page, test with the first printed tile (the map sheet comes first, so skip it).
        return listOf(plan.sheets.firstOrNull { it.kind != app.sewtrue.render.SheetKind.MAP } ?: plan.sheets.first())
    }

    fun printTestPage() {
        val s = _state.value
        val source = s.source
        launchBusy(Busy(tr("Printing your test page…"), cancellable = true)) {
            val result = runPrint(jobName = tr("SewTrue test page"), s.source) { paper, correction -> testSheets(_state.value, paper, correction) }
            if (result != null) {
                val (paper, correction) = result
                val targets = PrintPlanner.calibrationTargets(s.imperial)
                val testCtx = TestContext(
                    printerId = if (s.usingSystemDialog) SYSTEM_PRINTER_ID else s.selectedPrinterId ?: "",
                    printerName = if (s.usingSystemDialog) tr("Phone's print dialog") else s.printerDisplayName,
                    paper = paper, backend = s.backend, borderless = s.directPlan?.borderless ?: false,
                    correction = correction, calibrationSheet = s.useCalibrationSheet || source == null,
                )
                val unit = if (s.imperial) LengthUnit.INCH else LengthUnit.CM
                // Our sheet has a known line length; for pattern squares keep what was chosen last time.
                val expected = if (testCtx.calibrationSheet) targets.lineMm else s.measure.expectedMm.takeUnless { s.lastTest?.calibrationSheet == true }
                _state.update {
                    it.copy(lastTest = testCtx, paper = paper, measure = MeasureForm(unit = unit, expectedMm = expected, expectedFixed = testCtx.calibrationSheet), outcome = null)
                }
                go(Step.MEASURE)
            }
        }
    }

    /**
     * Runs a print through the active backend. [sheets] receives the paper and the correction to use.
     * Returns (paper, correction used) or null if cancelled.
     */
    private suspend fun runPrint(jobName: String, source: DocumentSource?, sheets: suspend (PaperSize, Correction) -> List<SheetPlan>): Pair<PaperSize, Correction>? {
        val s = _state.value
        val src = source ?: app.sewtrue.render.EmptyDocument
        if (s.usingSystemDialog) {
            val sys = services.systemPrint ?: throw IllegalStateException(tr("No print dialog on this device"))
            _state.update { it.copy(busy = Busy(tr("Opening the print dialog…"), tr("Choose your printer and paper, then tap Print."))) }
            var usedCorrection = Correction.NONE
            val result = sys.print(jobName, src) { paper ->
                val corr = profiles.applicable(SYSTEM_PRINTER_ID, paper.id, Backend.SYSTEM, false)?.correction ?: Correction.NONE
                usedCorrection = corr
                withContext(renderDispatcher) { sheets(paper, corr) }
            }
            return when (result) {
                is SystemPrintResult.Sent -> {
                    val paper = result.paper ?: s.paper
                    _state.update { it.copy(profile = profiles.applicable(SYSTEM_PRINTER_ID, paper.id, Backend.SYSTEM, false)) }
                    paper to usedCorrection
                }
                SystemPrintResult.Cancelled -> null
                is SystemPrintResult.Failed -> throw IllegalStateException(result.message)
            }
        }
        val printer = s.selectedPrinter ?: throw IllegalStateException(tr("No printer chosen"))
        val caps = s.caps ?: withTimeout(20_000) { ipp.getPrinterAttributes(printer.uri) }
        val plan = s.directPlan ?: direct.planFor(caps, s.paper, directSettings()) ?: throw IllegalStateException(tr("This printer can't receive pages directly."))
        val correction = s.correction
        services.keepAwake.start(_state.value.busy?.title ?: tr("Printing your pattern…"), tr("Keep the printer switched on until all pages are out."))
        try {
            return runDirect(s, src, printer, caps, plan, correction, jobName, sheets)
        } finally {
            services.keepAwake.stop()
        }
    }

    private suspend fun runDirect(
        s: UiState, src: DocumentSource, printer: app.sewtrue.print.PrinterInfo, caps: app.sewtrue.ipp.PrinterCapabilities,
        plan: DirectPlan, correction: Correction, jobName: String, sheets: suspend (PaperSize, Correction) -> List<SheetPlan>,
    ): Pair<PaperSize, Correction> {
        val list = withContext(renderDispatcher) {
            _state.update { it.copy(busy = it.busy?.copy(detail = tr("Getting the pages ready…"))) }
            sheets(s.paper, correction)
        }
        if (list.isEmpty()) throw IllegalStateException(tr("Nothing to print: all pages are empty."))
        val path = withContext(renderDispatcher) {
            direct.renderDocument(list, src, plan, s.paper, caps.mediaKeywordFor(s.paper)) { p ->
                if (p is PrintProgress.Preparing) {
                    _state.update { it.copy(busy = it.busy?.copy(detail = tr("Preparing sheet {0} of {1}…", p.sheet, p.total), progress = (p.sheet - 1f) / p.total)) }
                }
            }
        }
        try {
            _state.update { it.copy(busy = it.busy?.copy(detail = tr("Sending to {0}…", printer.name), progress = null)) }
            val report = direct.send(printer.uri, caps, plan, s.paper, path, jobName) { p ->
                when (p) {
                    PrintProgress.Printing -> _state.update { it.copy(busy = it.busy?.copy(detail = tr("Your printer is printing…"))) }
                    else -> {}
                }
            }
            _state.update { it.copy(doneCompleted = report.completed, doneNotes = report.notes, printedSheets = list.size) }
        } finally {
            runCatching { SystemFileSystem.delete(Path(path), mustExist = false) }
        }
        return s.paper to correction
    }

    fun skipToPrintAll() = enterPrintAll()

    // ------------------------------------------------------------------ measuring

    fun updateMeasure(transform: (MeasureForm) -> MeasureForm) = _state.update { it.copy(measure = transform(it.measure).copy(error = null)) }

    /** "No, it's a bit off": open the adjustment page, starting the dials at the expected size. */
    fun openAdjust() {
        _state.update { s ->
            val m = s.measure
            s.copy(measure = m.copy(widthMm = m.widthMm ?: m.expectedMm, heightMm = m.heightMm ?: m.expectedMm, error = null))
        }
        go(Step.ADJUST)
    }

    fun setExpected(mm: Double) = updateMeasure { m ->
        // Dials follow the new expected size until the person has moved them away from the old one.
        val follow = m.widthMm == null || m.widthMm == m.expectedMm
        m.copy(
            expectedMm = mm,
            widthMm = if (follow) mm else m.widthMm,
            heightMm = if (m.heightMm == null || m.heightMm == m.expectedMm) mm else m.heightMm,
        )
    }

    fun setMeasureUnit(unit: LengthUnit) = updateMeasure { it.copy(unit = unit) }

    fun itsCorrect() {
        val t = _state.value.lastTest ?: return
        saveProfile(t, t.correction)
        _state.update { it.copy(outcome = CalibrationOutcome.AlreadyCorrect(t.correction)) }
        go(Step.RESULT)
    }

    fun submitMeasurement() {
        val s = _state.value
        val t = s.lastTest ?: return
        val m = s.measure
        val expected = m.expectedMm
        val w = m.widthMm
        val h = if (m.heightSameAsWidth) null else m.heightMm
        if (expected == null || expected <= 0) return _state.update { it.copy(measure = m.copy(error = tr("First choose what the square should measure."))) }
        if (w == null) return _state.update { it.copy(measure = m.copy(error = tr("Set what you measured across."))) }
        val outcome = CalibrationMath.evaluate(AxisMeasurement(expected, w), h?.let { AxisMeasurement(expected, it) }, t.correction)
        when (outcome) {
            is CalibrationOutcome.Invalid -> _state.update { it.copy(measure = m.copy(error = outcome.reason)) }
            is CalibrationOutcome.Suspicious -> _state.update { it.copy(suspicious = outcome) }
            is CalibrationOutcome.AlreadyCorrect -> { saveProfile(t, t.correction); _state.update { it.copy(outcome = outcome) }; go(Step.RESULT) }
            is CalibrationOutcome.Corrected -> { saveProfile(t, outcome.correction); _state.update { it.copy(outcome = outcome) }; go(Step.RESULT) }
        }
    }

    /** Answer to "is the paper A4 or Letter?" after a suspicious measurement. */
    fun resolveSuspicious(choice: PaperSize?) {
        val s = _state.value
        val sus = s.suspicious ?: return
        val t = s.lastTest ?: return
        _state.update { it.copy(suspicious = null) }
        if (choice == null) {
            val corr = CalibrationMath.accept(sus)
            saveProfile(t, corr)
            _state.update { it.copy(outcome = CalibrationOutcome.Corrected(corr, sus.printerScaleX, sus.printerScaleY)) }
            go(Step.RESULT)
        } else if (choice != t.paper) {
            selectPaper(choice)
            showError(
                tr("Let's print again on {0}", choice.displayName),
                tr("The test was set up for {0}. We've switched to {1}. Print the test page again and measure once more.", t.paper.displayName, choice.displayName),
                tr("Print test again"),
            ) { dismissMessage(); if (_state.value.usingSystemDialog) enterTestPrint() else continueFromPrinter() }
        } else {
            showError(
                tr("Let's measure again"),
                tr("The paper matches, so the difference is unusually big. Please check you measured the test square (not the whole page) and that the units are right, then try again."),
            )
        }
    }

    private fun saveProfile(t: TestContext, correction: Correction) {
        val p = PrinterProfile(
            printerId = t.printerId, printerName = t.printerName, paperId = t.paper.id,
            scaleX = correction.scaleX, scaleY = correction.scaleY, backend = t.backend.name,
            borderless = t.borderless, lastVerifiedMillis = currentTimeMillis(), verified = true,
        )
        profiles.save(p)
        _state.update { it.copy(profile = p) }
    }

    fun printTestAgain() {
        _state.update { it.copy(outcome = null) }
        go(Step.TEST_PRINT)
    }

    // ------------------------------------------------------------------ print all

    fun goPrintAll() = enterPrintAll()

    private fun enterPrintAll() {
        val s = _state.value
        if (s.source == null) {
            // Calibration only: nothing else to print.
            goHome()
            return
        }
        go(Step.PRINT_ALL)
        replan()
    }

    fun setPageSelection(text: String) {
        _state.update { it.copy(pageSelection = text) }
        replan()
    }

    /** "1-3, 5" → [0,1,2,4]; empty → all pages. Returns null if the text is invalid. */
    fun parsePages(text: String, count: Int): List<Int>? {
        if (text.isBlank()) return (0 until count).toList()
        val out = LinkedHashSet<Int>()
        for (part in text.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }) {
            val range = part.split('-', '–')
            when (range.size) {
                1 -> out.add((range[0].toIntOrNull() ?: return null) - 1)
                2 -> {
                    val a = range[0].toIntOrNull() ?: return null
                    val b = range[1].toIntOrNull() ?: count
                    if (a > b) return null
                    for (i in a..b) out.add(i - 1)
                }
                else -> return null
            }
        }
        return out.filter { it in 0 until count }.takeIf { it.isNotEmpty() }
    }

    private var planJob: Job? = null

    private fun replan() {
        val s = _state.value
        val source = s.source ?: return
        val pages = parsePages(s.pageSelection, source.pageCount) ?: return _state.update { it.copy(pagePlans = emptyList()) }
        planJob?.cancel()
        _state.update { it.copy(pagePlans = null) }
        planJob = scope.launch {
            val plans = withContext(renderDispatcher) {
                PrintPlanner.planDocument(source, pages, PrintOptions(s.paper, s.margins, s.correction))
            }
            _state.update { it.copy(pagePlans = plans) }
        }
    }

    fun printAll() {
        val s = _state.value
        val source = s.source ?: return
        val pages = parsePages(s.pageSelection, source.pageCount) ?: return showError(tr("Check the pages"), tr("Type pages like 1-3, 5 — or leave it empty to print everything."))
        launchBusy(Busy(tr("Printing your pattern…"), cancellable = true)) {
            val result = runPrint(s.doc?.name ?: tr("Pattern"), source) { paper, correction ->
                PrintPlanner.planDocument(source, pages, PrintOptions(paper, if (paper == s.paper) s.margins else Margins.TYPICAL, correction)).flatMap { it.sheets }
            }
            if (result != null) {
                if (s.usingSystemDialog) _state.update { it.copy(doneCompleted = false, doneNotes = emptyList(), printedSheets = it.totalSheets) }
                go(Step.DONE)
            }
        }
    }

    // ------------------------------------------------------------------ previews

    /** Renders a sheet for preview at roughly [widthPx] pixels wide. Returns ARGB pixels and size. */
    suspend fun renderPreview(sheet: SheetPlan, widthPx: Int): Triple<IntArray, Int, Int>? {
        val source = _state.value.source ?: app.sewtrue.render.EmptyDocument
        return withContext(renderDispatcher) {
            runCatching {
                val dpi = (widthPx / (sheet.sheet.width / 25.4)).toInt().coerceIn(8, 150)
                val composer = SheetComposer(source)
                val (w, h) = composer.sheetPixelSize(sheet, dpi)
                Triple(composer.renderFull(sheet, dpi), w, h)
            }.getOrNull()
        }
    }

    /** Raw page preview (no paper), for the page picker. */
    suspend fun renderPagePreview(index: Int, widthPx: Int): Triple<IntArray, Int, Int>? {
        val source = _state.value.source ?: return null
        return withContext(renderDispatcher) {
            runCatching {
                val size = source.pageSize(index)
                val ppm = widthPx / size.width
                val h = (size.height * ppm).toInt().coerceAtLeast(1)
                Triple(source.render(index, widthPx, h, ppm, ppm, 0.0, 0.0), widthPx, h)
            }.getOrNull()
        }
    }

    // ------------------------------------------------------------------ advanced

    fun setForceSystemDialog(on: Boolean) { prefs.forceSystemDialog = on; refreshPrefs() }
    fun setFormatPreference(p: FormatPreference) { prefs.formatPreference = p; refreshPrefs(); _state.update { it.copy(directPlan = null) } }
    fun setHighQuality(on: Boolean) { prefs.highQuality = on; refreshPrefs(); _state.update { it.copy(directPlan = null) } }
    fun setBorderless(on: Boolean) { prefs.borderless = on; refreshPrefs(); _state.update { it.copy(directPlan = null, profile = null) } }
    fun setMaterialYou(on: Boolean) { prefs.useMaterialYou = on; refreshPrefs() }
    private fun refreshPrefs() = _state.update { it.copy(prefs = snapshotPrefs()) }

    fun resetCalibration(printerId: String? = null) {
        if (printerId == null) profiles.clear() else profiles.remove(printerId)
        _state.update { it.copy(profile = null) }
    }

    /** Fetches fresh printer details for the Advanced screen. */
    fun loadPrinterDetails() {
        val printer = _state.value.selectedPrinter ?: return showError(tr("No printer chosen"), tr("Choose a printer first."))
        launchBusy(Busy(tr("Asking {0} for its details…", printer.name), cancellable = true)) {
            val caps = withTimeout(20_000) { ipp.getPrinterAttributes(printer.uri) }
            _state.update { it.copy(caps = caps, directPlan = direct.planFor(caps, it.paper, directSettings())) }
        }
    }
}
