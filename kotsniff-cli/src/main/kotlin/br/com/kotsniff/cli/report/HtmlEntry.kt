package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.CodeLocation
import br.com.kotsniff.core.models.TestBlockInfo

/**
 * A finding or an excluded candidate, in the form shown by the HTML report. Both are read in the same
 * way: a list, the details and the source.
 *
 * @property index Position in the report; it identifies the entry in the address (`#finding-12`).
 * @property label Severity of a finding, or name of the reason of an exclusion.
 * @property message What was found, or why the candidate was excluded.
 * @property hint Text that explains the smell or the reason in general.
 */
internal class HtmlEntry(
    val index: Int,
    val kind: Kind,
    val rule: TestSmell,
    val label: String,
    val message: String,
    val hint: String?,
    val suggestion: String?,
    val location: CodeLocation,
    val snippet: String,
    val block: TestBlockInfo?,
    val metadata: Map<String, String>,
    val related: List<CodeLocation>,
) {
    enum class Kind(
        val id: String,
    ) {
        FINDING("finding"),
        EXCLUDED("excluded"),
    }

    val path: String get() = location.filePath

    /** The place of the entry, followed by the related ones. */
    val places: List<CodeLocation> get() = (listOf(location) + related).distinct()

    companion object {
        private val BY_PLACE = compareBy<CodeLocation>({ it.filePath }, { it.line }, { it.column })

        /** Every entry of [report]: the findings and then the exclusions, each ordered by place. */
        fun of(report: Report): List<HtmlEntry> = findings(report) + exclusions(report)

        private fun findings(report: Report): List<HtmlEntry> =
            report.smells.sortedWith(compareBy(BY_PLACE) { it.location }).mapIndexed { index, finding ->
                HtmlEntry(
                    index = index,
                    kind = Kind.FINDING,
                    rule = finding.ruleId,
                    label = finding.severity.label,
                    message = finding.message,
                    hint = finding.description,
                    suggestion = finding.suggestion,
                    location = finding.location,
                    snippet = finding.codeSnippet,
                    block = finding.testBlock,
                    metadata = finding.metadata,
                    related = finding.relatedLocations,
                )
            }

        private fun exclusions(report: Report): List<HtmlEntry> =
            report.excludedCandidates.sortedWith(compareBy(BY_PLACE) { it.location }).mapIndexed { index, candidate ->
                HtmlEntry(
                    index = report.smells.size + index,
                    kind = Kind.EXCLUDED,
                    rule = candidate.ruleId,
                    label = candidate.reason.name,
                    message = candidate.explanation,
                    hint = candidate.reason.description,
                    suggestion = null,
                    location = candidate.location,
                    snippet = candidate.codeSnippet,
                    block = candidate.testBlock,
                    metadata = candidate.metadata,
                    related = candidate.relatedLocations,
                )
            }
    }
}
