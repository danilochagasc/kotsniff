package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.flow.Runner
import br.com.kotsniff.analyzer.flow.ValueUse
import br.com.kotsniff.analyzer.index.CallSites.simpleName
import br.com.kotsniff.analyzer.index.FileSummarizer
import br.com.kotsniff.analyzer.index.HelperVerdict
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.analyzer.vocabulary.AssertionVocabulary
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell.EXCEPTION_HANDLING
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Detects `try/catch` blocks inside leaf tests.
 *
 * Catching exceptions in a test usually hides failures; the test framework should be responsible for
 * handling them (e.g. `shouldThrow`). A `try` with only a `finally` hides nothing and is excluded.
 *
 * Every finding carries its [Pattern], because the patterns differ in what the test verifies: only
 * [Pattern.EXPECTS_EXCEPTION] can be replaced by `shouldThrow` without changing that.
 */
class ExceptionHandlingDetector : TestSmellDetector {
    override val id = EXCEPTION_HANDLING

    /** What the test does with the exception. */
    enum class Pattern(
        val description: String,
    ) {
        EXPECTS_EXCEPTION("the test fails if the exception is not thrown"),
        VERIFIES_IF_THROWN("the exception is verified, but the try passes if it is not thrown"),
        CAPTURES_OUTCOME("the outcome is kept and used later; whether a missing exception fails the test depends on that use"),
        RETHROWS("the exception is thrown again"),
        IGNORES_OR_LOGS("the exception is ignored or only recorded"),
        IN_SUPPLIED_FUNCTION("it belongs to a function given to the code under test"),
    }

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection {
        if (!testBlock.isTerminal) return Detection.NONE
        val (handling, cleanup) = testBlock.body.collectDescendantsOfType<KtTryExpression>().partition { it.catchClauses.isNotEmpty() }
        return Detection(
            diagnostics = handling.map { diagnostic(it, testBlock, context) },
            excluded = cleanup.map { exclusion(it, context) },
        )
    }

    private fun diagnostic(
        expression: KtTryExpression,
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Diagnostic {
        val pattern = patternOf(expression, testBlock, context)
        return Diagnostic.of(
            EXCEPTION_HANDLING,
            expression.toCodeLocation(context.filePath),
            expression.text,
            message = "Test handles exceptions with try/catch: ${pattern.description}.",
            suggestion =
                if (pattern == Pattern.EXPECTS_EXCEPTION) {
                    "Replace the try/catch with shouldThrow/assertFailsWith."
                } else {
                    "Let the exception propagate, or state the expected outcome explicitly."
                },
            metadata =
                buildMap {
                    put("pattern", pattern.name)
                    put("caughtTypes", caughtTypes(expression).joinToString())
                    if (catchesOwnFailure(expression, context)) put("catchesOwnFailure", "true")
                },
        )
    }

    private fun exclusion(
        expression: KtTryExpression,
        context: DetectionContext,
    ) = ExcludedCandidate(
        ruleId = EXCEPTION_HANDLING,
        reason = ExclusionReason.RESOURCE_CLEANUP_ONLY,
        explanation = "The try has only a finally block: an exception still fails the test.",
        location = expression.toCodeLocation(context.filePath),
        codeSnippet = expression.text,
    )

    private fun patternOf(
        expression: KtTryExpression,
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Pattern =
        when {
            context.flow.runnerOf(expression, testBlock.body).runner == Runner.SUPPLIED -> Pattern.IN_SUPPLIED_FUNCTION
            failureOf(expression, context) != null && !catchesOwnFailure(expression, context) -> Pattern.EXPECTS_EXCEPTION
            handlersSkipFailure(expression, context) -> Pattern.EXPECTS_EXCEPTION
            handlers(expression).any { asserts(it, context) } -> Pattern.VERIFIES_IF_THROWN
            capturesOutcome(expression, testBlock.body, context) -> Pattern.CAPTURES_OUTCOME
            handlers(expression).any { it.statements.lastOrNull() is KtThrowExpression } -> Pattern.RETHROWS
            else -> Pattern.IGNORES_OR_LOGS
        }

    private fun handlers(expression: KtTryExpression): List<KtBlockExpression> =
        expression.catchClauses.mapNotNull { it.catchBody as? KtBlockExpression }

    private fun asserts(
        handler: KtElement,
        context: DetectionContext,
    ): Boolean =
        context.assertions.hasAssertion(handler) ||
            FileSummarizer.callsIn(handler).any { (_, call) -> context.index.helperVerdict(call, context.file) is HelperVerdict.Asserts }

    /** The statement that ends the `try` by failing when no exception was thrown: `fail()` or `throw`. */
    private fun failureOf(
        expression: KtTryExpression,
        context: DetectionContext,
    ): KtExpression? =
        expression.tryBlock.statements
            .lastOrNull()
            ?.takeIf { fails(it, context) }

    private fun fails(
        statement: KtExpression,
        context: DetectionContext,
    ): Boolean = statement is KtThrowExpression || context.assertions.isFailure(statement) || context.assertions.isStandardError(statement)

    /** `try { run() } catch (e: Foo) { return }` followed by `fail()`, which only the exception avoids. */
    private fun handlersSkipFailure(
        expression: KtTryExpression,
        context: DetectionContext,
    ): Boolean {
        val statements = (expression.parent as? KtBlockExpression)?.statements ?: return false
        val next = statements.getOrNull(statements.indexOf(expression) + 1) ?: return false
        return fails(next, context) && handlers(expression).all(::onlyReturns)
    }

    private fun onlyReturns(handler: KtBlockExpression): Boolean {
        val statement = handler.statements.singleOrNull()
        return statement is KtReturnExpression && statement.returnedExpression == null
    }

    /** Whether the failure raised at the end of the `try` is swallowed by one of its own handlers. */
    private fun catchesOwnFailure(
        expression: KtTryExpression,
        context: DetectionContext,
    ): Boolean {
        val failure = failureOf(expression, context) ?: return false
        val thrown = ((failure as? KtThrowExpression)?.thrownExpression as? KtCallExpression)?.calleeName()
        val isError = context.assertions.isFailure(failure) || thrown.orEmpty().endsWith("Error")
        val supertypes = if (isError) AssertionVocabulary.FAILURE_SUPERTYPES else EXCEPTION_SUPERTYPES
        return caughtTypes(expression).any { it in supertypes || it == thrown }
    }

    private fun caughtTypes(expression: KtTryExpression): List<String> =
        expression.catchClauses.mapNotNull { it.catchParameter?.typeReference?.simpleName() }

    /** The `try` is used as a value, or a handler assigns a variable that is read after it. */
    private fun capturesOutcome(
        expression: KtTryExpression,
        body: KtElement,
        context: DetectionContext,
    ): Boolean {
        if (!ValueUse(body, context.file.imports).isStatement(expression)) return true
        val assigned =
            handlers(expression)
                .flatMap { it.collectDescendantsOfType<KtBinaryExpression>() }
                .filter { it.operationToken == KtTokens.EQ }
                .mapNotNull { (it.left as? KtNameReferenceExpression)?.getReferencedName() }
                .toSet()
        return body.collectDescendantsOfType<KtNameReferenceExpression>().any {
            it.textOffset > expression.textRange.endOffset && it.getReferencedName() in assigned
        }
    }

    private companion object {
        /** Types that catch the exception thrown by `error()`, and most exceptions thrown explicitly. */
        val EXCEPTION_SUPERTYPES = setOf("IllegalStateException", "RuntimeException", "Exception", "Throwable")
    }
}
