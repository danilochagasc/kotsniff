package br.com.kotsniff.cli.commands

import br.com.kotsniff.analyzer.AnalysisSettings
import br.com.kotsniff.analyzer.KotSniffEngine
import br.com.kotsniff.analyzer.utils.NumericLiterals
import br.com.kotsniff.cli.config.ConfigLoader
import br.com.kotsniff.cli.config.FileConfig
import br.com.kotsniff.cli.config.NumericOptions
import br.com.kotsniff.cli.config.RemovedSettings
import br.com.kotsniff.cli.interactive.SeverityConfigSession
import br.com.kotsniff.cli.interactive.SeverityConfigurator
import br.com.kotsniff.cli.interactive.SeverityMenuControl
import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.cli.models.ReportConfiguration
import br.com.kotsniff.cli.report.HtmlReportGenerator
import br.com.kotsniff.cli.report.JsonReportGenerator
import br.com.kotsniff.cli.report.MarkdownReportGenerator
import br.com.kotsniff.cli.report.ReportGenerator
import br.com.kotsniff.cli.report.SarifReportGenerator
import br.com.kotsniff.cli.report.TextReportGenerator
import br.com.kotsniff.cli.runner.KotSniffRunner
import br.com.kotsniff.cli.ui.TerminalPrinter
import br.com.kotsniff.cli.utils.BuildInfo
import br.com.kotsniff.cli.utils.GitCheckout
import br.com.kotsniff.core.KotsniffVersion
import br.com.kotsniff.core.enums.Severity
import br.com.kotsniff.core.enums.TestSmell
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.nullableFlag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.mordant.terminal.Terminal
import java.io.File
import java.io.IOException
import kotlin.time.measureTimedValue

/**
 * Clikt command that orchestrates the KotSniff analysis pipeline.
 *
 * Delegates presentation to [TerminalPrinter], report persistence to the
 * `ReportGenerator` implementations, and analysis to [KotSniffRunner].
 *
 * Exit codes:
 * - `0` analysis succeeded and no smells were found (or `--no-fail` was given);
 * - `1` smells were found and `--no-fail` was not given;
 * - `2` the command could not run (invalid target, missing or bad configuration, report that cannot be written).
 */
class AnalyzeCommand :
    CliktCommand(
        name = "kotsniff",
        help = "A Kotlin test smells detector for the Kotest framework.",
    ) {
    private val path by option("-p", "--path", help = "Target directory to analyze").default(".")
    private val format by option(
        "-f",
        "--format",
        help = "Output format",
    ).choice("markdown", "json", "text", "html", "sarif").default("markdown")
    private val output by option("-o", "--output", help = "Output file path")
    private val showDetails by option("--show-details", help = "Print individual test smells to the terminal").flag(default = false)
    private val reportDelay by option(
        "--report-delay",
        help = "Analyse delay(...) calls as Sleepy Test (default: on)",
    ).nullableFlag("--no-report-delay")
    private val exclude by option("-x", "--exclude", help = "Glob pattern of files to exclude (repeatable)").multiple()
    private val disableRule by option("--disable-rule", help = "Rule id or name to disable (repeatable)").multiple()
    private val severity by option(
        "--severity",
        help = "Override a rule severity: RULE=LEVEL, e.g. MAGIC_NUMBER_TEST=high (repeatable)",
    ).multiple()
    private val configureSeverity by option(
        "--configure-severity",
        help = "Interactively configure rule severities and save them to kotsniff.json",
    ).flag(default = false)
    private val listRules by option("--list-rules", help = "List rules with their default severity and exit").flag(default = false)
    private val allowedNumber by option(
        "--allowed-number",
        help = "Numeric literal to also treat as non-magic (repeatable; adds to the default allowlist)",
    ).multiple()
    private val noDefaultAllowedNumbers by option(
        "--no-default-allowed-numbers",
        help = "Do not treat -1, 0, 1 and 2 as non-magic; only the numbers given explicitly are allowed",
    ).flag(default = false)
    private val progress by option("--progress", help = "Show a live progress line during long analyses").flag(default = false)
    private val reportSource by option(
        "--report-source",
        help = "HTML source detail: full file or snippet only",
    ).choice("full", "snippet").default("full")
    private val reportMaxLines by option(
        "--report-max-lines",
        help = "Max lines embedded per file before context windowing (HTML; must be >= 1)",
    ).int()
    private val noFail by option("--no-fail", help = "Exit with code 0 even when smells are found").flag(default = false)
    private val noColor by option("--no-color", help = "Disable ANSI colors in the terminal output").flag(default = false)
    private val quiet by option("-q", "--quiet", help = "Only print errors and the report path").flag(default = false)
    private val configOption by option("--config", help = "Path to a kotsniff.json configuration file")
    private val showVersion by option("--version", help = "Show the KotSniff version and exit").flag(default = false)

    override fun run() {
        if (showVersion) {
            echo("KotSniff ${KotsniffVersion.VERSION}")
            throw ProgramResult(ExitCodes.OK)
        }

        if (listRules) {
            printRules()
            throw ProgramResult(ExitCodes.OK)
        }

        if (configureSeverity) {
            configureSeveritiesInteractively()
            throw ProgramResult(ExitCodes.OK)
        }

        val printer =
            TerminalPrinter(
                echo = { msg, err -> echo(msg, err = err) },
                rawEcho = { text -> echo(text, err = true, trailingNewline = false) },
                useColor = !noColor,
                quiet = quiet,
            )
        printer.printStart()

        val targetDir = File(path)
        if (!targetDir.exists() || !targetDir.isDirectory) {
            printer.printError("Invalid target directory: $path")
            throw ProgramResult(ExitCodes.ERROR)
        }

        val config = loadConfig(printer, targetDir)

        val disabledRules = resolveDisabledRules(printer, disableRule + (config?.disabledRules ?: emptyList()))
        val extraAllowedNumbers =
            when {
                allowedNumber.isNotEmpty() -> allowedNumber.toSet()
                config?.allowedNumbers != null -> config.allowedNumbers.toSet()
                else -> emptySet()
            }
        extraAllowedNumbers.filter { NumericLiterals.signedValueOf(it) == null }.forEach {
            printer.printWarning("'$it' is not a number; ignored in the allowed numbers.")
        }
        val usesDefaults = !noDefaultAllowedNumbers && config?.defaultAllowedNumbers != false
        val allowedNumbers =
            (if (usesDefaults) NumericLiterals.DEFAULT_ALLOWED else emptySet()) +
                extraAllowedNumbers.filter { NumericLiterals.signedValueOf(it) != null }
        val severityOverrides =
            try {
                resolveSeverityOverrides(printer, config?.severities ?: emptyMap(), severity)
            } catch (e: IllegalArgumentException) {
                printer.printError(e.message ?: "Invalid severity configuration")
                throw ProgramResult(ExitCodes.ERROR)
            }

        // Validate numeric settings before the (possibly expensive) scan.
        val effectiveReportMaxLines =
            try {
                NumericOptions.resolveReportMaxLines(reportMaxLines, config?.reportMaxLines)
            } catch (e: IllegalArgumentException) {
                printer.printError(e.message ?: "Invalid numeric option")
                throw ProgramResult(ExitCodes.ERROR)
            }

        val settings =
            AnalysisSettings(
                disabledRules = disabledRules,
                reportDelay = reportDelay ?: config?.reportDelay ?: true,
                allowedNumbers = allowedNumbers,
                severityOverrides = severityOverrides,
                assertionFunctions = config?.assertionFunctions.orEmpty().toSet(),
            )
        val excludes = exclude + (config?.exclude ?: emptyList())

        val engine = KotSniffEngine.createDefault(settings)
        val runner = KotSniffRunner(engine)

        val onProgress: ((Int, Int) -> Unit)? =
            if (progress && !quiet) {
                { processed, total -> printer.printProgress(processed, total) }
            } else {
                null
            }

        val (scan, timeTaken) = measureTimedValue { runner.scanDirectory(targetDir, excludes, onProgress) }
        printer.finishProgress()
        val report =
            Report.of(
                scan = scan,
                projectName = targetDir.canonicalFile.name,
                toolVersion = KotsniffVersion.VERSION,
                timeTakenMs = timeTaken.inWholeMilliseconds,
                configuration = describe(settings, excludes),
                toolCommit = BuildInfo.commit,
                projectCommit = GitCheckout.commitOf(targetDir),
            )

        printer.printScanSummary(report)
        if (showDetails) {
            printer.printResults(scan.diagnostics)
        } else if (scan.diagnostics.isNotEmpty()) {
            printer.printWarning("Run with --show-details to see the findings in the terminal.")
        }

        val outputFile = resolveOutputFile(targetDir)
        try {
            outputFile.absoluteFile.parentFile?.mkdirs()
            reportGenerator(effectiveReportMaxLines).generate(report, outputFile, targetDir)
        } catch (e: IOException) {
            printer.printError("Could not write the report: ${e.message}")
            throw ProgramResult(ExitCodes.ERROR)
        }

        printer.printReportLocation(outputFile.absolutePath)
        printer.printFailedFiles(scan.failedFiles)

        if (scan.diagnostics.isNotEmpty() && !noFail) {
            throw ProgramResult(ExitCodes.FINDINGS)
        }
    }

    private fun loadConfig(
        printer: TerminalPrinter,
        targetDir: File,
    ): FileConfig? {
        val configFile = configOption?.let { File(it) } ?: File(targetDir, "kotsniff.json")
        // The default file is optional, but a file asked for and not found would silently change the result.
        if (configOption != null && !configFile.isFile) {
            printer.printError("Configuration file not found: ${configFile.path}")
            throw ProgramResult(ExitCodes.ERROR)
        }
        return try {
            ConfigLoader.load(configFile).also { ConfigLoader.warnings(configFile).forEach(printer::printWarning) }
        } catch (e: IllegalArgumentException) {
            printer.printError(e.message ?: "Invalid configuration")
            throw ProgramResult(ExitCodes.ERROR)
        }
    }

    private fun resolveDisabledRules(
        printer: TerminalPrinter,
        raw: List<String>,
    ): Set<TestSmell> =
        raw
            .filter { it.isNotBlank() }
            .mapNotNull { id ->
                val resolved = TestSmell.fromId(id)
                if (resolved == null) printer.printWarning(unknownRule(id, "disabled rules"))
                resolved
            }.toSet()

    /**
     * Resolves per-rule severity overrides with precedence **CLI > config > default**.
     *
     * @throws IllegalArgumentException on an invalid `RULE=LEVEL` entry or an
     *   unknown severity level.
     */
    private fun resolveSeverityOverrides(
        printer: TerminalPrinter,
        configRaw: Map<String, String>,
        cliRaw: List<String>,
    ): Map<TestSmell, Severity> {
        val result = linkedMapOf<TestSmell, Severity>()

        fun apply(
            source: String,
            pairs: List<Pair<String, String>>,
        ) {
            pairs.forEach { (ruleId, levelId) ->
                if (ruleId.isBlank()) return@forEach
                val rule = TestSmell.fromId(ruleId)
                if (rule == null) {
                    printer.printWarning(unknownRule(ruleId, source))
                    return@forEach
                }
                val severity = Severity.fromId(levelId)
                if (severity == null) {
                    throw IllegalArgumentException(
                        "Invalid severity '$levelId' for '$ruleId' ($source). Valid values: ${Severity.entries.joinToString { it.label }}.",
                    )
                }
                result[rule] = severity
            }
        }

        apply("config", configRaw.map { it.key to it.value })
        apply(
            "--severity",
            cliRaw.filter { it.isNotBlank() }.map { entry ->
                val separator = entry.indexOf('=')
                if (separator <= 0 || separator == entry.length - 1) {
                    throw IllegalArgumentException("Invalid --severity '$entry'. Expected RULE=LEVEL, e.g. MAGIC_NUMBER_TEST=high.")
                }
                entry.substring(0, separator).trim() to entry.substring(separator + 1).trim()
            },
        )
        return result
    }

    private fun unknownRule(
        id: String,
        source: String,
    ): String =
        if (RemovedSettings.isRemovedRule(id)) {
            RemovedSettings.warningForRule(id, source)
        } else {
            "Unknown rule '$id' in $source; ignored. Known rules: ${TestSmell.entries.joinToString { it.name }}"
        }

    private fun describe(
        settings: AnalysisSettings,
        excludes: List<String>,
    ) = ReportConfiguration(
        reportDelay = settings.reportDelay,
        allowedNumbers = settings.allowedNumbers.sortedBy { NumericLiterals.signedValueOf(it) },
        disabledRules = settings.disabledRules.sorted(),
        severities = TestSmell.entries.associate { it.name to (settings.severityOverrides[it] ?: it.defaultSeverity).label },
        assertionFunctions = settings.assertionFunctions.sorted(),
        exclude = excludes.sorted(),
    )

    private fun printRules() {
        echo("Rules (id | name | default severity):")
        TestSmell.entries.forEach { rule ->
            echo("  ${rule.name.padEnd(24)} ${rule.ruleName.padEnd(26)} ${rule.defaultSeverity.label}")
        }
    }

    private fun configureSeveritiesInteractively() {
        val terminal = Terminal()
        val configFile = configOption?.let { File(it) } ?: File(path, "kotsniff.json")
        if (System.console() == null) {
            echo(
                "--configure-severity needs an interactive terminal. Use --severity RULE=LEVEL instead.",
                err = true,
            )
            throw ProgramResult(ExitCodes.ERROR)
        }

        val existing =
            try {
                ConfigLoader.load(configFile)
            } catch (e: IllegalArgumentException) {
                echo(e.message ?: "Invalid configuration file", err = true)
                throw ProgramResult(ExitCodes.ERROR)
            }

        val initial = parseSeverityMap(existing?.severities ?: emptyMap())
        val session = SeverityConfigSession(initial)
        val outcome = SeverityConfigurator(terminal).run(session)

        if (outcome == SeverityMenuControl.Outcome.SAVE) {
            val updated = (existing ?: FileConfig()).copy(severities = session.toConfigMap())
            ConfigLoader.save(configFile, updated)
            echo("Saved severities to ${configFile.absolutePath}")
        } else {
            echo("No changes saved.")
        }
    }

    private fun parseSeverityMap(raw: Map<String, String>): Map<TestSmell, Severity> {
        val result = linkedMapOf<TestSmell, Severity>()
        raw.forEach { (ruleId, levelId) ->
            val rule = TestSmell.fromId(ruleId) ?: return@forEach
            Severity.fromId(levelId)?.let { result[rule] = it }
        }
        return result
    }

    private fun reportGenerator(maxFileLines: Int): ReportGenerator =
        when (format) {
            "markdown" -> {
                MarkdownReportGenerator()
            }

            "text" -> {
                TextReportGenerator()
            }

            "html" -> {
                HtmlReportGenerator(
                    sourceMode =
                        if (reportSource == "snippet") {
                            HtmlReportGenerator.SourceMode.SNIPPET
                        } else {
                            HtmlReportGenerator.SourceMode.FULL
                        },
                    maxFileLines = maxFileLines,
                )
            }

            "sarif" -> {
                SarifReportGenerator()
            }

            else -> {
                JsonReportGenerator()
            }
        }

    private fun resolveOutputFile(targetDir: File): File =
        if (output != null) {
            File(output!!)
        } else {
            val extension =
                when (format) {
                    "markdown" -> "md"
                    "json" -> "json"
                    "html" -> "html"
                    "sarif" -> "sarif"
                    else -> "txt"
                }
            File(targetDir, "kotsniff-report.$extension")
        }

    /** Exit codes used by the CLI. */
    object ExitCodes {
        const val OK = 0
        const val FINDINGS = 1
        const val ERROR = 2
    }
}
