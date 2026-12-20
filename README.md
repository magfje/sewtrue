# SewTrue

**Print sewing patterns from your phone at exactly 100%.**

Phone print plugins (Mopria, Canon Print Service, …) usually "fit to page" and shrink every page by 3–6%. A test
square that must be 5 cm comes out at 4.8 cm, and the garment doesn't fit. SewTrue prints straight to the printer
at the exact paper size with scaling turned off. A one-time test print and a ruler confirm (or correct) the result.

The guided flow, in plain language for non-technical people:

**Pick pattern → (choose sizes) → choose printer → print test page → "Does the square measure right?" → print all**

Features in v1:

- PDF patterns and pictures (pictures need a printed width or DPI, which is read from the file when it's there).
- **Size layers:** pick only the sizes you want from layered PDFs. SewTrue turns the other PDF layers off in a temporary copy.
- **Direct printing** to Wi-Fi printers found automatically (Bonjour/mDNS), or added by IP address.
- **Fallback** through Android's own print dialog, with a measured correction applied separately to width and height.
- **First-run setup:** default paper size and metric/imperial units, which can be changed later in **Settings**.
- **Calibration** with a big "It's correct ✓" button, or a separate adjustment page with no keyboard needed: a
  draggable ruler wheel (snaps to ½ mm or 1/16 in), ±1/±5 mm (±1/16, ±1/4 in) buttons, and tap-the-number-to-type in a
  dialog (fractions such as `2 1/8`, `1 15/16`, `2⅛` are accepted). A profile is saved for each printer and paper size.
- Differences of more than 10% trigger a question ("A4 or Letter?") instead of a silent correction.
- **Tiling:** large copy-shop pages (A0 and similar) are split onto A4/Letter sheets. Each sheet has overlap, alignment
  crosses, dashed tape lines and row/column labels. Empty tiles are skipped, and an assembly map is printed first.
- **A4 ↔ Letter mismatch:** pages stay at 100%, centred, with a clear warning about the cropped edge.
- Preview with the printer's unprintable edges striped.
- Open with / Share to SewTrue for PDFs and images, light and dark mode, an optional Material You theme, and accessible
  touch targets, labels and dynamic type.
- **English and Norwegian (bokmål)** everywhere: screens, messages and the text printed on tiles, maps and the test
  sheet. The language follows the phone or can be chosen in Settings, with decimal commas in Norwegian.
- A hidden **Advanced** screen with printer details, add-by-IP, a "force print dialog" switch, format and quality
  options, and calibration reset.

## Install on a phone

Download `SewTrue-v1.3.1.apk` from the GitHub release, open it on the phone and allow
"install unknown apps" for your browser or file manager. Or use adb:

```bash
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

The phone must be on the same Wi-Fi as the printer.

## Build

Requirements: JDK 17+ (21 recommended), Android SDK with platform 36 and build-tools. The Gradle wrapper does the rest.

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :shared:allTests            # unit + end-to-end tests (JVM)
./gradlew :shared:testDebugUnitTest   # the same common tests on the Android unit-test runtime
./gradlew :androidApp:assembleDebug   # → androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

On the development machine Gradle runs on `~/.jdks/jdk-21*`, set as `org.gradle.java.home` in
`~/.gradle/gradle.properties`, because Gradle 8.14 does not run on the JDK 25 bundled with Android Studio.

### Testing without a printer

```bash
python3 tools/make_sample_pdfs.py samples      # layered A4, A0 copy-shop and Letter sample patterns
python3 tools/fake_ipp_printer.py --port 8631 --out jobs
```

`fake_ipp_printer.py` is an independent fake AirPrint/IPP Everywhere printer. It has its own IPP parser and
URF/PWG decoder, saves every page as a PNG, and prints the measured ink box in mm. In the Android emulator, add the
printer by address `10.0.2.2:8631`. Add `--rate 50` (KB/s) and/or `--stall 150` (seconds) to make it take in jobs like a
slow inkjet, to check that long jobs survive a locked screen or a printer that pauses mid-page.

## Architecture

```
shared/                         Kotlin Multiplatform: everything except platform glue
  commonMain/app/sewtrue/
    ipp/        IPP/1.1 binary codec (RFC 8010), request builders, printer capabilities, Ktor client
    raster/     PackBits line compression, PWG Raster ("RaS2") and Apple Raster/URF ("UNIRAST") writers
    pdf/        minimal PDF object parser (xref tables and streams, object streams, Flate, repair),
                layer (OCG) listing and incremental-update rewriting of /OCProperties /D
    render/     SheetPlan → exact-size pixels in bands (calibration, rotation, marks, block font, blank detection)
    layout/     PrintPlanner (fit / rotate / crop / tile), TilePlanner, calibration sheet, assembly map
    calibration/ X/Y correction maths and plain-language outcome
    units/      cm/mm/inch parsing with fractions
    i18n/       tr("English text", args) with {0} placeholders + Norwegian dictionary; a test fails on any missing key
    print/      DirectPrinter (IPP raster path), platform service interfaces, profiles and preferences
    app/        AppController: the guided flow as a state machine (StateFlow<UiState>)
    ui/         Compose Multiplatform UI (Material 3): theme, illustrations, screens
  androidMain/  PDFium renderer (io.legere:pdfiumandroid), image source, NsdManager discovery,
                PrintManager fallback (PrintDocumentAdapter), OkHttp engine, actuals
  jvmMain/      actuals so all common tests run on the JVM
  iosMain/      actuals for the iOS roadmap (only compiled with -Psewtrue.enableIos=true on a Mac)
  commonTest/, jvmTest/   unit tests and the fake-printer end-to-end test
androidApp/     Activity, ViewModel host, manifest (share/open intents), adaptive icon
tools/          sample PDF generator, independent fake IPP printer
docs/DECISIONS.md
```

## How printing works

1. **Discovery.** NsdManager browses `_ipp._tcp` and `_ipps._tcp` and resolves each service. The TXT record gives
   `rp` (resource path, usually `ipp/print`), `ty` (model) and `UUID`. The printer URI becomes `ipp://host:631/ipp/print`.
   Add-by-IP tries `ipp/print`, `ipp/printer`, `ipp` and `printers/printer`.
2. **Get-Printer-Attributes.** SewTrue reads `document-format-supported`, `media-supported`, `media-ready`,
   `media-col-database` (sizes plus margins, which also tells us about borderless), `print-scaling-supported`,
   `printer-resolution-supported`, `pwg-raster-document-resolution-supported`, `pwg-raster-document-type-supported`,
   `urf-supported`, `printer-make-and-model`, `operations-supported` and the printer state.
3. **Choosing a format.** Apple Raster (URF) is used when available on Canon printers or when PWG is missing. Otherwise
   PWG Raster is used. The resolution is 300 dpi by default, or 600 dpi in Advanced. Colour is sRGB 24-bit, or 8-bit grey.
4. **Rendering.** Each sheet is a `SheetPlan`: placements of source-page regions plus vector marks. It is rendered
   by PDFium at the exact physical paper size (`round(mm / 25.4 × dpi)` pixels) in 256-row bands, converted, compressed
   with PackBits and written to a temporary file. The calibration correction scales everything around the sheet centre.
5. **Validate-Job, then Print-Job.** The job is sent with `print-scaling=none`, `media-col` (exact `media-size` in
   1/100 mm, and margins 0 for borderless or the printer's own margins otherwise) and `ipp-attribute-fidelity=false`.
   If the printer rejects attributes, the request is relaxed step by step: drop the margins, then use the `media`
   keyword instead of `media-col`, then drop print-scaling. The raster is always exact-size, so a printer has nothing to "fit".
6. **Job tracking.** Get-Job-Attributes is polled until the job completes, so "Printed" is reported only when the
   printer confirms it.
7. **Fallback.** Android PrintManager with a custom PrintDocumentAdapter. It plans the sheets for the paper chosen in
   the dialog, renders them at 200 dpi into a PDF whose pages are exactly that paper size, and pre-scales by the
   calibration stored for "Phone's print dialog" + that paper.

### Size layers

Layers are listed from `/OCProperties /OCGs`, with names and default visibility, in `/Order` order. To print chosen
sizes only, SewTrue appends an **incremental update** to a copy of the PDF. It adds a new revision of the object that
holds the default configuration `/D`, with `/BaseState /ON`, `/ON [chosen]`, `/OFF [others]`, and with `/AS`
(auto-state by usage) and `/RBGroups` removed. A new xref section (classic table or xref stream, matching the file)
points back with `/Prev`. The original bytes are untouched, fonts and images aren't rewritten, and because objects keep
their numbers, string encryption keys stay valid. PDFium then renders the copy.

## Verified vs untested

Verified:

- `:shared:allTests`: 41 tests (39 common + 2 end-to-end). The 39 common tests also pass on the Android unit-test
  runtime (`:shared:testDebugUnitTest`). They cover IPP fixtures and round-trips,
  PWG/URF headers, PackBits, calibration maths, fraction parsing, tiling and blank tiles, layer rewriting (classic and
  compressed object-stream files, repeated revisions, damaged xref) and geometry (rotation, crop, correction).
- An end-to-end Kotlin test with a fake IPP printer: URF and PWG jobs are decoded, and the 5 cm square measures 50 mm
  ± 0.1 mm. Relaxing rejected `media-col` was also exercised.
- On an Android 16 emulator against the independent Python fake printer: the layered PDF printed with only the chosen
  size visible (PDFium honours the rewritten `/D`), 300 dpi URF at exactly 2480×3508 px, the 5 cm square measured
  50.21 mm (stroke included), the 4% correction applied (52.3 mm), A0 tiling with 19 blank tiles skipped plus a map,
  a picture with DPI read from the file, Open-with intents, and the PrintManager fallback ("Save as PDF": Letter page,
  6-inch line measured 152.65 mm including the end ticks).

**Untested:** real Canon hardware (PIXMA/MAXIFY), real Mopria/Canon Print Service plugins, `ipps`-only printers, and
very large or complex real-world pattern PDFs on low-memory phones.

## Known limitations

- Canon borderless printing may enlarge slightly ("extension amount"). The test print shows it and the calibration fixes
  it, or you can turn borderless off in Advanced.
- With a correction above 100%, content near the very edge of a sheet can move into the unprintable margin.
- Encrypted PDFs whose layer config is inside an object stream cannot have layers changed. They print with all layers.
- Password-protected PDFs aren't supported.
- Pages are always printed portrait. Landscape pages are turned a quarter, never scaled.
- The fallback path renders at 200 dpi.
- Certificates are not checked on `ipps` connections to local printers, because printers use self-signed certificates.
  This client is used only for local printers.

## iOS roadmap

The shared module is ready for iOS: all logic and UI live in `commonMain`, and `iosMain` already has actuals for zlib,
dates, colours and images. Still to do:

1. Enable the targets on a Mac with `-Psewtrue.enableIos=true` and add an Xcode app that hosts
   `ComposeUIViewController { SewTrueApp(...) }`.
2. Discovery: `NSNetServiceBrowser`/`Network.framework` browsing `_ipp._tcp` with TXT records (needs
   `NSLocalNetworkUsageDescription` and `NSBonjourServices`).
3. PDF rendering: PDFium for iOS (bblanchon/pdfium-binaries xcframework + cinterop) to keep the same layer behaviour,
   or PDFKit, which honours `/D` too.
4. Fallback: `UIPrintInteractionController` with exact-size pages and the same calibration.
5. Settings via `NSUserDefaultsSettings` and Ktor's Darwin engine (already in the version catalog).

## Licences

PDFium (BSD-3-Clause) via `io.legere:pdfiumandroid` (Apache-2.0). No AGPL code is used (MuPDF was deliberately avoided).
