package br.com.kotsniff.cli.models

import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import br.com.kotsniff.core.models.SpecWithoutTests

/**
 * Aggregated result of scanning a directory.
 *
 * @property sources Totals of files, lines, tests and containers.
 * @property diagnostics All detected smells, ordered by file, position and rule.
 * @property excluded Candidates discarded by a documented rule, in the same order.
 * @property failedFiles Files that could not be analysed.
 * @property specsWithoutTests Specifications in which no test was recognised, ordered by file.
 */
data class ScanSummary(
    val sources: SourceTotals,
    val diagnostics: List<Diagnostic>,
    val excluded: List<ExcludedCandidate>,
    val failedFiles: List<FailedFile>,
    val specsWithoutTests: List<SpecWithoutTests> = emptyList(),
)
