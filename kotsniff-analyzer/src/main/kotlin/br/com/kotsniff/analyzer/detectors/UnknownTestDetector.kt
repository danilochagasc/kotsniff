package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.index.FileSummarizer
import br.com.kotsniff.analyzer.index.FunctionSummary
import br.com.kotsniff.analyzer.index.HelperVerdict
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.utils.writtenName
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.analyzer.vocabulary.KotestDsl
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import br.com.kotsniff.core.models.CodeLocation
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * Detects leaf tests that contain neither assertions nor mock verifications.
 *
 * A test that calls a helper function of the project which asserts, directly or through other
 * helpers, is excluded ([ExclusionReason.ASSERTION_IN_HELPER]). The helper is resolved by the project
 * index; when several functions match and not all of them assert, the finding is kept and the
 * candidates are recorded. A helper that may finish without asserting (`if (isRelease) x shouldBe y`)
 * still excludes the finding, and the exclusion is marked with [ASSERTION_MAY_NOT_RUN].
 *
 * When the body of the test is not available (`test("name", body)`), nothing is known about its assertions:
 * the test is excluded with [ExclusionReason.BODY_NOT_ANALYSED].
 *
 * A lambda argument is assumed to execute, so an assertion inside one counts.
 */
class UnknownTestDetector : TestSmellDetector {
    override val id = UNKNOWN_TEST

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection {
        if (!testBlock.isTerminal || context.assertions.hasAssertion(testBlock.body) || declaresExpectedException(testBlock)) {
            return Detection.NONE
        }
        val verdicts =
            FileSummarizer.callsIn(testBlock.body).map { (call, site) ->
                call to context.index.helperVerdict(site, context.file)
            }
        val helpers = verdicts.mapNotNull { (call, verdict) -> (verdict as? HelperVerdict.Asserts)?.let { call to it } }
        val helper = helpers.firstOrNull { (_, verdict) -> verdict.isCertain } ?: helpers.firstOrNull()
        if (helper != null) return Detection(excluded = listOf(exclusion(testBlock, helper.first, helper.second, context)))
        if (!testBlock.isBodyAvailable) return Detection(excluded = listOf(bodyNotAnalysed(testBlock, context)))
        val ambiguous = verdicts.firstNotNullOfOrNull { it.second as? HelperVerdict.Ambiguous }
        return Detection(diagnostics = listOf(diagnostic(testBlock, ambiguous, context)))
    }

    private fun exclusion(
        testBlock: KotestBlock,
        call: KtElement,
        verdict: HelperVerdict.Asserts,
        context: DetectionContext,
    ): ExcludedCandidate {
        val helper = verdict.helper
        val condition = if (verdict.isCertain) "" else ", but only under a condition"
        return ExcludedCandidate(
            ruleId = UNKNOWN_TEST,
            reason = ExclusionReason.ASSERTION_IN_HELPER,
            explanation = "The assertion is made by '${helper.qualifiedName}' (${helper.filePath}:${helper.line})$condition.",
            location = testBlock.originalExpression.toCodeLocation(context.filePath),
            codeSnippet = testBlock.originalExpression.text,
            relatedLocations = listOf(call.toCodeLocation(context.filePath), helper.location()),
            metadata =
                buildMap {
                    put("helper", helper.qualifiedName)
                    put("helperLocation", "${helper.filePath}:${helper.line}")
                    if (!verdict.isCertain) put(ASSERTION_MAY_NOT_RUN, "true")
                },
        )
    }

    private fun bodyNotAnalysed(
        testBlock: KotestBlock,
        context: DetectionContext,
    ) = ExcludedCandidate(
        ruleId = UNKNOWN_TEST,
        reason = ExclusionReason.BODY_NOT_ANALYSED,
        explanation = "The body of the test is given by '${testBlock.body.text.lineSequence().first()}', which was not analysed.",
        location = testBlock.originalExpression.toCodeLocation(context.filePath),
        codeSnippet = testBlock.originalExpression.text,
        relatedLocations = listOf(testBlock.body.toCodeLocation(context.filePath)),
    )

    private fun diagnostic(
        testBlock: KotestBlock,
        ambiguous: HelperVerdict.Ambiguous?,
        context: DetectionContext,
    ): Diagnostic =
        Diagnostic.of(
            UNKNOWN_TEST,
            testBlock.originalExpression.toCodeLocation(context.filePath),
            testBlock.originalExpression.text,
            message = "Test '${testBlock.name}' has no assertions or mock verifications.",
            suggestion = "Add an assertion or verify a mock interaction.",
            metadata =
                buildMap {
                    if (isEmpty(testBlock.body)) put("emptyBody", "true")
                    if (ambiguous != null) {
                        val name = ambiguous.candidates.first().name
                        put(REQUIRES_CONFIRMATION, "true")
                        put(CONFIRMATION_REASON, "Several functions called '$name' match the call and not all of them assert.")
                        put("helperCandidates", ambiguous.candidates.joinToString { "${it.filePath}:${it.line}" })
                    }
                },
            relatedLocations = ambiguous?.candidates.orEmpty().map { it.location() },
        )

    private fun FunctionSummary.location() = CodeLocation(filePath, line, column = 1, endLine = line)

    private fun isEmpty(body: KtElement): Boolean {
        val block = (body as? KtLambdaExpression)?.bodyExpression ?: body
        return block is KtBlockExpression && block.statements.isEmpty()
    }

    /** `@Test(expected = X::class)` of AnnotationSpec fails unless the method throws. */
    private fun declaresExpectedException(testBlock: KotestBlock): Boolean =
        (testBlock.originalExpression as? KtNamedFunction)?.annotationEntries.orEmpty().any { annotation ->
            annotation.shortName?.asString() == KotestDsl.TEST_ANNOTATION &&
                // It is the only parameter, so it may also be given by position.
                annotation.valueArgumentList?.arguments.orEmpty().any {
                    it.writtenName == null ||
                        it.writtenName == KotestDsl.EXPECTED_EXCEPTION_PARAMETER
                }
        }

    private companion object {
        /** Metadata key: the helper asserts only under a condition, so the test may verify nothing. */
        const val ASSERTION_MAY_NOT_RUN = "assertionMayNotRun"
    }
}
