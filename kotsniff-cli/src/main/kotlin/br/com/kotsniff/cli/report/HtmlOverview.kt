package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.cli.utils.HtmlEscape.escape
import br.com.kotsniff.core.models.BlockKind

/** First page of the HTML report: totals, smells, files, exclusions and what was scanned. */
internal class HtmlOverview(
    private val report: Report,
    private val fileIds: Map<String, String>,
) {
    fun render(): String =
        buildString {
            appendLine("<section id=\"overview\" class=\"overview\" aria-label=\"Overview\"><div class=\"overview-inner\">")
            if (report.smells.isEmpty()) appendLine("<p class=\"card clean\">No test smells found.</p>")
            appendLine(tiles())
            if (report.failedFiles.isNotEmpty()) appendLine(failures())
            appendLine(rules())
            if (report.smells.isNotEmpty()) appendLine(files())
            appendLine("<div class=\"pair\">")
            appendLine(exclusions())
            appendLine(scan())
            appendLine("</div>")
            append("</div></section>")
        }

    private fun tiles(): String {
        val affectedTests =
            report.smells
                .mapNotNull { it.testBlock }
                .filter { it.kind == BlockKind.TEST }
                .distinctBy { it.id }
                .size
        val affectedFiles = report.smells.distinctBy { it.location.filePath }.size
        val tiles =
            listOf(
                report.instances to "instances (test block and smell)",
                report.occurrences to "occurrences",
                affectedTests to "of ${report.sources.tests} tests have a smell",
                affectedFiles to "of ${report.sources.testFiles} test files have a smell",
                report.excludedCandidates.size to "candidates excluded by a rule",
            )
        return tiles.joinToString("", "<div class=\"tiles\">", "</div>") { (value, label) ->
            "<div class=\"tile\"><b>$value</b><span>$label</span></div>"
        }
    }

    private fun rules(): String {
        val most = report.rules.maxOfOrNull { it.instances } ?: 0
        return card("Smells", "Select a smell to read its findings. The bars compare instances.") {
            append("<div class=\"scroll-x\"><table><thead><tr><th>Smell</th><th>Severity</th><th>Instances</th>")
            appendLine("<th class=\"num\">Occurrences</th><th class=\"num\">Excluded</th></tr></thead><tbody>")
            report.rules.sortedByDescending { it.instances }.forEach { rule ->
                val severity = report.configuration.severities[rule.ruleId.name] ?: rule.ruleId.defaultSeverity.label
                val name = escape(rule.ruleName)
                val isFound = rule.occurrences > 0
                append(if (isFound) "<tr data-go=\"finding\" data-rule=\"${rule.ruleId.name}\">" else "<tr class=\"zero\">")
                append(if (isFound) "<td><button type=\"button\" class=\"link\">$name</button></td>" else "<td>$name</td>")
                append("<td>${severity(severity)}</td>${bar(rule.instances, most)}")
                appendLine("<td class=\"num\">${rule.occurrences}</td><td class=\"num\">${rule.excluded}</td></tr>")
            }
            append("</tbody></table></div>")
        }
    }

    private fun files(): String {
        val instances = report.smellInstances.groupingBy { it.locations.first().filePath }.eachCount()
        val occurrences = report.smells.groupingBy { it.location.filePath }.eachCount()
        val most = instances.values.max()
        return card("Files", "Every file with a smell, from the most instances to the fewest.") {
            append("<div class=\"tall\" tabindex=\"0\" role=\"region\" aria-label=\"Files with smells\"><table><thead><tr><th>File</th>")
            appendLine("<th>Instances</th><th class=\"num\">Occurrences</th></tr></thead><tbody>")
            instances.entries.sortedWith(compareBy({ -it.value }, { it.key })).forEach { (path, count) ->
                val unixPath = path.replace('\\', '/')
                append("<tr data-go=\"finding\" data-file=\"${fileIds.getValue(path)}\" title=\"${escape(path)}\"><td class=\"file-cell\">")
                append("<button type=\"button\" class=\"link\">${escape(unixPath.substringAfterLast('/'))}</button>")
                append("<small>${escape(unixPath.substringBeforeLast('/', ""))}</small></td>")
                appendLine("${bar(count, most)}<td class=\"num\">${occurrences.getValue(path)}</td></tr>")
            }
            append("</tbody></table></div>")
        }
    }

    private fun exclusions(): String =
        card("Excluded candidates", "Code that looks like a smell but was discarded by a documented rule.") {
            if (report.excludedCandidates.isEmpty()) {
                append("<p class=\"body muted\">No candidate was excluded.</p>")
                return@card
            }
            append("<div class=\"scroll-x\"><table><thead><tr><th>Reason</th><th>Smell</th>")
            appendLine("<th class=\"num\">Candidates</th></tr></thead><tbody>")
            ReportSummary.exclusions(report).forEach { (rule, reason, count) ->
                append("<tr data-go=\"excluded\" data-rule=\"${rule.name}\" data-reason=\"${reason.name}\" ")
                append("title=\"${escape(reason.description)}\"><td>")
                append("<button type=\"button\" class=\"link mono\">${reason.name}</button></td>")
                appendLine("<td>${escape(rule.ruleName)}</td><td class=\"num\">$count</td></tr>")
            }
            append("</tbody></table></div>")
        }

    private fun scan(): String =
        card("Scan", "What was analysed and with which settings.") {
            val configuration = report.configuration
            val settings =
                listOf(
                    "delay(...) analysed" to if (configuration.reportDelay) "yes" else "no",
                    "Allowed numbers" to configuration.allowedNumbers.joinToString(),
                    "Disabled rules" to configuration.disabledRules.joinToString { it.ruleName },
                    "Additional assertion functions" to configuration.assertionFunctions.joinToString(),
                    "Excluded paths" to configuration.exclude.joinToString(),
                    "KotSniff" to listOfNotNull(report.toolVersion, report.toolCommit).joinToString(" at "),
                    "Project commit" to (report.projectCommit ?: "unknown"),
                    "Time" to "${report.timeTakenMs}ms",
                )
            appendLine("<div class=\"body\"><ul class=\"facts\">")
            ReportSummary.lines(report).forEach { appendLine("<li>${escape(it)}</li>") }
            appendLine("</ul><h3>Settings</h3><ul class=\"facts\">")
            settings.forEach { (name, value) -> appendLine("<li>${escape(name)}: ${escape(value.ifEmpty { "none" })}</li>") }
            append("</ul></div>")
        }

    private fun failures(): String =
        card("Files that could not be analysed", "They have no findings in this report.", "card failed") {
            append("<ul class=\"facts body\">")
            report.failedFiles.forEach { append("<li><code>${escape(it.filePath)}</code>: ${escape(it.describe())}</li>") }
            append("</ul>")
        }

    private fun card(
        title: String,
        subtitle: String,
        classes: String = "card",
        content: StringBuilder.() -> Unit,
    ): String = "<section class=\"$classes\"><header><h2>$title</h2><p>$subtitle</p></header>${buildString(content)}</section>"

    /** A bar with its value; the number is always written, so the bar only helps to compare. */
    private fun bar(
        value: Int,
        most: Int,
    ): String {
        val mark = if (value == 0) "" else "<i style=\"--v:${value * PERCENT / most}\"></i>"
        return "<td class=\"bar-cell\"><div class=\"bar\">$mark<b>$value</b></div></td>"
    }

    companion object {
        private const val PERCENT = 100

        fun severity(label: String): String = "<span class=\"sev\"><span class=\"dot ${escape(label)}\"></span>${escape(label)}</span>"
    }
}
