package br.com.kotsniff.analyzer.utils

import br.com.kotsniff.core.models.CodeLocation
import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList

/**
 * Computes a [CodeLocation] for a PSI element.
 *
 * Line/column numbers are 1-based; [CodeLocation.endColumn] is exclusive.
 */
fun KtElement.toCodeLocation(filePath: String): CodeLocation {
    val fileText = this.containingFile.text
    val offset = this.textOffset

    val line = fileText.substring(0, offset).count { it == '\n' } + 1
    val lastNewLineIndex = fileText.lastIndexOf('\n', offset - 1)
    val column = offset - (if (lastNewLineIndex == -1) 0 else lastNewLineIndex + 1) + 1

    val endOffset = this.textRange.endOffset
    val endLine = fileText.substring(0, endOffset).count { it == '\n' } + 1
    val lastNewLineBeforeEnd = fileText.lastIndexOf('\n', endOffset - 1)
    val endColumn = endOffset - (if (lastNewLineBeforeEnd == -1) 0 else lastNewLineBeforeEnd + 1) + 1

    return CodeLocation(
        filePath = filePath,
        line = line,
        column = column,
        endLine = endLine,
        endColumn = endColumn,
    )
}

/** Name of the called function, or `null` when the callee is not a plain name (e.g. `"x" { }`). */
fun KtCallExpression.calleeName(): String? = (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()

/** The receiver of a call written as `receiver.call()` or `receiver?.call()`. */
fun KtCallExpression.explicitReceiver(): KtExpression? {
    val qualified = parent as? KtQualifiedExpression ?: return null
    return if (qualified.selectorExpression === this) qualified.receiverExpression else null
}

/** The whole `receiver.call()` expression when there is a receiver, or the call itself. */
fun KtCallExpression.withReceiver(): KtExpression = if (explicitReceiver() != null) parent as KtExpression else this

/** The operator of an infix call to a named function (`a shouldBe b`), or `null` for `+`, `==`, …. */
fun KtBinaryExpression.infixFunctionName(): String? =
    if (operationToken == KtTokens.IDENTIFIER) operationReference.getReferencedName() else null

/** `a.b.C` as text when the expression is only made of names, or `null`. */
fun KtExpression.dottedName(): String? =
    when (this) {
        is KtNameReferenceExpression -> {
            getReferencedName()
        }

        is KtQualifiedExpression -> {
            val left = receiverExpression.dottedName()
            val right = (selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
            if (left != null && right != null) "$left.$right" else null
        }

        else -> {
            null
        }
    }

/** The lambda written outside the parentheses, if any. */
fun KtCallExpression.trailingLambda(): KtLambdaExpression? = lambdaArguments.firstOrNull()?.getLambdaExpression()

/** Every lambda passed to the call, inside or outside the parentheses. */
fun KtCallExpression.lambdas(): List<KtLambdaExpression> =
    valueArguments.mapNotNull { it.getArgumentExpression()?.unwrapped() as? KtLambdaExpression }

/** The expression without surrounding parentheses and labels. */
fun KtExpression.unwrapped(): KtExpression {
    var current = this
    while (true) {
        current =
            when (current) {
                is KtParenthesizedExpression -> current.expression ?: return current
                is KtLabeledExpression -> current.baseExpression ?: return current
                else -> return current
            }
    }
}

/** The call, infix call or declaration that takes this expression as a value. */
fun KtElement.userOfValue(): PsiElement? =
    generateSequence(parent) { it.parent }
        .dropWhile { it is KtValueArgument || it is KtValueArgumentList || it is KtLabeledExpression || it is KtParenthesizedExpression }
        .firstOrNull()

val KtValueArgument.writtenName: String?
    get() = getArgumentName()?.asName?.asString()

/** The boolean value of a `true`/`false` literal, or `null` for anything else. */
fun KtExpression.booleanLiteral(): Boolean? = (this as? KtConstantExpression)?.text?.toBooleanStrictOrNull()

fun PsiElement.children(): Sequence<PsiElement> = generateSequence(firstChild) { it.nextSibling }

/** Ancestors from the parent up to, and excluding, [root]. */
fun PsiElement.ancestorsWithin(root: PsiElement): Sequence<PsiElement> = generateSequence(parent) { it.parent }.takeWhile { it !== root }

/**
 * Text of an element with layout removed: its tokens joined by one space, without comments. Two
 * expressions that differ only in formatting are equal; the content of string literals is kept.
 */
fun PsiElement.normalizedText(): String {
    val tokens = mutableListOf<String>()

    fun collect(element: PsiElement) {
        if (element is PsiWhiteSpace || element is PsiComment) return
        if (element.firstChild == null) {
            if (element.textLength > 0) tokens.add(element.text)
        } else {
            element.children().forEach(::collect)
        }
    }
    collect(this)
    return tokens.joinToString(" ")
}
