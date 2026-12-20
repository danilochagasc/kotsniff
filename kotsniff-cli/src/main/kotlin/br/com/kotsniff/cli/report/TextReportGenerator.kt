package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.cli.utils.formatCodeSnippet
import java.io.File

/**
 * Generates a human-readable plain-text report.
 */
class TextReportGenerator : ReportGenerator {
    override fun generate(
        report: Report,
        outputFile: File,
        targetDir: File,
    ) {
        val content =
            buildString {
                appendLine("KotSniff Report (v${report.toolVersion})")
                appendLine("Project: ${report.projectName}")
                appendLine("═══════════════════════════════════════")
                ReportSummary.lines(report).forEach { appendLine(it) }
                appendLine("Time taken: ${report.timeTakenMs}ms")
                if (report.severityCounts.isNotEmpty()) {
                    appendLine()
                    appendLine("Occurrences by severity:")
                    report.severityCounts.forEach { (severity, count) -> appendLine("  - $count $severity") }
                }
                val rules = ReportSummary.ruleLines(report)
                if (rules.isNotEmpty()) {
                    appendLine()
                    appendLine("Breakdown by rule:")
                    rules.forEach { appendLine("  - $it") }
                }
                val exclusions = ReportSummary.exclusions(report)
                if (exclusions.isNotEmpty()) {
                    appendLine()
                    appendLine("Excluded candidates (each case is in the JSON report):")
                    exclusions.forEach { (rule, reason, count) -> appendLine("  - $count ${rule.ruleName}: $reason") }
                }
                appendLine("═══════════════════════════════════════")

                if (report.smells.isEmpty()) {
                    appendLine("\nNo test smells found!")
                } else {
                    report.smells
                        .groupBy { it.location.filePath }
                        .forEach { (file, smells) ->
                            appendLine("\nFile: $file")
                            smells.forEach { smell ->
                                appendLine(
                                    "  - [${smell.ruleName}] (${smell.severity.label}) line ${smell.location.line}: ${smell.message}",
                                )
                                smell.testBlock?.let { appendLine("    Block: ${ReportSummary.describe(it)}") }
                                appendLine(smell.codeSnippet.formatCodeSnippet())
                                smell.suggestion?.let { appendLine("    -> $it") }
                            }
                        }
                }

                if (report.failedFiles.isNotEmpty()) {
                    appendLine("\nFailed to analyse:")
                    report.failedFiles.forEach { file -> appendLine("  - ${file.filePath} (${file.describe()})") }
                }
            }
        outputFile.writeText(content)
    }
}
