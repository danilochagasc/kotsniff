package br.com.kotsniff.analyzer.visitors

import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.index.CallSites.isText
import br.com.kotsniff.analyzer.index.CallSites.simpleName
import br.com.kotsniff.analyzer.index.FileSummary
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.index.Receiver
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.explicitReceiver
import br.com.kotsniff.analyzer.utils.unwrapped
import br.com.kotsniff.analyzer.utils.userOfValue
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType

/**
 * Decides, without resolving types, whether an expression is certainly a `String`, and so names a block in
 * `title { }`. The same syntax calls a function with a lambda (`client.use { }`), so there must be
 * evidence: a literal, a concatenation that starts with text, or a declaration in the analysed code.
 */
internal class TextEvidence(
    private val project: ProjectIndex,
    private val file: FileSummary,
) {
    fun isText(expression: KtExpression?): Boolean = isText(expression, emptySet())

    /** Whether `receiver.name` is text. */
    fun isTextProperty(
        receiver: KtExpression,
        name: String,
    ): Boolean {
        val value = receiver.unwrapped()
        // `X::run.name`: every callable reference has a name.
        if (value is KtCallableReferenceExpression) return name == "name"
        return when (val known = CallSites.receiver(value)) {
            is Receiver.Typed -> project.isTextProperty(name, known.type, file) == true
            is Receiver.Named -> project.isTextProperty(name, known.name, file) == true
            Receiver.Self, Receiver.None -> false
            Receiver.Unknown -> value is KtNameReferenceExpression && isTextOfElement(value, name)
        }
    }

    /** @param visited Declarations being examined, so that a variable defined by itself ends the search. */
    private fun isText(
        expression: KtExpression?,
        visited: Set<PsiElement>,
    ): Boolean =
        when (val value = expression?.unwrapped()) {
            is KtStringTemplateExpression -> true
            is KtBinaryExpression -> value.operationToken == KtTokens.PLUS && isText(value.left, visited)
            is KtNameReferenceExpression -> isTextVariable(value, visited)
            is KtDotQualifiedExpression -> isTextMember(value, visited)
            else -> false
        }

    private fun isTextMember(
        expression: KtDotQualifiedExpression,
        visited: Set<PsiElement>,
    ): Boolean =
        when (val member = expression.selectorExpression) {
            is KtNameReferenceExpression -> {
                isTextProperty(expression.receiverExpression, member.getReferencedName())
            }

            is KtCallExpression -> {
                val function = member.calleeName()
                function == "toString" || (function in TEXT_TO_TEXT && isText(expression.receiverExpression, visited))
            }

            else -> {
                false
            }
        }

    private fun isTextVariable(
        reference: KtNameReferenceExpression,
        visited: Set<PsiElement>,
    ): Boolean {
        val name = reference.getReferencedName()
        val declaration = CallSites.findDeclaration(name, reference)
        if (declaration != null && declaration in visited) return false
        val type = declaration?.typeReference
        return when {
            type != null -> type.isText()
            declaration is KtProperty -> isText(declaration.initializer, visited + declaration)
            else -> elementsNamed(reference)?.let { areText(it) } ?: (declaration == null && project.isTextVariable(name, file))
        }
    }

    /** `case.description`, where `case` goes through the elements of a collection. */
    private fun isTextOfElement(
        reference: KtNameReferenceExpression,
        name: String,
    ): Boolean {
        val elements = elementsNamed(reference) ?: return false
        val type = typeOfElements(elements)
        if (type != null) return project.isTextProperty(name, type, file) == true
        // The collection comes from elsewhere. The class of the cases is taken to be the one declared with the
        // test, if every property of the file with this name is text and no function of the project has it.
        val sameFile = file.properties.filter { it.owner != null && it.name == name }
        return sameFile.isNotEmpty() && sameFile.all { it.isText } && !project.declaresFunction(name)
    }

    /** The collection whose elements the lambda parameter, or the loop variable, [reference] stands for. */
    private fun elementsNamed(reference: KtNameReferenceExpression): KtExpression? {
        val name = reference.getReferencedName()
        for (scope in generateSequence(reference.parent) { it.parent }) {
            if (scope is KtForExpression && scope.loopParameter?.name == name) return scope.loopRange
            if (scope is KtFunctionLiteral) {
                val isParameter = scope.valueParameters.lastOrNull()?.name == name
                val isImplicit = name == IMPLICIT_PARAMETER && scope.valueParameters.isEmpty()
                if (isParameter || isImplicit) return iteratedBy(scope)
            }
            if (scope is KtCallableDeclaration && scope !is KtFunctionLiteral && scope.name == name) return null
        }
        return null
    }

    private fun iteratedBy(literal: KtFunctionLiteral): KtExpression? {
        val call = (literal.parent as? KtLambdaExpression)?.userOfValue() as? KtCallExpression
        return call?.takeIf { it.calleeName() in ITERATIONS }?.explicitReceiver()
    }

    private fun areText(collection: KtExpression): Boolean =
        when (val value = originOf(collection, emptySet())) {
            is KtTypeReference -> {
                value.elementType()?.isText() == true
            }

            is KtCallExpression -> {
                value.elements().let { elements ->
                    elements.isNotEmpty() &&
                        elements.all { it is KtStringTemplateExpression }
                }
            }

            else -> {
                false
            }
        }

    /** Type of the elements, when it is in the type of the collection or all of them call the same constructor. */
    private fun typeOfElements(collection: KtExpression): String? =
        when (val value = originOf(collection, emptySet())) {
            is KtTypeReference -> {
                value.elementType()?.simpleName()
            }

            is KtCallExpression -> {
                value
                    .elements()
                    .map { (CallSites.receiver(it) as? Receiver.Typed)?.type }
                    .distinct()
                    .singleOrNull()
            }

            else -> {
                null
            }
        }

    /** The declared type or the initial value of the variable [collection], or the expression itself. */
    private fun originOf(
        collection: KtExpression,
        visited: Set<PsiElement>,
    ): PsiElement? {
        val value = collection.unwrapped()
        if (value !is KtNameReferenceExpression) return value
        val declaration = CallSites.findDeclaration(value.getReferencedName(), value) ?: return null
        if (declaration in visited) return null
        val initializer = (declaration as? KtProperty)?.initializer
        return declaration.typeReference ?: initializer?.let { originOf(it, visited + declaration) }
    }

    private fun KtTypeReference.elementType(): KtTypeReference? =
        (typeElement as? KtUserType)?.takeIf { it.referencedName in COLLECTION_TYPES }?.typeArgumentsAsTypes?.singleOrNull()

    private fun KtCallExpression.elements(): List<KtExpression> =
        if (calleeName() in COLLECTION_BUILDERS) valueArguments.mapNotNull { it.getArgumentExpression() } else emptyList()

    private companion object {
        const val IMPLICIT_PARAMETER = "it"

        /** Extensions of `String` in the standard library that return a `String`. */
        val TEXT_TO_TEXT = setOf("trim", "trimIndent", "trimMargin", "format", "lowercase", "uppercase", "replace", "repeat")

        /** Standard-library functions whose lambda receives each element as its last parameter. */
        val ITERATIONS = setOf("forEach", "forEachIndexed", "onEach", "onEachIndexed", "map", "mapIndexed")

        /** Standard-library types with one type argument, the type of their elements. */
        val COLLECTION_TYPES = setOf("List", "Set", "Collection", "Iterable", "Sequence", "Array", "MutableList", "MutableSet")

        /** Standard-library functions whose arguments are the elements of the collection they return. */
        val COLLECTION_BUILDERS = setOf("listOf", "setOf", "arrayOf", "sequenceOf", "mutableListOf", "mutableSetOf")
    }
}
