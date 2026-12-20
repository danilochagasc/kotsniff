package br.com.kotsniff.analyzer.index

import br.com.kotsniff.analyzer.assertions.AssertionRecognizer
import br.com.kotsniff.analyzer.index.CallSites.functionType
import br.com.kotsniff.analyzer.index.CallSites.isText
import br.com.kotsniff.analyzer.index.CallSites.simpleName
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.children
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.vocabulary.MockkDsl
import br.com.kotsniff.analyzer.vocabulary.SpecStyle
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCompanionBlock
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExperimentalApi
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** First pass: reduces a syntax tree to the [FileSummary] needed to resolve names between files. */
class FileSummarizer(
    private val assertionFunctions: Set<String> = emptySet(),
) {
    /** @param isTestPath Whether the location of the file marks it as test code. */
    fun summarize(
        file: KtFile,
        path: String,
        isTestPath: Boolean = TestCode.isTestPath(path),
    ): FileSummary {
        val imports = ImportTable.of(file)
        // A file that declares Kotest tests is test code wherever it is stored.
        val isTestCode = isTestPath || declaresTests(file)
        val source = Source(path, imports, isTestCode, AssertionRecognizer(imports, assertionFunctions))
        return FileSummary(
            path = path,
            imports = imports,
            functions =
                file.collectDescendantsOfType<KtNamedFunction>().mapNotNull { source.summarizeFunction(it) } +
                    file.collectDescendantsOfType<KtProperty>().mapNotNull { source.summarizeLambda(it) },
            classes = file.collectDescendantsOfType<KtClassOrObject>().mapNotNull { source.summarizeClass(it) },
            isTestCode = isTestCode,
            properties = file.collectDescendantsOfType<KtCallableDeclaration>().mapNotNull { source.summarizeProperty(it) },
        )
    }

    private fun declaresTests(file: KtFile): Boolean =
        file.collectDescendantsOfType<KtClassOrObject>().any { declaration ->
            declaration.supertypeNames().any { SpecStyle.ofClass(it.substringAfterLast('.')) != null }
        } ||
            file.collectDescendantsOfType<KtCallExpression>().any { SpecStyle.ofFactory(it.calleeName().orEmpty()) != null } ||
            file.collectDescendantsOfType<KtNamedFunction>().any {
                SpecStyle.ofReceiver(it.receiverTypeReference?.simpleName().orEmpty()) != null
            } ||
            file.collectDescendantsOfType<KtCallableDeclaration>().any {
                val receiver = it.typeReference?.functionType()?.receiverTypeReference
                it !is KtParameter && SpecStyle.ofReceiver(receiver?.simpleName().orEmpty()) != null
            }

    private class Source(
        val path: String,
        val imports: ImportTable,
        val isTestCode: Boolean,
        val recognizer: AssertionRecognizer,
    ) {
        fun summarizeClass(declaration: KtClassOrObject): ClassSummary? {
            if (declaration is KtObjectDeclaration && declaration.isCompanion()) return null
            return ClassSummary(
                packageName = imports.packageName,
                path = CallSites.classPath(declaration) ?: return null,
                supertypes = declaration.supertypeNames(),
                isObject = declaration is KtObjectDeclaration,
                isValueHolder = declaration is KtClass && declaration.isValueHolder(),
                filePath = path,
                isTestCode = isTestCode,
            )
        }

        fun summarizeProperty(declaration: KtCallableDeclaration): PropertySummary? {
            val isProperty =
                (declaration is KtProperty && !declaration.isLocal) || (declaration is KtParameter && declaration.hasValOrVar())
            if (!isProperty) return null
            return PropertySummary(
                name = declaration.name ?: return null,
                packageName = imports.packageName,
                owner = declaration.containingClassOrObject?.let { CallSites.classPath(it) ?: return null },
                isText = declaration.isText(),
            )
        }

        private fun KtCallableDeclaration.isText(): Boolean =
            typeReference?.isText() ?: ((this as? KtProperty)?.initializer is KtStringTemplateExpression)

        fun summarizeFunction(function: KtNamedFunction): FunctionSummary? {
            val parameters = function.valueParameters
            return summarize(
                declaration = function,
                body = function.bodyExpression,
                receiverType = function.receiverTypeReference?.simpleName(),
                parameters =
                    Parameters(
                        names = parameters.mapNotNull { it.name },
                        min = parameters.count { !it.hasDefaultValue() && !it.isVarArg },
                        max = parameters.size.takeUnless { parameters.any { it.isVarArg } },
                        lastIsFunction = parameters.lastOrNull()?.typeReference?.functionType() != null,
                    ),
            )
        }

        fun summarizeLambda(property: KtProperty): FunctionSummary? {
            val lambda = property.initializer as? KtLambdaExpression ?: return null
            val declared =
                property.typeReference
                    ?.functionType()
                    ?.parameters
                    ?.size
            val written = lambda.valueParameters.size
            return summarize(
                declaration = property,
                body = lambda.bodyExpression,
                receiverType = null,
                // `{ it shouldBe 1 }` takes one argument or none: without a declared type, both are possible.
                parameters = Parameters(emptyList(), declared ?: written, declared ?: maxOf(written, 1), lastIsFunction = false),
            )
        }

        private fun summarize(
            declaration: KtNamedDeclaration,
            body: KtElement?,
            receiverType: String?,
            parameters: Parameters,
        ): FunctionSummary? {
            val enclosing = enclosingScope(declaration)
            val owner = if (enclosing is KtClassOrObject) CallSites.classPath(enclosing) ?: return null else null
            return FunctionSummary(
                name = declaration.name ?: return null,
                packageName = imports.packageName,
                owner = owner,
                isStatic = enclosing is KtObjectDeclaration || isInCompanionBlock(declaration),
                receiverType = receiverType,
                parameterNames = parameters.names,
                minArguments = parameters.min,
                maxArguments = parameters.max,
                acceptsTrailingLambda = parameters.lastIsFunction,
                filePath = path,
                line = declaration.toCodeLocation(path).line,
                offset = declaration.textOffset,
                visibleIn = (enclosing as? KtBlockExpression)?.textRange?.let { it.startOffset..it.endOffset },
                assertions = body?.let { recognizer.assertionFacts(it) }.orEmpty(),
                calls = body?.let { callsIn(it) }.orEmpty().map { it.second },
                path = AssertionPath.of(body ?: declaration, recognizer),
                isTestCode = isTestCode,
            )
        }

        /** `companion { fun check() { } }`, whose members are called through the class. */
        @OptIn(KtExperimentalApi::class)
        private fun isInCompanionBlock(declaration: KtElement): Boolean = declaration.parent?.parent is KtCompanionBlock

        /** The class or block a declaration belongs to, or `null` at the top level. */
        private fun enclosingScope(declaration: KtElement): PsiElement? =
            generateSequence(declaration.parent) { it.parent }.firstOrNull { it is KtClassOrObject || it is KtBlockExpression }
    }

    private class Parameters(
        val names: List<String>,
        val min: Int,
        val max: Int?,
        val lastIsFunction: Boolean,
    )

    companion object {
        /**
         * Every call made in [body], including the ones made through callable references given to other
         * functions, except the calls that only record a stub (`every { helper() }`).
         */
        fun callsIn(body: KtElement): List<Pair<KtElement, CallSite>> {
            val result = mutableListOf<Pair<KtElement, CallSite>>()

            fun visit(element: PsiElement) {
                if (element is KtCallExpression) {
                    CallSites.of(element)?.let { result.add(element to it) }
                    if (element.calleeName() in MockkDsl.STUBBING_FUNCTIONS) return
                }
                if (element is KtBinaryExpression) CallSites.ofInfix(element)?.let { result.add(element to it) }
                if (element is KtCallableReferenceExpression) CallSites.ofReference(element)?.let { result.add(element to it) }
                element.children().forEach(::visit)
            }
            visit(body)
            return result
        }

        private fun KtClassOrObject.supertypeNames(): List<String> =
            superTypeListEntries.mapNotNull { entry ->
                entry.typeReference
                    ?.text
                    ?.substringBefore('<')
                    ?.filterNot(Char::isWhitespace)
            }

        private fun KtClass.isValueHolder(): Boolean =
            isData() || isEnum() || hasModifier(KtTokens.VALUE_KEYWORD) || hasModifier(KtTokens.INLINE_KEYWORD)
    }
}
