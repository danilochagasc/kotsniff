package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.assertions.AssertionRecognizer
import br.com.kotsniff.analyzer.flow.Effects
import br.com.kotsniff.analyzer.flow.ExecutionFlow
import br.com.kotsniff.analyzer.index.FileSummary
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate

/**
 * A single test smell rule.
 *
 * Every rule exposes a stable [id] (used for configuration and reporting) and
 * produces normalised [Diagnostic]s.
 */
interface TestSmellDetector {
    /** The stable identifier of the rule implemented by this detector. */
    val id: TestSmell

    /**
     * Inspects a single block.
     *
     * The engine fills in the test block of every result, so detectors only describe the occurrence.
     *
     * @param testBlock The block to inspect: a test, a container or a specification.
     * @param context What is known about the file and the project.
     */
    fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection
}

/**
 * What a rule concluded about a block.
 *
 * @property excluded Candidates discarded by the rule, each with the reason. A rule never drops a
 *   candidate without recording it here.
 */
data class Detection(
    val diagnostics: List<Diagnostic> = emptyList(),
    val excluded: List<ExcludedCandidate> = emptyList(),
) {
    companion object {
        val NONE = Detection()
    }
}

/** Services shared by the rules while they inspect one file. */
class DetectionContext(
    val file: FileSummary,
    val index: ProjectIndex,
    assertionFunctions: Set<String> = emptySet(),
) {
    val filePath: String = file.path
    val assertions = AssertionRecognizer(file.imports, assertionFunctions) { index.projectMeaning(it, file) }
    val flow = ExecutionFlow(index, file)
    val effects = Effects(index, file, assertions)
}

/** Metadata key shared by the rules: the structure of the code was not enough to be certain. */
internal const val REQUIRES_CONFIRMATION = "requiresConfirmation"

/** Metadata key with the doubt behind [REQUIRES_CONFIRMATION]. */
internal const val CONFIRMATION_REASON = "confirmationReason"
