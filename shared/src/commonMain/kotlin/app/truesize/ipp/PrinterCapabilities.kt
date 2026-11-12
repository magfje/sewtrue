package app.truesize.ipp

import app.truesize.i18n.tr
import app.truesize.paper.Margins
import app.truesize.paper.PaperSize
import app.truesize.paper.SizeMm
import kotlin.math.abs

/** One entry in media-col-database / media-col-ready: a size with its margins. Units: 1/100 mm. */
data class MediaColEntry(
    val xDimension: Int?,
    val yDimension: Int?,
    val xRange: IntRange?,
    val yRange: IntRange?,
    val top: Int?,
    val bottom: Int?,
    val left: Int?,
    val right: Int?,
    val source: String?,
    val type: String?,
) {
    val isBorderless: Boolean get() = top == 0 && bottom == 0 && left == 0 && right == 0
    val margins: Margins?
        get() = if (top == null || bottom == null || left == null || right == null) null
        else Margins(top / 100.0, bottom / 100.0, left / 100.0, right / 100.0)

    fun matches(paper: PaperSize, toleranceHundredths: Int = 150): Boolean {
        if (xDimension != null && yDimension != null) {
            return abs(xDimension - paper.ippX) <= toleranceHundredths && abs(yDimension - paper.ippY) <= toleranceHundredths
        }
        if (xRange != null && yRange != null) return paper.ippX in xRange && paper.ippY in yRange
        return false
    }
}

enum class RasterFormat(val mimeType: String) {
    PWG("image/pwg-raster"),
    URF("image/urf"),
    PDF("application/pdf"),
}

/** What a printer told us about itself in Get-Printer-Attributes. */
data class PrinterCapabilities(
    val makeAndModel: String?,
    val printerName: String?,
    val info: String?,
    val uuid: String?,
    val state: Int?,
    val stateReasons: List<String>,
    val stateMessage: String?,
    val isAcceptingJobs: Boolean?,
    val documentFormats: List<String>,
    val mediaSupported: List<String>,
    val mediaDefault: String?,
    val mediaReady: List<String>,
    val mediaColDatabase: List<MediaColEntry>,
    val mediaColReady: List<MediaColEntry>,
    val marginsSupported: Map<String, List<Int>>,
    val printScalingSupported: List<String>,
    val printScalingDefault: String?,
    val printerResolutions: List<IppValue.Resolution>,
    val pwgRasterResolutions: List<IppValue.Resolution>,
    val pwgRasterTypes: List<String>,
    val urfSupported: List<String>,
    val colorModes: List<String>,
    val printQualities: List<Int>,
    val operationsSupported: List<Int>,
    val ippVersions: List<String>,
    val jobCreationAttributes: List<String>,
    val raw: IppMessage?,
) {
    val supportsPwg get() = documentFormats.any { it.equals(RasterFormat.PWG.mimeType, true) }
    val supportsUrf get() = documentFormats.any { it.equals(RasterFormat.URF.mimeType, true) } || urfSupported.isNotEmpty()
    val supportsPdf get() = documentFormats.any { it.equals(RasterFormat.PDF.mimeType, true) }
    val supportsPrintScalingNone get() = "none" in printScalingSupported
    val supportsColor get() = colorModes.isEmpty() || colorModes.any { it == "color" || it == "auto" } ||
        urfSupported.any { it.startsWith("SRGB") } || pwgRasterTypes.any { it.startsWith("srgb") }
    val supportsValidateJob get() = IppOperation.VALIDATE_JOB in operationsSupported
    val supportsMediaCol get() = mediaColDatabase.isNotEmpty() || mediaColReady.isNotEmpty() ||
        jobCreationAttributes.contains("media-col")
    val isCanon get() = makeAndModel?.contains("canon", ignoreCase = true) == true

    /** Resolutions (dpi) offered for URF, from tokens like "RS300" or "RS300-600". */
    val urfResolutions: List<Int>
        get() = urfSupported.filter { it.startsWith("RS") }.flatMap { tok ->
            tok.removePrefix("RS").split('-').mapNotNull { it.toIntOrNull() }
        }

    /** Papers the printer knows, mapped to our list (unknown names are kept as custom sizes). */
    fun knownPapers(): List<PaperSize> {
        val names = (mediaReady + mediaSupported).distinct()
        val papers = names.mapNotNull { PaperSize.fromPwgName(it) }
            .filter { it.widthMm in 50.0..1300.0 && it.heightMm in 50.0..1300.0 }
            .distinctBy { it.id }
        return papers
    }

    fun defaultPaper(): PaperSize? = (mediaReady.firstOrNull() ?: mediaDefault)?.let { PaperSize.fromPwgName(it) }
        ?.let { p -> PaperSize.match(p.size) ?: p }

    fun supportsBorderless(paper: PaperSize): Boolean =
        (mediaColDatabase + mediaColReady).any { it.matches(paper) && it.isBorderless }

    /**
     * Smallest non-borderless margins for this paper. Falls back to media-*-margin-supported,
     * then to typical inkjet margins.
     */
    fun marginsFor(paper: PaperSize): Margins {
        val entries = (mediaColReady + mediaColDatabase).filter { it.matches(paper) && !it.isBorderless }
        val fromEntries = entries.mapNotNull { it.margins }
            .minByOrNull { it.top + it.bottom + it.left + it.right }
        if (fromEntries != null) return fromEntries
        fun smallestNonZero(key: String) = marginsSupported[key]?.filter { it > 0 }?.minOrNull()?.div(100.0)
        val t = smallestNonZero("media-top-margin-supported")
        val b = smallestNonZero("media-bottom-margin-supported")
        val l = smallestNonZero("media-left-margin-supported")
        val r = smallestNonZero("media-right-margin-supported")
        if (t != null && b != null && l != null && r != null) return Margins(t, b, l, r)
        return Margins.TYPICAL
    }

    /** media-col entry to send for this paper; borderless if requested and available. */
    fun mediaColFor(paper: PaperSize, borderless: Boolean): MediaColEntry? {
        val candidates = (mediaColReady + mediaColDatabase).filter { it.matches(paper) }
        return if (borderless) candidates.firstOrNull { it.isBorderless } else candidates.firstOrNull { !it.isBorderless }
    }

    /** PWG media keyword the printer uses for this paper (falls back to our canonical name). */
    fun mediaKeywordFor(paper: PaperSize): String {
        val all = (mediaReady + mediaSupported).distinct()
        return all.firstOrNull { name ->
            PaperSize.parsePwgDimensions(name)?.approxEquals(SizeMm(paper.widthMm, paper.heightMm), 1.0) == true
        } ?: paper.pwgName
    }

    /** Pick a raster resolution close to the target (default 300 dpi). */
    fun chooseResolution(format: RasterFormat, preferHigh: Boolean): Int {
        val options = when (format) {
            RasterFormat.PWG -> pwgRasterResolutions.filter { it.units == IppValue.Resolution.DPI && it.x == it.y }.map { it.x }
            RasterFormat.URF -> urfResolutions
            RasterFormat.PDF -> printerResolutions.filter { it.units == IppValue.Resolution.DPI }.map { it.x }
        }.distinct().sorted()
        if (options.isEmpty()) return 300
        val target = if (preferHigh) 600 else 300
        return options.firstOrNull { it == target }
            ?: options.filter { it >= target }.minOrNull()
            ?: options.max()
    }

    /** Human description of the printer state. */
    fun friendlyState(): String? {
        val reasons = stateReasons.filter { it != "none" }
        return when {
            reasons.any { it.startsWith("media-empty") || it.startsWith("media-needed") } -> tr("Out of paper")
            reasons.any { it.startsWith("media-jam") } -> tr("Paper is stuck")
            reasons.any { it.startsWith("marker-supply-empty") || it.startsWith("toner-empty") } -> tr("Out of ink")
            reasons.any { it.startsWith("marker-supply-low") || it.startsWith("toner-low") } -> tr("Ready (ink is low)")
            reasons.any { it.startsWith("door-open") || it.startsWith("cover-open") } -> tr("A cover is open")
            state == 5 -> tr("Paused")
            state == 4 -> tr("Busy printing")
            state == 3 -> tr("Ready")
            else -> null
        }
    }

    companion object {
        fun fromResponse(msg: IppMessage): PrinterCapabilities {
            val g = msg.printerAttributes ?: IppGroup(IppTag.PRINTER_ATTRIBUTES)
            fun strings(name: String) = g[name]?.strings ?: emptyList()
            fun string(name: String) = g[name]?.strings?.firstOrNull()
            fun ints(name: String) = g[name]?.ints ?: emptyList()
            fun resolutions(name: String) = g[name]?.values?.filterIsInstance<IppValue.Resolution>() ?: emptyList()
            fun mediaCols(name: String) = g[name]?.values?.filterIsInstance<IppValue.Collection>()?.map(::parseMediaCol) ?: emptyList()
            val marginKeys = listOf("media-top-margin-supported", "media-bottom-margin-supported", "media-left-margin-supported", "media-right-margin-supported")
            return PrinterCapabilities(
                makeAndModel = string("printer-make-and-model"),
                printerName = string("printer-name"),
                info = string("printer-info"),
                uuid = string("printer-uuid"),
                state = ints("printer-state").firstOrNull(),
                stateReasons = strings("printer-state-reasons"),
                stateMessage = string("printer-state-message"),
                isAcceptingJobs = (g["printer-is-accepting-jobs"]?.value as? IppValue.BoolValue)?.value,
                documentFormats = strings("document-format-supported"),
                mediaSupported = strings("media-supported"),
                mediaDefault = string("media-default"),
                mediaReady = strings("media-ready"),
                mediaColDatabase = mediaCols("media-col-database"),
                mediaColReady = mediaCols("media-col-ready"),
                marginsSupported = marginKeys.associateWith { ints(it) },
                printScalingSupported = strings("print-scaling-supported"),
                printScalingDefault = string("print-scaling-default"),
                printerResolutions = resolutions("printer-resolution-supported"),
                pwgRasterResolutions = resolutions("pwg-raster-document-resolution-supported"),
                pwgRasterTypes = strings("pwg-raster-document-type-supported"),
                urfSupported = strings("urf-supported"),
                colorModes = strings("print-color-mode-supported"),
                printQualities = ints("print-quality-supported"),
                operationsSupported = ints("operations-supported"),
                ippVersions = strings("ipp-versions-supported"),
                jobCreationAttributes = strings("job-creation-attributes-supported"),
                raw = msg,
            )
        }

        fun parseMediaCol(c: IppValue.Collection): MediaColEntry {
            val size = c["media-size"]?.value as? IppValue.Collection
            fun dim(name: String): Pair<Int?, IntRange?> = when (val v = size?.get(name)?.value) {
                is IppValue.IntValue -> v.value to null
                is IppValue.Range -> null to (v.lower..v.upper)
                else -> null to null
            }
            val (x, xr) = dim("x-dimension")
            val (y, yr) = dim("y-dimension")
            fun int(name: String) = (c[name]?.value as? IppValue.IntValue)?.value
            fun str(name: String) = c[name]?.strings?.firstOrNull()
            return MediaColEntry(
                x, y, xr, yr,
                int("media-top-margin"), int("media-bottom-margin"), int("media-left-margin"), int("media-right-margin"),
                str("media-source"), str("media-type"),
            )
        }
    }
}
