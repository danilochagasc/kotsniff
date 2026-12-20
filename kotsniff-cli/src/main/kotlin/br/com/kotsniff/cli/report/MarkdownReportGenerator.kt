package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.cli.utils.formatCodeSnippet
import java.io.File

/**
 * Generates a human-readable Markdown report.
 */
class MarkdownReportGenerator : ReportGenerator {
    override fun generate(
        report: Report,
        outputFile: File,
        targetDir: File,
    ) {
        val content =
            buildString {
                appendLine("# KotSniff Report: ${report.projectName}")
                appendLine()
                appendLine("_Tool version: ${report.toolVersion} · schema v${report.schemaVersion}_")
                appendLine()
                appendLine("## Summary")
                ReportSummary.lines(report).forEach { appendLine("- $it") }
                appendLine("- Time taken: ${report.timeTakenMs}ms")
                appendLine()

                if (report.severityCounts.isNotEmpty()) {
                    appendLine("### Occurrences by severity")
                    report.severityCounts.forEach { (severity, count) -> appendLine("- $count **$severity**") }
                    appendLine()
                }

                appendLine("### Breakdown by rule")
                appendLine()
                appendLine("| Rule | Instances | Occurrences | Excluded |")
                appendLine("|---|---:|---:|---:|")
                report.rules.forEach { appendLine("| ${it.ruleName} | ${it.instances} | ${it.occurrences} | ${it.excluded} |") }
                appendLine()

                if (report.smells.isEmpty()) {
                    appendLine("🎉 **Awesome! No test smells found!**")
                } else {
                    appendLine("## Details")
                    appendLine()

                    report.smells
                        .groupBy { it.location.filePath }
                        .forEach { (file, smells) ->
                            appendLine("### 📁 $file")
                            appendLine()
                            smells.forEach { smell ->
                                appendLine(
                                    "- **[${smell.ruleName}]** (${smell.severity.label}) line ${smell.location.line}: ${inline(
                                        smell.message,
                                    )}",
                                )
                                smell.testBlock?.let { appendLine("  - Block: ${inline(ReportSummary.describe(it))}") }
                                if (smell.metadata.isNotEmpty()) {
                                    appendLine("  - " + smell.metadata.entries.joinToString(" · ") { (key, value) -> "$key: $value" })
                                }
                                appendLine()
                                val fence = fenceFor(smell.codeSnippet)
                                appendLine("${fence}kotlin")
                                val snippet =
                                    smell.codeSnippet.formatCodeSnippet().lines().joinToString("\n") {
                                        if (it.startsWith("    ")) it.substring(4) else it
                                    }
                                appendLine(snippet)
                                appendLine(fence)
                                smell.suggestion?.let { appendLine("  > $it") }
                                appendLine()
                            }
                        }
                }

                val exclusions = ReportSummary.exclusions(report)
                if (exclusions.isNotEmpty()) {
                    appendLine("## Excluded candidates")
                    appendLine()
                    appendLine("Code that looks like a smell but was discarded by a rule. The JSON report lists each case.")
                    appendLine()
                    appendLine("| Rule | Reason | Candidates | Meaning |")
                    appendLine("|---|---|---:|---|")
                    exclusions.forEach { (rule, reason, count) ->
                        appendLine("| ${rule.ruleName} | `$reason` | $count | ${reason.description} |")
                    }
                    appendLine()
                }

                if (report.failedFiles.isNotEmpty()) {
                    appendLine("## Failed to analyse")
                    appendLine("The following files could not be analysed:")
                    appendLine()
                    report.failedFiles.forEach { file -> appendLine("- `${file.filePath}` (${inline(file.describe())})") }
                    appendLine()
                }
            }
        outputFile.writeText(content)
    }

    /** Text of the analysed project in one line, with no HTML tag that a viewer would interpret. */
    private fun inline(text: String): String = text.replace(Regex("\\s+"), " ").replace("<", "&lt;")

    /** A fence longer than any run of backticks in [code], which would close it. */
    private fun fenceFor(code: String): String {
        val longest = Regex("`+").findAll(code).maxOfOrNull { it.value.length } ?: 0
        return "`".repeat(maxOf(longest + 1, MIN_FENCE))
    }

    private companion object {
        /** Shortest fence of a code block in Markdown. */
        const val MIN_FENCE = 3
    }
}
