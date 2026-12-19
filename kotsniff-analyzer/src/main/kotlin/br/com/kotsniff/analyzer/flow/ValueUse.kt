package br.com.kotsniff.analyzer.flow

import br.com.kotsniff.analyzer.index.ImportTable
import br.com.kotsniff.analyzer.utils.ancestorsWithin
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.infixFunctionName
import br.com.kotsniff.analyzer.utils.userOfValue
import br.com.kotsniff.analyzer.utils.withReceiver
import br.com.kotsniff.analyzer.vocabulary.AssertionVocabulary
import br.com.kotsniff.analyzer.vocabulary.CallCatalog
import br.com.kotsniff.analyzer.vocabulary.MockkDsl
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/** Decides whether an `if`, `when` or `try` of a test is a statement, and whether the value of a conditional is used. */
class ValueUse(
    private val body: KtElement,
    private val imports: ImportTable,
) {
    sealed interface Use {
        /** The conditional only chooses what is executed. */
        data object None : Use

        data class Value(
            val explanation: String,
        ) : Use

        /** It ends a lambda given to [function], and it is not known what that does with the result. */
        data class Unknown(
            val function: String,
        ) : Use
    }

    /**
     * Whether [expression] is written as a statement: directly in a block, or as the body without
     * braces of a loop or of a branch that is itself a statement. The `if` of an `else if` is part of
     * the first one.
     */
    fun isStatement(expression: KtExpression): Boolean =
        when (val parent = expression.parent) {
            is KtBlockExpression -> true
            is KtContainerNodeForControlStructureBody -> isStatementBranch(parent, expression)
            is KtWhenEntry -> (parent.parent as? KtWhenExpression)?.let(::isStatement) == true
            else -> false
        }

    private fun isStatementBranch(
        branch: KtContainerNodeForControlStructureBody,
        expression: KtExpression,
    ): Boolean =
        when (val owner = branch.parent) {
            is KtLoopExpression -> true
            is KtIfExpression -> !(owner.`else` === expression && expression is KtIfExpression) && isStatement(owner)
            else -> false
        }

    /** What happens to the value of a conditional in statement position. */
    fun useOf(conditional: KtExpression): Use {
        answerAround(conditional)?.let { return Use.Value("It is part of the answer ('$it') of a stub, not of the test.") }
        // Without an `else`, an `if` has no value.
        return if (conditional is KtIfExpression && !hasElse(conditional)) Use.None else resultOf(conditional)
    }

    private fun hasElse(expression: KtIfExpression): Boolean =
        when (val alternative = expression.`else`) {
            null -> false
            is KtIfExpression -> hasElse(alternative)
            else -> true
        }

    private fun answerAround(element: PsiElement): String? =
        element
            .ancestorsWithin(body)
            .filterIsInstance<KtLambdaExpression>()
            .mapNotNull { lambda ->
                when (val user = lambda.userOfValue()) {
                    is KtBinaryExpression -> user.infixFunctionName()
                    is KtCallExpression -> user.calleeName()
                    else -> null
                }
            }.firstOrNull { it in MockkDsl.ANSWER_FUNCTIONS }

    /** What happens to the result of an expression, given where it is written. */
    private fun resultOf(expression: PsiElement): Use =
        when (val parent = expression.parent) {
            is KtBlockExpression -> if (parent.statements.lastOrNull() === expression) resultOfBlock(parent) else Use.None
            is KtParenthesizedExpression, is KtLabeledExpression -> resultOf(parent)
            is KtContainerNodeForControlStructureBody -> resultOfBranch(parent)
            is KtWhenEntry -> resultOf(parent.parent)
            else -> Use.Value("Its value is used as part of an expression.")
        }

    private fun resultOfBranch(branch: KtContainerNodeForControlStructureBody): Use {
        val owner = branch.parent
        return if (owner is KtIfExpression && hasElse(owner)) resultOf(owner) else Use.None
    }

    private fun resultOfBlock(block: KtBlockExpression): Use =
        when (val parent = block.parent) {
            is KtFunctionLiteral -> resultOfLambda(parent)
            is KtContainerNodeForControlStructureBody -> resultOfBranch(parent)
            is KtWhenEntry -> resultOf(parent.parent)
            is KtTryExpression -> resultOf(parent)
            is KtCatchClause -> resultOf(parent.parent)
            else -> Use.None
        }

    private fun resultOfLambda(literal: KtFunctionLiteral): Use {
        val lambda = literal.parent as KtLambdaExpression
        // The result of the test body itself is discarded.
        if (lambda === body) return Use.None
        val call = lambda.userOfValue() as? KtCallExpression ?: return Use.Unknown("a variable")
        val name = imports.originalName(call.calleeName().orEmpty())
        return when {
            name in CallCatalog.USES_LAMBDA_RESULT -> Use.Value("It is the value returned to '$name'.")
            name in AssertionVocabulary.AMBIGUOUS_QUANTIFIERS -> Use.Value("It is the result verified by '$name'.")
            name in CallCatalog.DISCARDS_LAMBDA_RESULT -> Use.None
            name in CallCatalog.RETURNS_LAMBDA_RESULT -> resultOf(call.withReceiver())
            else -> Use.Unknown(name)
        }
    }
}
