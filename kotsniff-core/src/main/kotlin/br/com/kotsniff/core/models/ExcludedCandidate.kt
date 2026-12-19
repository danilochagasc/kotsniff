package br.com.kotsniff.core.models

import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell
import kotlinx.serialization.Serializable

/**
 * Code that looks like a smell but was discarded by a documented rule.
 *
 * Exclusions are not findings: they are excluded from every total and from the exit code. They are
 * reported so that each decision *not* to report something can be audited.
 *
 * @property explanation Short, case-specific justification.
 * @property relatedLocations Places that justify the decision (the helper, the other repetition, …).
 */
@Serializable
data class ExcludedCandidate(
    val ruleId: TestSmell,
    val ruleName: String = ruleId.ruleName,
    val reason: ExclusionReason,
    val explanation: String,
    val location: CodeLocation,
    val codeSnippet: String,
    val testBlock: TestBlockInfo? = null,
    val relatedLocations: List<CodeLocation> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
)
