package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.flow.ValueUse
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell.CONDITIONAL_TEST_LOGIC
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Detects control-flow conditionals (`if`/`when`) inside leaf test blocks.
 *
 * Only conditionals in **statement position** are candidates, and an `else if` chain counts once. An
 * `if`/`when` used directly as an expression (`val n = if (a) 1 else 2`) chooses a value, not what the
 * test does, and was never a candidate.
 *
 * In Kotlin, the last statement of a lambda may also be a value. Such a conditional is excluded when
 * the value is known to be used (`xs.map { if (c) a else b }`) or when it belongs to the answer of a
 * stub. When it cannot be decided, the finding is kept and marked as requiring confirmation.
 *
 * Loops are not reported: the definition adopted by the project covers `if` and `when` only.
 */
class ConditionalTestLogicDetector : TestSmellDetector {
    override val id = CONDITIONAL_TEST_LOGIC

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection {
        if (!testBlock.isTerminal) return Detection.NONE
        val values = ValueUse(testBlock.body, context.file.imports)
        val diagnostics = mutableListOf<Diagnostic>()
        val excluded = mutableListOf<ExcludedCandidate>()
        testBlock.body
            .collectDescendantsOfType<KtExpression> { (it is KtIfExpression || it is KtWhenExpression) && values.isStatement(it) }
            .forEach { conditional ->
                when (val use = values.useOf(conditional)) {
                    is ValueUse.Use.Value -> excluded.add(exclusion(conditional, use, context))
                    is ValueUse.Use.Unknown -> diagnostics.add(diagnostic(conditional, doubt(use), context))
                    is ValueUse.Use.None -> diagnostics.add(diagnostic(conditional, emptyMap(), context))
                }
            }
        return Detection(diagnostics, excluded)
    }

    private fun doubt(use: ValueUse.Use.Unknown): Map<String, String> =
        mapOf(
            REQUIRES_CONFIRMATION to "true",
            CONFIRMATION_REASON to "It is the last statement of a lambda given to '${use.function}', which may use it as a value.",
        )

    private fun diagnostic(
        conditional: KtExpression,
        metadata: Map<String, String>,
        context: DetectionContext,
    ): Diagnostic =
        Diagnostic.of(
            CONDITIONAL_TEST_LOGIC,
            conditional.toCodeLocation(context.filePath),
            conditional.text,
            message = "Test contains control-flow logic (${if (conditional is KtIfExpression) "if" else "when"}).",
            suggestion = "Prefer a single execution path per test; move branching into the production code or split the test.",
            metadata = metadata,
        )

    private fun exclusion(
        conditional: KtExpression,
        use: ValueUse.Use.Value,
        context: DetectionContext,
    ) = ExcludedCandidate(
        ruleId = CONDITIONAL_TEST_LOGIC,
        reason = ExclusionReason.VALUE_PRODUCING_CONDITIONAL,
        explanation = use.explanation,
        location = conditional.toCodeLocation(context.filePath),
        codeSnippet = conditional.text,
    )
}
