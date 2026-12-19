package br.com.kotsniff.analyzer.flow

import br.com.kotsniff.analyzer.assertions.AssertionRecognizer
import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.index.FileSummary
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.children
import br.com.kotsniff.analyzer.utils.dottedName
import br.com.kotsniff.analyzer.utils.infixFunctionName
import br.com.kotsniff.analyzer.utils.lambdas
import br.com.kotsniff.analyzer.vocabulary.CallCatalog
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtUnaryExpression

/**
 * Finds what may change the state of the program when a piece of code runs.
 *
 * An element is a **read**, and therefore not an effect, when it is a property or index access, an
 * operator, a call to an accessor (`get…`, `is…`, `has…`), to a query of the standard library (see
 * [CallCatalog.isRead]) or to the constructor of a `data`, `enum` or `value` class of the project.
 * Assignments, increments and every other call are effects: a call with unknown behaviour is assumed
 * to change something. A callable reference given to a function (`xs.map(::save)`) counts as a call.
 */
class Effects(
    private val index: ProjectIndex,
    private val file: FileSummary,
    private val assertions: AssertionRecognizer,
) {
    /** Assignments and calls inside [root] that may change state, in source order. */
    fun of(root: PsiElement): List<PsiElement> {
        val result = mutableListOf<PsiElement>()

        fun visit(element: PsiElement) {
            // Declaring a function or a class does not run it; neither does keeping a lambda.
            if (element is KtNamedFunction || element is KtClassOrObject) return
            if (element is KtLambdaExpression && element.parent is KtProperty) return
            val operands = assertions.operandsOf(element)
            if (operands != null) {
                operands.forEach(::visit)
                return
            }
            if (isEffect(element)) result.add(element)
            element.children().forEach(::visit)
        }
        visit(root)
        return result
    }

    private fun isEffect(element: PsiElement): Boolean =
        when (element) {
            is KtBinaryExpression -> {
                element.operationToken in KtTokens.ALL_ASSIGNMENTS || element.infixFunctionName()?.let { !CallCatalog.isRead(it) } == true
            }

            is KtUnaryExpression -> {
                element.operationToken == KtTokens.PLUSPLUS || element.operationToken == KtTokens.MINUSMINUS
            }

            is KtCallExpression -> {
                !isRead(element)
            }

            is KtCallableReferenceExpression -> {
                !isRead(element)
            }

            else -> {
                false
            }
        }

    private fun isRead(call: KtCallExpression): Boolean {
        val name = call.calleeName()?.let(file.imports::originalName) ?: return false
        return CallCatalog.isRead(name) ||
            // Without a lambda, `service.run()` is not the scope function.
            (name in CallCatalog.TRANSPARENT && call.lambdas().isNotEmpty()) ||
            assertions.isGroup(call) ||
            index.findClass(name, file)?.isValueHolder == true
    }

    private fun isRead(reference: KtCallableReferenceExpression): Boolean {
        // A reference that is only stored runs nothing.
        val site = CallSites.ofReference(reference) ?: return true
        val name = file.imports.originalName(site.name)
        if (CallCatalog.isRead(name) || index.findClass(name, file)?.isValueHolder == true) return true
        // `User::name` is a property, which is a read, unless the project declares a function so named.
        val owner = reference.receiverExpression?.dottedName()?.substringAfterLast('.')
        return owner?.firstOrNull()?.isUpperCase() == true && index.resolve(site, file).isEmpty()
    }

    companion object {
        /** Short name of an effect, for explanations. */
        fun describe(effect: PsiElement): String =
            when (effect) {
                is KtCallExpression -> {
                    "the call to '${effect.calleeName() ?: effect.calleeExpression?.text}'"
                }

                is KtBinaryExpression -> {
                    effect.infixFunctionName()?.let { "the call to '$it'" }
                        ?: "the assignment to '${effect.left?.text}'"
                }

                is KtUnaryExpression -> {
                    "the change of '${effect.baseExpression?.text}'"
                }

                is KtCallableReferenceExpression -> {
                    "the call through '${effect.text}'"
                }

                else -> {
                    "'${effect.text}'"
                }
            }
    }
}
