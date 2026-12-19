package br.com.kotsniff.analyzer.index

import br.com.kotsniff.analyzer.assertions.AssertionRecognizer
import br.com.kotsniff.analyzer.index.CallSites.simpleName
import br.com.kotsniff.analyzer.utils.ancestorsWithin
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.children
import br.com.kotsniff.analyzer.utils.userOfValue
import br.com.kotsniff.analyzer.vocabulary.AssertionVocabulary
import br.com.kotsniff.analyzer.vocabulary.MockkDsl
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * What must hold for a function to make an assertion **every time** it finishes.
 *
 * It tells a helper that always verifies something from one that verifies only under a condition
 * (`if (isRelease) x shouldBe y`). Like in the rest of the index, no PSI element is kept.
 */
sealed interface AssertionPath {
    /** An assertion written in the body; see [AssertionFact]. */
    data class Assertion(
        val fact: AssertionFact,
    ) : AssertionPath

    /** A call that asserts if its target does. */
    data class Call(
        val site: CallSite,
    ) : AssertionPath

    /** Parts that all run: one that asserts is enough. Without parts, nothing is asserted. */
    data class AnyOf(
        val parts: List<AssertionPath>,
    ) : AssertionPath

    /** Alternatives of which only one runs: each of them has to assert. */
    data class AllOf(
        val branches: List<AssertionPath>,
    ) : AssertionPath

    companion object {
        private val NOTHING = AnyOf(emptyList())

        /** A branch that always throws: the function does not finish there, so nothing is missing. */
        private val NEVER_FINISHES = AllOf(emptyList())

        /** Operators whose right side may not run. */
        private val SHORT_CIRCUIT = setOf(KtTokens.ELVIS, KtTokens.ANDAND, KtTokens.OROR)

        /**
         * Reads the path of [body]. A condition is an `if`, a `when`, a `catch`, the right side of `?:`,
         * `&&` and `||`, a safe call, or an earlier `return`, `break` or `continue`. Loops and lambdas are
         * assumed to run, as in the rest of the analysis. A `when` is only known to be exhaustive when it
         * has an `else`.
         */
        fun of(
            body: PsiElement,
            recognizer: AssertionRecognizer,
        ): AssertionPath = Reader(recognizer).read(body)

        private class Reader(
            private val recognizer: AssertionRecognizer,
        ) {
            fun read(element: PsiElement?): AssertionPath {
                if (element == null) return NOTHING
                // Before the assertions, because `x?.shouldBe(1)` is one that may not run.
                if (element is KtSafeQualifiedExpression) return read(element.receiverExpression)
                if (recognizer.isAssertion(element)) return AnyOf(recognizer.assertionFacts(element).map(::Assertion))
                return when (element) {
                    is KtClassOrObject -> NOTHING

                    // Declaring a local function does not run it; an anonymous function is a lambda.
                    is KtNamedFunction -> if (element.name == null) read(element.bodyExpression) else NOTHING

                    is KtBlockExpression -> readStatements(element.statements)

                    is KtIfExpression -> readIf(element)

                    is KtWhenExpression -> readWhen(element)

                    is KtTryExpression -> readTry(element)

                    is KtBinaryExpression -> readBinary(element)

                    is KtCallExpression -> readCall(element)

                    is KtCallableReferenceExpression -> AnyOf(listOfNotNull(CallSites.ofReference(element)?.let(::Call)))

                    else -> readChildren(element)
                }
            }

            private fun readChildren(element: PsiElement): AssertionPath {
                val parts =
                    element
                        .children()
                        .map(::read)
                        .filter { it != NOTHING }
                        .toList()
                return parts.singleOrNull() ?: AnyOf(parts)
            }

            private fun readIf(expression: KtIfExpression): AssertionPath {
                val otherwise = expression.`else`
                val branches = if (otherwise == null) NOTHING else AllOf(listOf(readBranch(expression.then), readBranch(otherwise)))
                return AnyOf(listOf(read(expression.condition), branches))
            }

            private fun readWhen(expression: KtWhenExpression): AssertionPath {
                val hasElse = expression.entries.any { it.isElse }
                val branches = if (hasElse) AllOf(expression.entries.map { readBranch(it.expression) }) else NOTHING
                return AnyOf(listOf(read(expression.subjectExpression), branches))
            }

            private fun readTry(expression: KtTryExpression): AssertionPath {
                val attempt = read(expression.tryBlock)
                val handlers = if (expectsException(expression)) emptyList() else expression.catchClauses.map { readBranch(it.catchBody) }
                return AnyOf(listOf(AllOf(handlers + attempt), read(expression.finallyBlock)))
            }

            /** `try { run(); fail() } catch (e: Foo) { }` verifies that the exception is thrown. */
            private fun expectsException(expression: KtTryExpression): Boolean =
                recognizer.isFailure(expression.tryBlock.statements.lastOrNull()) &&
                    expression.catchClauses.none {
                        it.catchParameter?.typeReference?.simpleName() in AssertionVocabulary.FAILURE_SUPERTYPES
                    }

            /** One of several alternatives. */
            private fun readBranch(branch: KtExpression?): AssertionPath {
                val statements = (branch as? KtBlockExpression)?.statements ?: listOfNotNull(branch)
                val throws = statements.lastOrNull().let { it is KtThrowExpression || recognizer.isStandardError(it) }
                return if (throws && statements.none(::mayLeave)) NEVER_FINISHES else read(branch)
            }

            private fun readBinary(expression: KtBinaryExpression): AssertionPath =
                if (expression.operationToken in SHORT_CIRCUIT) {
                    read(expression.left)
                } else {
                    AnyOf(listOfNotNull(CallSites.ofInfix(expression)?.let(::Call), readChildren(expression)))
                }

            private fun readCall(call: KtCallExpression): AssertionPath {
                val target = listOfNotNull(CallSites.of(call)?.let(::Call))
                // The lambda of `every { }` only records a stub.
                return if (call.calleeName() in MockkDsl.STUBBING_FUNCTIONS) AnyOf(target) else AnyOf(target + readChildren(call))
            }

            /** Statements after one that may leave the block may not run. */
            private fun readStatements(statements: List<KtExpression>): AssertionPath {
                val exit = statements.indexOfFirst(::mayLeave)
                if (exit == -1) return AnyOf(statements.map(::read))
                val leaving = statements[exit]
                val last =
                    if (leaving is KtIfExpression && isGuard(leaving)) {
                        // `if (c) { …; return }; rest` is the same as `if (c) { … } else { rest }`.
                        val branches = AllOf(listOf(read(leaving.then), readStatements(statements.drop(exit + 1))))
                        AnyOf(listOf(read(leaving.condition), branches))
                    } else {
                        read(leaving)
                    }
                return AnyOf(statements.take(exit).map(::read) + last)
            }

            /** An `if` without `else` whose branch always ends by leaving. */
            private fun isGuard(expression: KtIfExpression): Boolean {
                val branch = expression.then
                val last = if (branch is KtBlockExpression) branch.statements.lastOrNull() else branch
                return expression.`else` == null && isJump(last) && expression.condition?.let(::mayLeave) != true
            }

            private fun isJump(element: PsiElement?): Boolean =
                element is KtReturnExpression || element is KtBreakExpression || element is KtContinueExpression

            /** Whether [statement] has a jump to a place outside it. */
            private fun mayLeave(statement: PsiElement): Boolean {
                fun visit(element: PsiElement): Boolean =
                    when {
                        element is KtNamedFunction || element is KtClassOrObject -> false
                        isJump(element) && !staysInside(element as KtExpressionWithLabel, statement) -> true
                        else -> element.children().any(::visit)
                    }
                return visit(statement)
            }

            /**
             * Whether the target of [jump] is part of [statement]: the lambda named by `return@forEach`, or the
             * loop of a `break` or `continue`. A `return` without a label always leaves the function.
             */
            private fun staysInside(
                jump: KtExpressionWithLabel,
                statement: PsiElement,
            ): Boolean {
                val label = jump.getLabelName()
                val around = jump.ancestorsWithin(statement) + statement
                return if (jump is KtReturnExpression) {
                    label != null && around.filterIsInstance<KtLambdaExpression>().any { label in labelsOf(it) }
                } else {
                    around.filterIsInstance<KtLoopExpression>().any { label == null || label in labelsOf(it) }
                }
            }

            /** The label written before [target] and, for a lambda, the name of the function that receives it. */
            private fun labelsOf(target: KtExpression): List<String> =
                listOfNotNull(
                    (target.parent as? KtLabeledExpression)?.getLabelName(),
                    (target as? KtLambdaExpression)?.let { it.userOfValue() as? KtCallExpression }?.calleeName(),
                )
        }
    }
}
