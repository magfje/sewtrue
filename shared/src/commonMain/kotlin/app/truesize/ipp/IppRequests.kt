package app.truesize.ipp

import app.truesize.paper.PaperSize

/** Job settings that matter for exact-size printing. */
data class JobOptions(
    val jobName: String,
    val format: RasterFormat,
    val paper: PaperSize,
    val borderless: Boolean,
    val color: Boolean,
    val copies: Int = 1,
    val highQuality: Boolean = false,
    /** Send print-scaling=none (we only skip it if the printer rejects it). */
    val printScalingNone: Boolean = true,
    /** Send media-col with exact size (and margins). If false, only the "media" keyword is sent. */
    val useMediaCol: Boolean = true,
    /** Media keyword the printer uses for [paper]. */
    val mediaKeyword: String = paper.pwgName,
    /** Margins to request (1/100 mm) when not borderless; null leaves them to the printer. */
    val marginsHundredths: IntArray? = null,
    val fidelity: Boolean = false,
)

object IppRequests {
    const val USER_NAME = "TrueSize"

    /** The attributes we read to decide how to print. */
    val PRINTER_ATTRIBUTES_WANTED = listOf(
        "printer-make-and-model", "printer-name", "printer-info", "printer-uuid", "printer-state",
        "printer-state-reasons", "printer-state-message", "printer-is-accepting-jobs",
        "document-format-supported", "media-supported", "media-default", "media-ready",
        "media-col-database", "media-col-ready", "media-top-margin-supported", "media-bottom-margin-supported",
        "media-left-margin-supported", "media-right-margin-supported", "print-scaling-supported",
        "print-scaling-default", "printer-resolution-supported", "pwg-raster-document-resolution-supported",
        "pwg-raster-document-type-supported", "urf-supported", "print-color-mode-supported",
        "print-quality-supported", "operations-supported", "ipp-versions-supported",
        "job-creation-attributes-supported",
    )

    private fun operationGroup(printerUri: String, vararg extra: IppAttribute) = IppGroup(
        IppTag.OPERATION_ATTRIBUTES,
        mutableListOf(
            IppAttribute.charset("attributes-charset", "utf-8"),
            IppAttribute.language("attributes-natural-language", "en"),
            IppAttribute.uri("printer-uri", printerUri),
            *extra,
        ),
    )

    fun getPrinterAttributes(printerUri: String, requestId: Int, requested: List<String> = PRINTER_ATTRIBUTES_WANTED) = IppMessage(
        code = IppOperation.GET_PRINTER_ATTRIBUTES,
        requestId = requestId,
        groups = listOf(
            operationGroup(
                printerUri,
                IppAttribute.nameValue("requesting-user-name", USER_NAME),
                IppAttribute.keyword("requested-attributes", *requested.toTypedArray()),
            ),
        ),
    )

    fun getJobAttributes(printerUri: String, jobId: Int, requestId: Int) = IppMessage(
        code = IppOperation.GET_JOB_ATTRIBUTES,
        requestId = requestId,
        groups = listOf(
            operationGroup(
                printerUri,
                IppAttribute.integer("job-id", jobId),
                IppAttribute.nameValue("requesting-user-name", USER_NAME),
                IppAttribute.keyword("requested-attributes", "job-state", "job-state-reasons", "job-impressions-completed"),
            ),
        ),
    )

    fun printJob(printerUri: String, requestId: Int, options: JobOptions) =
        jobRequest(IppOperation.PRINT_JOB, printerUri, requestId, options)

    fun validateJob(printerUri: String, requestId: Int, options: JobOptions) =
        jobRequest(IppOperation.VALIDATE_JOB, printerUri, requestId, options)

    private fun jobRequest(op: Int, printerUri: String, requestId: Int, o: JobOptions): IppMessage {
        val opGroup = operationGroup(
            printerUri,
            IppAttribute.nameValue("requesting-user-name", USER_NAME),
            IppAttribute.nameValue("job-name", o.jobName.take(200)),
            IppAttribute.bool("ipp-attribute-fidelity", o.fidelity),
            IppAttribute.mime("document-format", o.format.mimeType),
        )
        val job = IppGroup(IppTag.JOB_ATTRIBUTES)
        if (o.copies > 1) job.attributes.add(IppAttribute.integer("copies", o.copies))
        job.attributes.add(IppAttribute.keyword("sides", "one-sided"))
        job.attributes.add(IppAttribute.keyword("print-color-mode", if (o.color) "color" else "monochrome"))
        job.attributes.add(IppAttribute.enumValue("print-quality", if (o.highQuality) 5 else 4))
        if (o.printScalingNone) job.attributes.add(IppAttribute.keyword("print-scaling", "none"))
        if (o.useMediaCol) {
            val members = mutableListOf(
                IppAttribute.collection(
                    "media-size",
                    IppAttribute.integer("x-dimension", o.paper.ippX),
                    IppAttribute.integer("y-dimension", o.paper.ippY),
                ),
            )
            val m = if (o.borderless) intArrayOf(0, 0, 0, 0) else o.marginsHundredths
            if (m != null) {
                members.add(IppAttribute.integer("media-top-margin", m[0]))
                members.add(IppAttribute.integer("media-bottom-margin", m[1]))
                members.add(IppAttribute.integer("media-left-margin", m[2]))
                members.add(IppAttribute.integer("media-right-margin", m[3]))
            }
            job.attributes.add(IppAttribute("media-col", IppValue.Collection(members)))
        } else {
            job.attributes.add(IppAttribute.keyword("media", o.mediaKeyword))
        }
        return IppMessage(code = op, requestId = requestId, groups = listOf(opGroup, job))
    }

    /** Names of attributes the printer flagged as unsupported in a response. */
    fun unsupportedNames(response: IppMessage): Set<String> =
        response.groupsOf(IppTag.UNSUPPORTED_ATTRIBUTES).flatMap { g -> g.attributes.map { it.name } }.toSet()
}
