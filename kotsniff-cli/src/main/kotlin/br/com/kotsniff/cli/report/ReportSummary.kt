package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.TestBlockInfo

/** Wording shared by the formats meant for reading, so that they state the same numbers. */
internal object ReportSummary {
    /** Totals, one sentence per line. Production and test code are never added up in the same number. */
    fun lines(report: Report): List<String> =
        with(report.sources) {
            listOf(
                "Kotlin files scanned, including production code: $kotlinFiles ($kotlinLines lines)",
                "Files with Kotest tests: $testFiles ($testFileLines lines)",
                "Tests: $tests, in $containers container(s)",
                "Specifications without recognised tests: ${report.specsWithoutTests.size}",
                "Files ignored: $ignoredFiles ($ignoredBuildFiles in build directories)",
                "Files that could not be analysed: ${report.failedFiles.size}",
                "Smells: ${report.instances} instance(s) (one per test block and smell), ${report.occurrences} occurrence(s)",
                "Candidates excluded by a rule: ${report.excludedCandidates.size}",
            )
        }

    /** `Name: instances/occurrences` is easy to misread, so each number is named. */
    fun ruleLines(report: Report): List<String> =
        report.rules
            .filter { it.occurrences > 0 || it.excluded > 0 }
            .map { "${it.ruleName}: ${it.instances} instance(s), ${it.occurrences} occurrence(s), ${it.excluded} excluded" }

    /** Number of exclusions per rule and reason, in the order both are declared. */
    fun exclusions(report: Report): List<Triple<TestSmell, ExclusionReason, Int>> =
        report.excludedCandidates
            .groupingBy { it.ruleId to it.reason }
            .eachCount()
            .map { (key, count) -> Triple(key.first, key.second, count) }
            .sortedWith(compareBy({ it.first }, { it.second }))

    /** `container > test`, with the level that disables it, if any. */
    fun describe(block: TestBlockInfo): String {
        val path = (block.containers + block.name).joinToString(" > ")
        return if (block.disabledBy == null) path else "$path [disabled by ${block.disabledBy.toString().lowercase()}]"
    }
}
