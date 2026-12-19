package br.com.kotsniff.analyzer.assertions

import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.infixFunctionName
import br.com.kotsniff.analyzer.utils.withReceiver
import br.com.kotsniff.analyzer.utils.writtenName
import br.com.kotsniff.analyzer.vocabulary.AssertionVocabulary
import br.com.kotsniff.analyzer.vocabulary.MockkDsl
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtValueArgument

/** What a literal stands for in the assertion that contains it. */
enum class LiteralRole {
    /** The value the result is compared with: `x shouldBe 5`, `assertEquals(5, x)`, `assert(x == 5)`. */
    EXPECTED_VALUE,

    /** Number of calls: `verify(exactly = 3) { }`. */
    VERIFICATION_COUNT,

    /** Parameter of a matcher: `xs shouldHaveSize 3`, `5.0 plusOrMinus 0.1`, `verify(timeout = 500) { }`. */
    MATCHER_ARGUMENT,

    /** Passed to the code being verified: `sum(2, 3) shouldBe x`, `xs[2] shouldBe x`. */
    INPUT,

    /** None of the above, e.g. `a + 2 shouldBe b`. */
    OTHER,
}

/**
 * Determines the [LiteralRole] of a literal by climbing from it to the nearest assertion. On the
 * expected side the role does not depend on nesting: in `x shouldBe Money(5)`, `5` is expected.
 */
class LiteralRoles(
    private val assertions: AssertionRecognizer,
) {
    fun of(literal: KtElement): LiteralRole {
        // Role on the side of the actual value; the first construct around the literal decides.
        var actualRole = LiteralRole.OTHER

        fun note(role: LiteralRole) {
            if (actualRole == LiteralRole.OTHER) actualRole = role
        }
        var child: PsiElement = literal
        var argument: KtValueArgument? = null
        while (true) {
            val parent = child.parent ?: return LiteralRole.OTHER
            when (parent) {
                is KtValueArgument -> {
                    argument = parent
                }

                is KtArrayAccessExpression -> {
                    if (child !== parent.arrayExpression) note(LiteralRole.INPUT)
                }

                is KtBinaryExpression -> {
                    val operator = parent.infixFunctionName()
                    if (operator == TOLERANCE_OPERATOR && child === parent.right) return LiteralRole.MATCHER_ARGUMENT
                    if (assertions.isAssertion(parent)) {
                        return if (child ===
                            parent.right
                        ) {
                            expectedBy(operator)
                        } else {
                            actualRole.ofActualSide()
                        }
                    }
                    if (parent.operationToken in COMPARISONS) note(LiteralRole.EXPECTED_VALUE)
                    // `verifyCount { 3 * { … } }`.
                    if (parent.operationToken == KtTokens.MUL && parent.right is KtLambdaExpression) return LiteralRole.VERIFICATION_COUNT
                }

                is KtCallExpression -> {
                    inCall(parent, argument, actualRole)?.let { return it }
                    if (argument != null && !argument.isLambda()) note(LiteralRole.INPUT)
                    argument = null
                }
            }
            child = parent
        }
    }

    /** In `xs.any { it == 5 } shouldBe true`, the comparison is part of what is verified. */
    private fun LiteralRole.ofActualSide(): LiteralRole = if (this == LiteralRole.EXPECTED_VALUE) LiteralRole.OTHER else this

    /** Role given by a call that is an assertion or part of one, or `null` for any other call. */
    private fun inCall(
        call: KtCallExpression,
        argument: KtValueArgument?,
        actualRole: LiteralRole,
    ): LiteralRole? {
        // The literal is in the name or in the type arguments: not a value of this call.
        if (argument == null) return null
        val name = call.calleeName().orEmpty()
        val link = assertions.fluentPosition(call)
        return when {
            link != null -> if (link == 0) actualRole else expectedBy(name)
            assertions.isGroup(call) -> if (argument.isLambda()) actualRole else LiteralRole.MATCHER_ARGUMENT
            !assertions.isAssertion(call.withReceiver()) -> null
            name in MockkDsl.BLOCK_VERIFICATIONS -> inVerification(argument)
            name in AssertionVocabulary.EXPECTED_FIRST -> inComparison(call, argument, actualRole)
            AssertionVocabulary.isMatcherName(name) && !argument.isLambda() -> expectedBy(name)
            else -> actualRole
        }
    }

    private fun inVerification(argument: KtValueArgument): LiteralRole =
        when {
            // The block describes the expected calls.
            argument.isLambda() -> LiteralRole.EXPECTED_VALUE

            argument.writtenName in MockkDsl.COUNT_PARAMETERS -> LiteralRole.VERIFICATION_COUNT

            else -> LiteralRole.MATCHER_ARGUMENT
        }

    /** `assertEquals(expected, actual, tolerance)`. */
    private fun inComparison(
        call: KtCallExpression,
        argument: KtValueArgument,
        actualRole: LiteralRole,
    ): LiteralRole {
        if (argument.isLambda()) return actualRole
        val position = call.valueArguments.indexOf(argument)
        return when (argument.writtenName) {
            "expected" -> {
                LiteralRole.EXPECTED_VALUE
            }

            "actual" -> {
                actualRole.ofActualSide()
            }

            null -> {
                if (position ==
                    0
                ) {
                    LiteralRole.EXPECTED_VALUE
                } else if (position == 1) {
                    actualRole.ofActualSide()
                } else {
                    LiteralRole.MATCHER_ARGUMENT
                }
            }

            else -> {
                LiteralRole.MATCHER_ARGUMENT
            }
        }
    }

    private fun expectedBy(matcher: String?): LiteralRole =
        if (matcher in AssertionVocabulary.EQUALITY_MATCHERS) LiteralRole.EXPECTED_VALUE else LiteralRole.MATCHER_ARGUMENT

    private fun KtValueArgument.isLambda(): Boolean = this is KtLambdaArgument || getArgumentExpression() is KtLambdaExpression

    private companion object {
        /** Kotest: `5.0 plusOrMinus 0.1`. */
        const val TOLERANCE_OPERATOR = "plusOrMinus"
        val COMPARISONS =
            setOf(
                KtTokens.EQEQ,
                KtTokens.EXCLEQ,
                KtTokens.EQEQEQ,
                KtTokens.EXCLEQEQEQ,
                KtTokens.LT,
                KtTokens.GT,
                KtTokens.LTEQ,
                KtTokens.GTEQ,
            )
    }
}
