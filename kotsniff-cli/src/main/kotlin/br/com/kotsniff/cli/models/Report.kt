package br.com.kotsniff.cli.models

import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import br.com.kotsniff.core.models.SpecWithoutTests
import kotlinx.serialization.Serializable

/**
 * Serializable analysis report shared by every report generator.
 *
 * Except for [timeTakenMs], it depends only on the sources, the configuration and the version of the
 * tool, and every list has a defined order: two runs on the same input differ only in that field.
 *
 * @property schemaVersion Version of this JSON schema; bump on breaking changes.
 * @property toolVersion Version of KotSniff that produced the report.
 * @property toolCommit Commit KotSniff was built from, followed by `-dirty` when the build had
 *   uncommitted changes; `null` when it was not built from a git checkout.
 * @property projectCommit Commit of the analysed project, when the scanned directory is the root of a git checkout.
 * @property configuration Effective configuration, after merging the command line, the file and the defaults.
 * @property sources What was scanned, with production and test code kept apart.
 * @property occurrences Number of findings.
 * @property instances Number of instances: a block with a smell, whatever the number of occurrences.
 * @property severityCounts Number of occurrences per severity label.
 * @property rules Totals of each rule, including the ones with no findings.
 * @property smellInstances The instances, each with its occurrences.
 * @property smells The occurrences.
 * @property excludedCandidates Code that looks like a smell but was discarded by a documented rule.
 * @property specsWithoutTests Specifications in which no test was recognised.
 */
@Serializable
data class Report(
    val schemaVersion: Int = SCHEMA_VERSION,
    val toolVersion: String,
    val toolCommit: String? = null,
    val projectName: String,
    val projectCommit: String? = null,
    val configuration: ReportConfiguration = ReportConfiguration(),
    val sources: SourceTotals,
    val timeTakenMs: Long,
    val occurrences: Int,
    val instances: Int,
    val severityCounts: Map<String, Int>,
    val rules: List<RuleTotals>,
    val smellInstances: List<SmellInstance>,
    val smells: List<Diagnostic>,
    val excludedCandidates: List<ExcludedCandidate> = emptyList(),
    val failedFiles: List<FailedFile> = emptyList(),
    val specsWithoutTests: List<SpecWithoutTests> = emptyList(),
) {
    companion object {
        /**
         * Current report schema version.
         *
         * Version 3 (KotSniff 0.3.0) adds blocks, instances, exclusions and the effective configuration,
         * and replaces `totalFilesScanned`/`totalLinesOfCode`, which were mistaken for totals of test
         * code, with [sources]. KotSniff 0.4.0 only added fields, so the version is the same.
         */
        const val SCHEMA_VERSION = 3

        /** Builds the report of a scan, deriving every total from its findings. */
        fun of(
            scan: ScanSummary,
            projectName: String,
            toolVersion: String,
            timeTakenMs: Long,
            configuration: ReportConfiguration = ReportConfiguration(),
            toolCommit: String? = null,
            projectCommit: String? = null,
        ): Report {
            val instances = SmellInstance.from(scan.diagnostics)
            return Report(
                toolVersion = toolVersion,
                toolCommit = toolCommit,
                projectName = projectName,
                projectCommit = projectCommit,
                configuration = configuration,
                sources = scan.sources,
                timeTakenMs = timeTakenMs,
                occurrences = scan.diagnostics.size,
                instances = instances.size,
                severityCounts =
                    scan.diagnostics
                        .groupingBy { it.severity }
                        .eachCount()
                        .toSortedMap(reverseOrder())
                        .mapKeys { it.key.label },
                rules =
                    TestSmell.entries.map { rule ->
                        RuleTotals(
                            ruleId = rule,
                            ruleName = rule.ruleName,
                            instances = instances.count { it.ruleId == rule },
                            occurrences = scan.diagnostics.count { it.ruleId == rule },
                            excluded = scan.excluded.count { it.ruleId == rule },
                        )
                    },
                smellInstances = instances,
                smells = scan.diagnostics,
                excludedCandidates = scan.excluded,
                failedFiles = scan.failedFiles,
                specsWithoutTests = scan.specsWithoutTests,
            )
        }
    }
}

/** Settings that affect the result, as they were applied. */
@Serializable
data class ReportConfiguration(
    val reportDelay: Boolean = true,
    val allowedNumbers: List<String> = emptyList(),
    val disabledRules: List<TestSmell> = emptyList(),
    val severities: Map<String, String> = emptyMap(),
    val assertionFunctions: List<String> = emptyList(),
    val exclude: List<String> = emptyList(),
)

/**
 * What was scanned.
 *
 * Lines are counted as the number of line breaks plus one, so blank lines, comments and the empty line
 * after a final line break are included (the convention of the previous versions).
 *
 * @property kotlinFiles Kotlin files scanned, **including production code** and the files that failed.
 * @property testFiles Files with at least one Kotest test or container.
 * @property tests Leaf tests found.
 * @property containers Containers found.
 * @property ignoredFiles Kotlin files skipped by an exclusion pattern or for being in a build directory.
 * @property ignoredBuildFiles The part of [ignoredFiles] that is in build directories (see `BuildOutput`).
 */
@Serializable
data class SourceTotals(
    val kotlinFiles: Int,
    val kotlinLines: Int,
    val testFiles: Int,
    val testFileLines: Int,
    val tests: Int,
    val containers: Int,
    val ignoredFiles: Int = 0,
    val ignoredBuildFiles: Int = 0,
)

@Serializable
data class RuleTotals(
    val ruleId: TestSmell,
    val ruleName: String,
    val instances: Int,
    val occurrences: Int,
    val excluded: Int,
)
