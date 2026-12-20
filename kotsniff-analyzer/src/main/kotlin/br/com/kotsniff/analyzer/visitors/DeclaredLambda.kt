package br.com.kotsniff.analyzer.visitors

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/** Finds the declaration whose declared type is the type of a lambda. */
internal object DeclaredLambda {
    /**
     * The property initialised with [lambda], or the function or getter that returns it, directly or as the
     * value of a branch. `null` when the lambda is used in any other way, e.g. as an argument.
     */
    fun declarationOf(lambda: KtLambdaExpression): KtCallableDeclaration? {
        var value: PsiElement = lambda
        while (true) {
            val parent = value.parent
            when {
                parent is KtProperty -> return parent.takeIf { it.initializer === value }
                parent is KtNamedFunction -> return parent.takeIf { !it.hasBlockBody() && it.bodyExpression === value }
                parent is KtPropertyAccessor -> return parent.property.takeIf { !parent.hasBlockBody() }
                parent is KtReturnExpression -> return returnedFrom(parent)
                !passesValue(parent, value) -> return null
            }
            value = parent
        }
    }

    /** Whether the value of [parent] is, or may be, the one of its child [value]. */
    private fun passesValue(
        parent: PsiElement?,
        value: PsiElement,
    ): Boolean =
        when (parent) {
            is KtParenthesizedExpression, is KtLabeledExpression, is KtWhenExpression -> true
            is KtContainerNodeForControlStructureBody -> parent.parent is KtIfExpression
            is KtIfExpression -> value is KtContainerNodeForControlStructureBody
            is KtWhenEntry -> parent.expression === value
            is KtBinaryExpression -> parent.operationToken == KtTokens.ELVIS
            is KtBlockExpression -> parent.statements.lastOrNull() === value && isBranch(parent)
            else -> false
        }

    private fun isBranch(block: KtBlockExpression): Boolean =
        block.parent is KtContainerNodeForControlStructureBody || block.parent is KtWhenEntry

    private fun returnedFrom(expression: KtReturnExpression): KtCallableDeclaration? {
        val function = generateSequence(expression.parent) { it.parent }.firstOrNull { it is KtNamedFunction || it is KtPropertyAccessor }
        val declaration = if (function is KtPropertyAccessor) function.property else function as? KtNamedFunction
        // A label may name a lambda around the return instead of the function.
        return declaration?.takeIf { expression.getLabelName() == null || expression.getLabelName() == it.name }
    }
}
