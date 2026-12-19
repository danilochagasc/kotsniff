package br.com.kotsniff.analyzer.flow

import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.index.FileSummary
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.index.Receiver
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.children
import br.com.kotsniff.analyzer.utils.infixFunctionName
import br.com.kotsniff.analyzer.utils.userOfValue
import br.com.kotsniff.analyzer.vocabulary.CallCatalog
import br.com.kotsniff.analyzer.vocabulary.MockkDsl
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtValueArgument

/** Who runs a piece of code written inside a test. */
enum class Runner {
    /** The test itself, in order: the test waits for it to end. */
    TEST,

    /** The code under test or a double: the code is a function given to it. */
    SUPPLIED,

    /** The structure does not tell (e.g. another coroutine, or a helper with unknown behaviour). */
    UNDETERMINED,
}

/** @property because Name of the function or declaration that led to the conclusion, if any. */
data class FlowVerdict(
    val runner: Runner,
    val because: String? = null,
)

/**
 * Determines who runs an element of a test body by examining each function between the element and the
 * body. One function handed to the code under test is enough to take everything inside it out of the
 * test's own flow.
 */
class ExecutionFlow(
    private val index: ProjectIndex,
    private val file: FileSummary,
) {
    fun runnerOf(
        element: PsiElement,
        body: KtElement,
    ): FlowVerdict = runnerOf(element, body, emptySet())

    private fun runnerOf(
        element: PsiElement,
        body: KtElement,
        visited: Set<KtNamedDeclaration>,
    ): FlowVerdict {
        val verdicts =
            boundaries(element, body).map { boundary ->
                when (boundary) {
                    is KtClassOrObject -> FlowVerdict(Runner.SUPPLIED, boundary.name ?: "object")
                    is KtNamedFunction -> declared(boundary, body, visited)
                    else -> literal(boundary as KtFunctionLiteral, body, visited)
                }
            }
        return verdicts.firstOrNull { it.runner == Runner.SUPPLIED }
            ?: verdicts.firstOrNull { it.runner == Runner.UNDETERMINED }
            ?: FlowVerdict(Runner.TEST)
    }

    /** Functions and classes declared inside [body] around [element], innermost first. */
    private fun boundaries(
        element: PsiElement,
        body: KtElement,
    ): List<PsiElement> {
        val bodyLiteral = (body as? KtLambdaExpression)?.functionLiteral
        return generateSequence(element.parent) { it.parent }
            .takeWhile { it !== body && it !== bodyLiteral }
            .filter { it is KtFunctionLiteral || it is KtNamedFunction || it is KtClassOrObject }
            // A method belongs to its class, which is already a boundary.
            .filterNot { it is KtNamedFunction && it.isMember() }
            .toList()
    }

    private fun KtNamedFunction.isMember(): Boolean = parent?.parent is KtClassOrObject

    private fun literal(
        literal: KtFunctionLiteral,
        body: KtElement,
        visited: Set<KtNamedDeclaration>,
    ): FlowVerdict {
        val expression = literal.parent as KtLambdaExpression
        return when (val user = expression.userOfValue()) {
            is KtCallExpression -> receivedBy(user)
            is KtBinaryExpression -> FlowVerdict(if (user.isAnswer()) Runner.SUPPLIED else Runner.UNDETERMINED, user.infixFunctionName())
            is KtProperty -> declared(user, body, visited)
            else -> FlowVerdict(Runner.UNDETERMINED)
        }
    }

    private fun KtBinaryExpression.isAnswer(): Boolean = infixFunctionName() in MockkDsl.ANSWER_FUNCTIONS

    /** What [call] does with a function passed to it. */
    private fun receivedBy(call: KtCallExpression): FlowVerdict {
        val name = file.imports.originalName(call.calleeName().orEmpty())
        val site = CallSites.of(call) ?: return FlowVerdict(Runner.UNDETERMINED)
        val declared = index.resolve(site, file)
        return when {
            name in MockkDsl.ANSWER_FUNCTIONS -> {
                FlowVerdict(Runner.SUPPLIED, name)
            }

            declared.isNotEmpty() -> {
                val isProduction = declared.none { it.isTestCode }
                FlowVerdict(if (isProduction) Runner.SUPPLIED else Runner.UNDETERMINED, name)
            }

            belongsToProduction(site.receiver, name) -> {
                FlowVerdict(Runner.SUPPLIED, name)
            }

            name in CallCatalog.IN_PLACE || name.startsWith(SHOULD_PREFIX) -> {
                FlowVerdict(Runner.TEST, name)
            }

            else -> {
                FlowVerdict(Runner.UNDETERMINED, name)
            }
        }
    }

    /** A constructor, or a method of a variable, whose class is production code of the project. */
    private fun belongsToProduction(
        receiver: Receiver,
        name: String,
    ): Boolean {
        val type =
            when (receiver) {
                Receiver.None -> name
                is Receiver.Typed -> receiver.type.takeUnless { name in CallCatalog.IN_PLACE }
                is Receiver.Named -> receiver.name
                Receiver.Self, Receiver.Unknown -> null
            }
        return type?.let { index.findClass(it, file) }?.isTestCode == false
    }

    /** A local function or a lambda kept in a variable runs where it is used. */
    private fun declared(
        declaration: KtNamedDeclaration,
        body: KtElement,
        visited: Set<KtNamedDeclaration>,
    ): FlowVerdict {
        val name = declaration.name
        if (name == null || declaration in visited) return FlowVerdict(Runner.UNDETERMINED, name)
        val uses = referencesTo(name, body).filterNot { declaration.textRange.contains(it.textRange) }
        val verdicts = uses.map { use -> usedBy(use, body, visited + declaration) }.toSet()
        return verdicts.singleOrNull() ?: FlowVerdict(commonRunner(verdicts), name)
    }

    private fun commonRunner(verdicts: Set<FlowVerdict>): Runner =
        verdicts.map { it.runner }.distinct().singleOrNull() ?: Runner.UNDETERMINED

    private fun usedBy(
        reference: KtNameReferenceExpression,
        body: KtElement,
        visited: Set<KtNamedDeclaration>,
    ): FlowVerdict {
        val parent = reference.parent
        if (parent is KtCallExpression && parent.calleeExpression === reference) return runnerOf(parent, body, visited)
        val value = if (parent is KtCallableReferenceExpression) parent else reference
        val user = value.userOfValue()
        // The function is handed over, so the receiver decides; where that happens is also relevant.
        return if (user is KtCallExpression && value.parent is KtValueArgument) receivedBy(user) else FlowVerdict(Runner.UNDETERMINED)
    }

    private fun referencesTo(
        name: String,
        root: PsiElement,
    ): List<KtNameReferenceExpression> {
        val own = listOfNotNull(root as? KtNameReferenceExpression).filter { it.getReferencedName() == name }
        return own + root.children().flatMap { referencesTo(name, it) }
    }

    private companion object {
        /** Kotest functions such as `shouldThrow { }` run their block before returning. */
        const val SHOULD_PREFIX = "should"
    }
}
