package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.flow.Effects
import br.com.kotsniff.analyzer.utils.ancestorsWithin
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.children
import br.com.kotsniff.analyzer.utils.normalizedText
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.analyzer.vocabulary.CallCatalog
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell.DUPLICATE_ASSERT
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtWhenEntry

/**
 * Detects the exact same assertion repeated within one leaf test.
 *
 * Two assertions are duplicates when they have the same tokens, belong to the same list of statements
 * and nothing between them may change the verified state (see [Effects] for what is considered a read).
 * Equal assertions that fail one of these conditions are recorded as exclusions.
 *
 * When the repeated assertion itself makes a call that may change state (`it.next() shouldBe y`), the
 * finding is kept and marked as requiring confirmation.
 *
 * **Limitation:** assertions written differently are never compared (e.g. swapped arguments).
 */
class DuplicateAssertDetector : TestSmellDetector {
    override val id = DUPLICATE_ASSERT

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection {
        if (!testBlock.isTerminal) return Detection.NONE
        val diagnostics = mutableListOf<Diagnostic>()
        val excluded = mutableListOf<ExcludedCandidate>()
        val repeated = occurrencesIn(testBlock.body, context).groupBy { it.text }.values.filter { it.size > 1 }
        for (occurrences in repeated) {
            val runs = mutableListOf(mutableListOf(occurrences.first()))
            for ((previous, next) in occurrences.zipWithNext()) {
                val obstacle = obstacleBetween(previous, next, testBlock, context)
                when {
                    previous.isCoveredByGroupOf(next) -> {
                        runs.add(mutableListOf(next))
                    }

                    obstacle == null -> {
                        runs.last().add(next)
                    }

                    else -> {
                        excluded.add(exclusion(previous, next, obstacle, context))
                        runs.add(mutableListOf(next))
                    }
                }
            }
            runs.filter { it.size > 1 }.mapTo(diagnostics) { diagnostic(it, context) }
        }
        return Detection(diagnostics, excluded)
    }

    /**
     * An assertion and where it runs.
     *
     * @property scope The list of statements it belongs to: a block, or a branch or loop body without braces.
     * @property groups Assertion groups (`assertSoftly { }`, …) around it.
     */
    private class Occurrence(
        val expression: KtExpression,
        val scope: PsiElement,
        val groups: List<Occurrence>,
    ) {
        val text: String = expression.normalizedText()

        /** Whether both are inside equal groups, which are compared as a whole. */
        fun isCoveredByGroupOf(other: Occurrence): Boolean =
            groups.any { mine -> other.groups.any { it.expression !== mine.expression && it.text == mine.text } }
    }

    private class Obstacle(
        val reason: ExclusionReason,
        val explanation: String,
        val cause: KtElement?,
    )

    private fun occurrencesIn(
        body: KtElement,
        context: DetectionContext,
    ): List<Occurrence> {
        val result = mutableListOf<Occurrence>()

        fun visit(
            element: PsiElement,
            groups: List<Occurrence>,
        ) {
            val expression = element as? KtExpression
            if (expression != null && context.assertions.isAssertion(expression)) {
                result.add(Occurrence(expression, scopeOf(expression, body), groups))
                return
            }
            val isGroup =
                expression is KtCallExpression && context.assertions.isGroup(expression) && context.assertions.hasAssertion(expression)
            val inner =
                if (expression != null && isGroup) {
                    val group = Occurrence(wholeCall(expression as KtCallExpression), scopeOf(expression, body), groups)
                    result.add(group)
                    groups + group
                } else {
                    groups
                }
            element.children().forEach { visit(it, inner) }
        }
        visit(body, emptyList())
        return result
    }

    private fun wholeCall(call: KtCallExpression): KtExpression =
        (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === call } ?: call

    private fun scopeOf(
        expression: KtExpression,
        body: KtElement,
    ): PsiElement =
        expression.ancestorsWithin(body).firstOrNull {
            it is KtBlockExpression || it is KtContainerNodeForControlStructureBody || it is KtWhenEntry
        } ?: body

    private fun obstacleBetween(
        first: Occurrence,
        second: Occurrence,
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Obstacle? {
        if (first.scope !== second.scope) return differentScopes(first, second, testBlock.body)
        val start = first.expression.textRange.endOffset
        val end = second.expression.textRange.startOffset
        val effect =
            context.effects.of(first.scope).firstOrNull { effect ->
                val range = effect.textRange
                val isBetween = range.startOffset >= start && range.endOffset <= end
                // `use(a.shouldNotBeNull())` runs after the assertion it contains.
                val wrapsFirst = range.contains(first.expression.textRange) && !range.contains(second.expression.textRange)
                (isBetween || wrapsFirst) && effect !== first.expression
            } ?: return null
        return Obstacle(
            ExclusionReason.STATE_MAY_CHANGE,
            "Between the two assertions, ${Effects.describe(effect)} may change the verified state.",
            effect as? KtElement,
        )
    }

    private fun differentScopes(
        first: Occurrence,
        second: Occurrence,
        body: KtElement,
    ): Obstacle {
        val firstScopes = scopesAround(first, body)
        val secondScopes = scopesAround(second, body)
        val notShared = (firstScopes - secondScopes.toSet()) + (secondScopes - firstScopes.toSet())
        val concurrent = notShared.mapNotNull(::calledWith).firstOrNull { it.calleeName() in CallCatalog.CONCURRENT }
        return if (concurrent != null) {
            Obstacle(
                ExclusionReason.DIFFERENT_EXECUTION_FLOW,
                "One of the assertions runs inside '${concurrent.calleeName()}'.",
                concurrent,
            )
        } else {
            Obstacle(ExclusionReason.DIFFERENT_SCOPE, "The assertions are in different blocks of the test.", null)
        }
    }

    private fun scopesAround(
        occurrence: Occurrence,
        body: KtElement,
    ): List<PsiElement> =
        occurrence.expression
            .ancestorsWithin(body)
            .filter { it is KtFunctionLiteral }
            .toList()

    /** The call that receives a lambda. */
    private fun calledWith(literal: PsiElement): KtCallExpression? =
        generateSequence(
            literal.parent,
        ) { it.parent }.takeWhile { it !is KtBlockExpression }.filterIsInstance<KtCallExpression>().firstOrNull()

    private fun diagnostic(
        run: List<Occurrence>,
        context: DetectionContext,
    ): Diagnostic {
        // The first repetition is the reported place: it is the one that can be removed.
        val repetition = run[1]
        val effect = context.effects.of(repetition.expression).firstOrNull()
        val locations = run.map { it.expression.toCodeLocation(context.filePath) }
        return Diagnostic.of(
            DUPLICATE_ASSERT,
            locations[1],
            repetition.expression.text,
            message = "The same assertion is evaluated ${run.size} times in this test.",
            suggestion = "Remove the redundant assertion or assert a distinct property.",
            metadata =
                buildMap {
                    put("repetitions", run.size.toString())
                    put("lines", locations.joinToString { it.line.toString() })
                    if (effect != null) {
                        put(REQUIRES_CONFIRMATION, "true")
                        put(
                            CONFIRMATION_REASON,
                            "The repeated assertion contains ${Effects.describe(effect)}, which may return something else each time.",
                        )
                    }
                },
            relatedLocations = locations,
        )
    }

    private fun exclusion(
        previous: Occurrence,
        next: Occurrence,
        obstacle: Obstacle,
        context: DetectionContext,
    ) = ExcludedCandidate(
        ruleId = DUPLICATE_ASSERT,
        reason = obstacle.reason,
        explanation = obstacle.explanation,
        location = next.expression.toCodeLocation(context.filePath),
        codeSnippet = next.expression.text,
        relatedLocations = listOfNotNull(previous.expression, obstacle.cause).map { it.toCodeLocation(context.filePath) },
    )
}
