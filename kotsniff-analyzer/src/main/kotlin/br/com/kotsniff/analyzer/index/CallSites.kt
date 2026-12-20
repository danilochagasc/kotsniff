package br.com.kotsniff.analyzer.index

import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.dottedName
import br.com.kotsniff.analyzer.utils.explicitReceiver
import br.com.kotsniff.analyzer.utils.infixFunctionName
import br.com.kotsniff.analyzer.utils.trailingLambda
import br.com.kotsniff.analyzer.utils.writtenName
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSuperExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgument

/** Describes calls in terms the index can resolve, using only the syntax of the file. */
object CallSites {
    fun of(call: KtCallExpression): CallSite? {
        val name = call.calleeName() ?: return null
        val arguments = call.valueArgumentList?.arguments.orEmpty()
        return CallSite(
            name = name,
            argumentCount = arguments.size,
            argumentNames = arguments.mapNotNull { it.writtenName },
            hasTrailingLambda = call.trailingLambda() != null,
            receiver = call.explicitReceiver()?.let(::receiver) ?: Receiver.None,
            enclosingClasses = enclosingClassPaths(call),
            offset = call.textOffset,
        )
    }

    fun ofInfix(expression: KtBinaryExpression): CallSite? {
        val name = expression.infixFunctionName() ?: return null
        return CallSite(
            name = name,
            argumentCount = 1,
            argumentNames = emptyList(),
            hasTrailingLambda = false,
            receiver = expression.left?.let(::receiver) ?: Receiver.Unknown,
            enclosingClasses = enclosingClassPaths(expression),
            offset = expression.textOffset,
        )
    }

    /**
     * The call made through a callable reference given to another function: `xs.forEach(::check)`. Like
     * a lambda argument, it is assumed to run. A reference used in any other way is `null`.
     */
    fun ofReference(reference: KtCallableReferenceExpression): CallSite? {
        if (reference.parent !is KtValueArgument) return null
        val receiver = reference.receiverExpression?.let(::receiver) ?: Receiver.None
        return CallSite(
            name = reference.callableReference.getReferencedName(),
            argumentCount = null,
            argumentNames = emptyList(),
            hasTrailingLambda = false,
            // `User::verify` is a member or an extension of User, whose instance is given later.
            receiver = if (receiver is Receiver.Named) Receiver.Typed(receiver.name) else receiver,
            enclosingClasses = enclosingClassPaths(reference),
            offset = reference.textOffset,
        )
    }

    /** The function or lambda that a name used as a value may stand for: `FunSpec(body)`, `FunSpec(Bodies.main)`. */
    fun ofValue(reference: KtNameReferenceExpression): CallSite {
        val qualified = (reference.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === reference }
        return CallSite(
            name = reference.getReferencedName(),
            argumentCount = null,
            argumentNames = emptyList(),
            hasTrailingLambda = false,
            receiver = qualified?.receiverExpression?.let(::receiver) ?: Receiver.None,
            enclosingClasses = enclosingClassPaths(reference),
            offset = reference.textOffset,
        )
    }

    /** Path of a class inside its package, or `null` when it or an enclosing class is anonymous. */
    fun classPath(declaration: KtClassOrObject): String? {
        val classes = generateSequence<PsiElement>(declaration) { it.parent }.filterIsInstance<KtClassOrObject>()
        val named = classes.filterNot { it is KtObjectDeclaration && it.isCompanion() }.toList()
        if (named.isEmpty() || named.any { it.name == null }) return null
        return named.reversed().joinToString(".") { it.name.orEmpty() }
    }

    private fun enclosingClassPaths(element: PsiElement): List<String> =
        generateSequence(element.parent) { it.parent }
            .filterIsInstance<KtClassOrObject>()
            .mapNotNull(::classPath)
            .distinct()
            .toList()

    /** What the file tells about the object denoted by [expression]. */
    fun receiver(expression: KtExpression): Receiver =
        when (expression) {
            is KtThisExpression, is KtSuperExpression -> Receiver.Self
            is KtNameReferenceExpression -> variableOrName(expression)
            is KtCallExpression -> constructedType(expression)?.let { Receiver.Typed(it) } ?: Receiver.Unknown
            else -> qualifiedName(expression)
        }

    private fun variableOrName(reference: KtNameReferenceExpression): Receiver {
        val name = reference.getReferencedName()
        val declaration = findDeclaration(name, reference)
        return when {
            declaration != null -> evidentType(declaration)?.let { Receiver.Typed(it) } ?: Receiver.Unknown
            name.isTypeName() -> Receiver.Named(name)
            else -> Receiver.Unknown
        }
    }

    /** `a.b.call()` names a class only if it looks like one; `user.address.call()` does not. */
    private fun qualifiedName(expression: KtExpression): Receiver {
        val name = expression.dottedName()
        return if (name != null && name.substringAfterLast('.').isTypeName()) Receiver.Named(name) else Receiver.Unknown
    }

    /** The nearest declaration of a variable called [name] that is in scope at [from]. */
    fun findDeclaration(
        name: String,
        from: PsiElement,
    ): KtCallableDeclaration? =
        generateSequence(from.parent) { scope -> if (scope is KtFile) null else scope.parent }
            .firstNotNullOfOrNull { scope -> declarationIn(scope, name, from) }

    private fun declarationIn(
        scope: PsiElement,
        name: String,
        from: PsiElement,
    ): KtCallableDeclaration? =
        when (scope) {
            is KtBlockExpression -> {
                scope.statements.filterIsInstance<KtProperty>().lastOrNull { it.name == name && it.textRange.endOffset <= from.textOffset }
            }

            is KtFunctionLiteral -> {
                scope.valueParameters.firstOrNull { it.name == name }
            }

            is KtNamedFunction -> {
                scope.valueParameters.firstOrNull { it.name == name }
            }

            is KtForExpression -> {
                scope.loopParameter?.takeIf { it.name == name }
            }

            is KtClassOrObject -> {
                scope.declarations.filterIsInstance<KtProperty>().firstOrNull { it.name == name }
                    ?: scope.primaryConstructorParameters.firstOrNull { it.name == name }
            }

            is KtFile -> {
                scope.declarations.filterIsInstance<KtProperty>().firstOrNull { it.name == name }
            }

            else -> {
                null
            }
        }

    /** Type of a variable when it is written down: an explicit type or a constructor call. */
    private fun evidentType(declaration: KtCallableDeclaration): String? =
        declaration.typeReference?.simpleName()
            ?: ((declaration as? KtProperty)?.initializer as? KtCallExpression)?.let(::constructedType)

    /** `Type` for `Type(...)`: by convention only constructors (and their look-alikes) are capitalised. */
    private fun constructedType(call: KtCallExpression): String? = call.calleeName()?.takeIf { it.isTypeName() }

    private fun String.isTypeName(): Boolean = firstOrNull()?.isUpperCase() == true

    /** `Map` for `kotlin.collections.Map<K, V>?`, or `null` for function types and the like. */
    fun KtTypeReference.simpleName(): String? = userType()?.referencedName

    /** `kotlin.collections.Map` for `kotlin.collections.Map<K, V>?`: the name as written, without type arguments. */
    fun KtTypeReference.writtenName(): String? =
        userType()
            ?.let { type ->
                generateSequence(type) { it.qualifier }.mapNotNull { it.referencedName }.toList()
            }?.reversed()
            ?.joinToString(".")

    /** The function type, also when it is nullable: `(FunSpec.() -> Unit)?`. */
    fun KtTypeReference.functionType(): KtFunctionType? {
        var element = typeElement
        while (element is KtNullableType) element = element.innerType
        return element as? KtFunctionType
    }

    /** Whether the type is `String`. Text that may be null cannot name a block. */
    fun KtTypeReference.isText(): Boolean = (typeElement as? KtUserType)?.referencedName == "String"

    private fun KtTypeReference.userType(): KtUserType? {
        var element = typeElement
        while (element is KtNullableType) element = element.innerType
        return element as? KtUserType
    }
}
