package br.com.kotsniff.analyzer.visitors

import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.index.CallSites.functionType
import br.com.kotsniff.analyzer.index.CallSites.writtenName
import br.com.kotsniff.analyzer.index.FileSummarizer
import br.com.kotsniff.analyzer.index.FileSummary
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.index.SpecResolution
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.explicitReceiver
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.utils.trailingLambda
import br.com.kotsniff.analyzer.utils.unwrapped
import br.com.kotsniff.analyzer.utils.withReceiver
import br.com.kotsniff.analyzer.utils.writtenName
import br.com.kotsniff.analyzer.vocabulary.KotestDsl
import br.com.kotsniff.analyzer.vocabulary.SpecStyle
import br.com.kotsniff.core.models.BlockKind
import br.com.kotsniff.core.models.DisabledBy
import br.com.kotsniff.core.models.TestBlockInfo
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * A PSI tree visitor that identifies Kotest blocks across the ten specification styles.
 *
 * A block is looked for only inside a Kotest specification (a class that extends one of the Kotest
 * styles, directly or through project classes found in the index), inside a test factory
 * (`funSpec { }`), inside an extension function of a specification (`fun FunSpec.shared() { }`) or
 * inside a lambda whose declared type has a specification as receiver (`val body: FunSpec.() -> Unit = { }`).
 * The style decides which names declare a block; see [SpecStyle].
 *
 * Supported forms, in all styles that have them:
 * - `test("name") { }`, `"name" { }`, `"name" - { }`, `"name" should { }`;
 * - the same with a configuration: `test("name").config(...) { }`, `"name".config(...) - { }` and, for
 *   KotlinTest, `test("name") { }.config(...)`;
 * - data-driven blocks: `withData(...) { }`, a container if it declares blocks and a test otherwise;
 * - a body inside the parentheses, in a variable or in a function of the file: `test("name", body)`;
 * - names that are not literals, when they are certainly text: `("a" + b) { }`, `case.name { }` (see [TextEvidence]);
 * - methods annotated with `@Test`, in AnnotationSpec.
 *
 * When the style is unknown (the base class is not in the analysed sources), every style's names are
 * accepted, but only if the declaration has a name given as text.
 *
 * A leaf test cannot declare other tests in Kotest, so nothing is extracted from inside one. This is
 * what keeps `expect(value) { }` of kotlin.test apart from ExpectSpec's `expect("name") { }`.
 *
 * @param index Index of the project; by default, an index with only the visited file.
 */
class KotestBlockExtractor(
    private val index: ProjectIndex? = null,
    private val summary: FileSummary? = null,
) : KtTreeVisitorVoid() {
    private val blocks = mutableListOf<KotestBlock>()
    private val specs = mutableListOf<KotestBlock>()
    private val usedIds = mutableSetOf<String>()

    /** Containers and tests, in source order (a container comes before its content). */
    val foundTests: List<KotestBlock> get() = blocks.toList()

    /** Specification classes that were found, whether or not they declare tests. */
    val foundSpecs: List<KotestBlock> get() = specs.toList()

    /** Specifications that can run and in which no test was recognised. */
    val specsWithoutTests: List<KotestBlock>
        get() {
            val withTests = blocks.filter { it.info.kind == BlockKind.TEST }.map { it.info.spec }.toSet()
            return specs.filter { it.info.spec !in withTests && (it.body as KtClassOrObject).canRun() }
        }

    private fun KtClassOrObject.canRun(): Boolean =
        NOT_INSTANTIABLE.none(::hasModifier) && (this as? KtClass)?.let { it.isInterface() || it.isEnum() } != true

    private lateinit var file: FileSummary
    private lateinit var project: ProjectIndex
    private lateinit var text: TextEvidence
    private var context: Context? = null

    /** The specification or factory being visited and the containers opened so far. */
    private data class Context(
        val spec: String,
        val style: SpecStyle?,
        val specDisabled: Boolean = false,
        val containers: List<KotestBlock> = emptyList(),
        val hasVirtualTime: Boolean = false,
    )

    override fun visitKtFile(file: KtFile) {
        this.file = summary ?: FileSummarizer().summarize(file, file.name)
        project = index ?: ProjectIndex(listOf(this.file))
        text = TextEvidence(project, this.file)
        super.visitKtFile(file)
    }

    override fun visitClassOrObject(classOrObject: KtClassOrObject) {
        val path = CallSites.classPath(classOrObject)
        val type = path?.let { project.findClass(it, file) }
        val resolution = type?.let(project::specOf)
        // Calls inside a class that is not a specification (even if nested in one) are not tests.
        val specContext =
            if (type != null && resolution != null) {
                val enablement = BlockConfiguration.enablementOf(classOrObject)
                Context(
                    spec = type.qualifiedName,
                    style = (resolution as? SpecResolution.Known)?.style,
                    specDisabled = enablement is Enablement.Disabled,
                    hasVirtualTime = BlockConfiguration.virtualTimeOf(classOrObject) == true,
                    // The companion has the path of its class, which was already found.
                ).also { if (!classOrObject.isCompanion()) specs.add(specBlock(classOrObject, it, enablement)) }
            } else {
                null
            }
        within(specContext) { super.visitClassOrObject(classOrObject) }
    }

    override fun visitNamedFunction(function: KtNamedFunction) {
        val shared = if (context == null) extensionContext(function) else null
        if (shared != null) {
            within(shared) { super.visitNamedFunction(function) }
            return
        }
        val current = context
        val body = function.bodyExpression
        val isTest =
            current != null &&
                (current.style == null || current.style == SpecStyle.ANNOTATION) &&
                function.annotationEntries.any { it.shortName?.asString() == KotestDsl.TEST_ANNOTATION }
        if (isTest && body != null) {
            val name = function.name.orEmpty()
            val enablement = BlockConfiguration.enablementOf(function as KtAnnotated)
            declare(Declaration(name, body, function, Form.TEST, enablement)) { super.visitNamedFunction(function) }
        } else {
            super.visitNamedFunction(function)
        }
    }

    override fun visitLambdaExpression(lambdaExpression: KtLambdaExpression) {
        within(bodyContext(lambdaExpression) ?: context) { super.visitLambdaExpression(lambdaExpression) }
    }

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        val declaration = context?.let { infixDeclaration(expression, it) }
        visit(declaration) { super.visitBinaryExpression(expression) }
    }

    override fun visitQualifiedExpression(expression: KtQualifiedExpression) {
        val declaration = context?.let { configuredDeclaration(expression, it) }
        visit(declaration) { super.visitQualifiedExpression(expression) }
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        val factory = factoryStyle(expression)
        if (factory != null) {
            within(Context(factoryName(expression), factory)) { super.visitCallExpression(expression) }
            return
        }
        val declaration = context?.let { callDeclaration(expression, it) }
        visit(declaration) { super.visitCallExpression(expression) }
    }

    // ------------------------------------------------------------- recognition

    /** The context of `fun FunSpec.shared() { }`, whose blocks belong to every specification that calls it. */
    private fun extensionContext(function: KtNamedFunction): Context? {
        val receiver = function.receiverTypeReference?.writtenName() ?: return null
        val resolution = project.specOfReceiver(receiver, file) ?: return null
        // An anonymous function has the name of the property it is kept in.
        val ownName = function.name ?: generateSequence(function.parent) { it.parent }.firstNotNullOfOrNull { (it as? KtProperty)?.name }
        val name = listOf(file.imports.packageName, ownName.orEmpty()).filter { it.isNotEmpty() }.joinToString(".")
        return Context(spec = name, style = (resolution as? SpecResolution.Known)?.style)
    }

    /**
     * The context of a lambda declared as the body of a specification: `val body: FunSpec.() -> Unit = { }` or
     * `fun body(): FunSpec.() -> Unit = { }`. Inside a specification, it belongs to it and may only change the style.
     */
    private fun bodyContext(lambda: KtLambdaExpression): Context? {
        val declaration = DeclaredLambda.declarationOf(lambda) ?: return null
        val receiver =
            declaration.typeReference
                ?.functionType()
                ?.receiverTypeReference
                ?.writtenName() ?: return null
        val style = (project.specOfReceiver(receiver, file) ?: return null).let { (it as? SpecResolution.Known)?.style }
        return context?.copy(style = style) ?: Context(spec = qualifiedName(declaration), style = style)
    }

    /** Name of a declaration with its package and the class it is in, as the index writes it. */
    private fun qualifiedName(declaration: KtCallableDeclaration): String {
        val owner = declaration.containingClassOrObject?.let(CallSites::classPath)
        return listOf(file.imports.packageName, owner.orEmpty(), declaration.name.orEmpty()).filter { it.isNotEmpty() }.joinToString(".")
    }

    private enum class Form {
        TEST,
        CONTAINER,

        /** A container if it declares blocks and a test otherwise. */
        DATA,
    }

    private class Declaration(
        val name: String,
        val body: KtElement,
        val expression: KtElement,
        val form: Form,
        val enablement: Enablement,
        val hasVirtualTime: Boolean? = null,
        val source: BodySource = BodySource.IN_PLACE,
    )

    private enum class BodySource {
        /** The lambda written in the declaration. */
        IN_PLACE,

        /** A lambda or function in another place of the file. */
        ELSEWHERE,

        /** An expression that the analysis does not follow. */
        UNAVAILABLE,
    }

    /** `"name" - { }`, `"name" should { }` and `"name".config(...) - { }`. */
    private fun infixDeclaration(
        expression: KtBinaryExpression,
        context: Context,
    ): Declaration? {
        val operator = expression.operationReference.getReferencedName()
        val styles = context.style?.let(::listOf) ?: SpecStyle.entries
        if (styles.none { operator in it.infixContainers }) return null
        val body = expression.right?.unwrapped() as? KtLambdaExpression ?: return null
        val left = expression.left ?: return null
        val config = (left as? KtQualifiedExpression)?.let(::configCall)
        val name = containerName(if (config != null) left.receiverExpression else left, context) ?: return null
        return Declaration(
            name = name,
            body = body,
            expression = expression,
            form = Form.CONTAINER,
            enablement = enablementOf(name, operator, config),
            hasVirtualTime = config?.let(BlockConfiguration::virtualTimeOf),
        )
    }

    /**
     * Name of a container declared with an operator. In FreeSpec, subtracting a lambda has no other meaning;
     * in WordSpec, `x should { }` may be an assertion, so the name must be text.
     */
    private fun containerName(
        name: KtExpression,
        context: Context,
    ): String? =
        when {
            name is KtStringTemplateExpression -> name.content()
            context.style == SpecStyle.FREE -> name.text
            context.style == null && !name.hasLiteral() -> null
            else -> name.text.takeIf { text.isText(name) }
        }

    private fun KtExpression.hasLiteral(): Boolean = collectDescendantsOfType<KtStringTemplateExpression>().isNotEmpty()

    /** `test("name").config(...) { }`, `"name".config(...) { }` and `test("name") { }.config(...)`. */
    private fun configuredDeclaration(
        expression: KtQualifiedExpression,
        context: Context,
    ): Declaration? {
        val config = configCall(expression) ?: return null
        val body = config.trailingLambda() ?: return configuredAfterBody(expression, config, context)
        val (name, form, function) =
            when (val target = expression.receiverExpression) {
                is KtStringTemplateExpression -> {
                    if (context.acceptsStringInvoke()) {
                        Triple(
                            target.content(),
                            Form.TEST,
                            null,
                        )
                    } else {
                        return null
                    }
                }

                is KtCallExpression -> {
                    named(target, context) ?: return null
                }

                else -> {
                    if (context.style?.stringInvoke != true || !text.isText(target)) return null
                    Triple(target.text, Form.TEST, null)
                }
            }
        return Declaration(
            name = name,
            body = body,
            expression = expression,
            form = form,
            enablement = enablementOf(name, function, config),
            hasVirtualTime = BlockConfiguration.virtualTimeOf(config),
        )
    }

    private fun configuredAfterBody(
        expression: KtQualifiedExpression,
        config: KtCallExpression,
        context: Context,
    ): Declaration? {
        val declared = (expression.receiverExpression as? KtCallExpression)?.let { callDeclaration(it, context) } ?: return null
        if (declared.form != Form.TEST) return null
        val isDisabledByName = declared.enablement is Enablement.Disabled
        return Declaration(
            name = declared.name,
            body = declared.body,
            expression = expression,
            form = Form.TEST,
            enablement = if (isDisabledByName) declared.enablement else BlockConfiguration.enablementOf(config),
            hasVirtualTime = BlockConfiguration.virtualTimeOf(config),
            source = declared.source,
        )
    }

    /** `"name" { }`, `test("name") { }`, `test("name", body)` and `withData(...) { }`. */
    private fun callDeclaration(
        call: KtCallExpression,
        context: Context,
    ): Declaration? {
        textInvocation(call, context)?.let { return it }
        val (name, form, function) = named(call, context) ?: return null
        val (body, source) = bodyOf(call) ?: return null
        // Without the style, only a lambda tells a declaration from any other call.
        if (context.style == null && source != BodySource.IN_PLACE) return null
        return Declaration(name, body, call, form, enablementOf(name, function, config = null), source = source)
    }

    /** `"name" { }`, `("a" + b) { }`, `name { }` and `case.name { }`: the invocation of a text. */
    private fun textInvocation(
        call: KtCallExpression,
        context: Context,
    ): Declaration? {
        val body = call.trailingLambda() ?: return null
        if (call.valueArgumentList != null) return null
        val form =
            when {
                context.acceptsStringInvoke() -> Form.TEST
                context.style?.stringContainer == true -> Form.CONTAINER
                else -> return null
            }
        val (name, expression) = invokedText(call, context) ?: return null
        return Declaration(name, body, expression, form, enablementOf(name, function = null, config = null))
    }

    /** The text that [call] invokes, as a name, and the whole expression. */
    private fun invokedText(
        call: KtCallExpression,
        context: Context,
    ): Pair<String, KtExpression>? {
        val callee = call.calleeExpression ?: return null
        val receiver = call.explicitReceiver()
        return when {
            callee is KtStringTemplateExpression -> callee.content() to call
            context.style == null && !callee.hasLiteral() -> null
            callee is KtNameReferenceExpression && project.declaresFunction(callee.getReferencedName()) -> null
            receiver == null -> (callee.unwrapped().nameOrText() to call).takeIf { text.isText(callee) }
            callee !is KtNameReferenceExpression || !text.isTextProperty(receiver, callee.getReferencedName()) -> null
            else -> "${receiver.text}.${callee.text}" to call.withReceiver()
        }
    }

    private fun KtExpression.nameOrText(): String = (this as? KtStringTemplateExpression)?.content() ?: text

    /** The body that [call] gives to the block: the trailing lambda or the last argument. */
    private fun bodyOf(call: KtCallExpression): Pair<KtElement, BodySource>? {
        call.trailingLambda()?.let { return it to BodySource.IN_PLACE }
        val arguments = call.valueArgumentList?.arguments.orEmpty()
        // With a single argument, the body comes later: `test("name").config(...) { }`.
        if (arguments.size < 2) return null
        val argument = arguments.firstOrNull { it.writtenName == KotestDsl.BODY_PARAMETER } ?: arguments.last()
        val value = argument.getArgumentExpression()?.unwrapped() ?: return null
        functionBody(value)?.let { return it to BodySource.IN_PLACE }
        val mayBeFunction =
            value is KtNameReferenceExpression || value is KtCallableReferenceExpression ||
                value is KtCallExpression || value is KtQualifiedExpression
        if (!mayBeFunction || argument.isSpread) return null
        if (CallSites.of(call)?.let { project.isDeclaredByProject(it, file) } != false) return null
        return declaredBody(value)?.let { it to BodySource.ELSEWHERE } ?: (value to BodySource.UNAVAILABLE)
    }

    /** A lambda, or the body of an anonymous function. */
    private fun functionBody(value: KtExpression?): KtElement? =
        when (value) {
            is KtLambdaExpression -> value
            is KtNamedFunction -> value.bodyExpression
            else -> null
        }

    /** The body kept in a variable of the file that never changes, or in the only function of the file with that name. */
    private fun declaredBody(value: KtExpression): KtElement? =
        when (value) {
            is KtNameReferenceExpression -> {
                val variable = CallSites.findDeclaration(value.getReferencedName(), value) as? KtProperty
                functionBody(variable?.takeUnless { it.isVar }?.initializer?.unwrapped())
            }

            is KtCallableReferenceExpression -> {
                val name = value.callableReference.getReferencedName()
                val functions = value.containingFile.collectDescendantsOfType<KtNamedFunction> { it.name == name }
                functions.singleOrNull()?.takeIf { value.receiverExpression == null }?.bodyExpression
            }

            else -> {
                null
            }
        }

    /** Whether code outside the block declares other blocks when it runs as the body of one in [context]. */
    private fun declaresBlocks(
        code: KtElement,
        context: Context,
    ): Boolean =
        code.collectDescendantsOfType<KtExpression>().any { expression ->
            when (expression) {
                is KtBinaryExpression -> infixDeclaration(expression, context) != null
                is KtQualifiedExpression -> configuredDeclaration(expression, context) != null
                is KtCallExpression -> callDeclaration(expression, context) != null
                else -> false
            }
        }

    /** Name, form and function of a call that declares a block in the current style. */
    private fun named(
        call: KtCallExpression,
        context: Context,
    ): Triple<String, Form, String?>? {
        val receiver = call.explicitReceiver()
        if (receiver != null && receiver !is KtThisExpression) return null
        val function = call.calleeName() ?: return null
        if (function in KotestDsl.DATA_FUNCTIONS) return if (isKotest(call, function)) Triple(function, Form.DATA, function) else null
        val styles = context.style?.let(::listOf) ?: SpecStyle.entries
        val form =
            when {
                styles.any { function in it.tests } -> Form.TEST
                styles.any { function in it.containers } -> Form.CONTAINER
                else -> return null
            }
        val argument =
            call.valueArgumentList
                ?.arguments
                ?.firstOrNull()
                ?.getArgumentExpression() ?: return null
        // Without the style, only a name given as text tells a declaration from any other call.
        if (context.style == null && argument.collectDescendantsOfType<KtStringTemplateExpression>().isEmpty()) return null
        return Triple((argument as? KtStringTemplateExpression)?.content() ?: argument.text, form, function)
    }

    private fun Context.acceptsStringInvoke(): Boolean = style?.stringInvoke ?: true

    private fun configCall(expression: KtQualifiedExpression): KtCallExpression? =
        (expression.selectorExpression as? KtCallExpression)?.takeIf { it.calleeName() == KotestDsl.CONFIG_FUNCTION }

    /** Whether [function] can be Kotest's: not imported from elsewhere nor declared by the project. */
    private fun isKotest(
        call: KtCallExpression,
        function: String,
    ): Boolean =
        file.imports.mayComeFrom(function, KotestDsl.ROOT_PACKAGES) &&
            CallSites.of(call)?.let { project.isDeclaredByProject(it, file) } == false

    private fun factoryStyle(call: KtCallExpression): SpecStyle? {
        val function = call.calleeName() ?: return null
        val style = SpecStyle.ofFactory(function) ?: return null
        return style.takeIf { call.trailingLambda() != null && call.explicitReceiver() == null && isKotest(call, function) }
    }

    /** Qualified name of the function, property or class that holds the factory. */
    private fun factoryName(call: KtCallExpression): String {
        val holder =
            generateSequence(call.parent) { it.parent }
                .filterIsInstance<KtNamedDeclaration>()
                // A lambda is also a declaration, named `<anonymous>`.
                .filter { it.name != null && it !is KtFunctionLiteral }
                .map { if (it is KtClassOrObject) CallSites.classPath(it) ?: it.name else it.name }
                .firstOrNull()
        return listOfNotNull(file.imports.packageName.ifEmpty { null }, holder ?: call.calleeName()).joinToString(".")
    }

    private fun enablementOf(
        name: String,
        function: String?,
        config: KtCallExpression?,
    ): Enablement {
        val disabledPrefix = function.orEmpty().startsWith("x")
        return when {
            name.startsWith("!") -> Enablement.Disabled(null, "the '!' prefix")
            disabledPrefix -> Enablement.Disabled(null, "'$function'")
            config != null -> BlockConfiguration.enablementOf(config)
            else -> Enablement.Enabled
        }
    }

    // ---------------------------------------------------------------- traversal

    private fun visit(
        declaration: Declaration?,
        visitChildren: () -> Unit,
    ) {
        if (declaration == null) visitChildren() else declare(declaration, visitChildren)
    }

    private fun within(
        newContext: Context?,
        block: () -> Unit,
    ) {
        val previous = context
        context = newContext
        block()
        context = previous
    }

    private fun declare(
        declaration: Declaration,
        visitChildren: () -> Unit,
    ) {
        val current = checkNotNull(context)
        val hasVirtualTime = declaration.hasVirtualTime ?: current.containers.lastOrNull()?.hasVirtualTime ?: current.hasVirtualTime
        val position = blocks.size
        val block =
            KotestBlock(
                name = declaration.name,
                body = declaration.body,
                originalExpression = declaration.expression,
                isTerminal = declaration.form != Form.CONTAINER,
                info = describe(declaration, current),
                enablement = declaration.enablement,
                hasVirtualTime = hasVirtualTime,
                isBodyAvailable = declaration.source != BodySource.UNAVAILABLE,
            )
        blocks.add(block)
        if (declaration.form == Form.TEST) {
            within(null, visitChildren)
            return
        }
        within(current.copy(containers = current.containers + block), visitChildren)
        if (declaration.form != Form.DATA) return
        val isDeclaredElsewhere = declaration.source == BodySource.ELSEWHERE && declaresBlocks(declaration.body, current)
        if (blocks.size > position + 1 || isDeclaredElsewhere) {
            blocks[position] = block.copy(isTerminal = false, info = block.info.copy(kind = BlockKind.CONTAINER))
        }
    }

    private fun describe(
        declaration: Declaration,
        context: Context,
    ): TestBlockInfo {
        val containers = context.containers.map { it.name }
        val location = declaration.expression.toCodeLocation(file.path)
        val disabledBy =
            when {
                declaration.enablement is Enablement.Disabled -> DisabledBy.SELF
                context.containers.any { it.info.disabledBy == DisabledBy.SELF } -> DisabledBy.CONTAINER
                context.specDisabled -> DisabledBy.SPEC
                else -> null
            }
        return TestBlockInfo(
            id = uniqueId("${file.path}::${context.spec}::${(containers + declaration.name).joinToString(" > ")}"),
            name = declaration.name,
            kind = if (declaration.form == Form.CONTAINER) BlockKind.CONTAINER else BlockKind.TEST,
            containers = containers,
            spec = context.spec,
            style = context.style?.className,
            filePath = file.path,
            line = startLine(declaration.expression),
            endLine = location.endLine,
            disabledBy = disabledBy,
        )
    }

    private fun specBlock(
        declaration: KtClassOrObject,
        context: Context,
        enablement: Enablement,
    ): KotestBlock =
        KotestBlock(
            name = declaration.name.orEmpty(),
            body = declaration,
            originalExpression = declaration,
            isTerminal = false,
            info =
                TestBlockInfo(
                    id = uniqueId("${file.path}::${context.spec}"),
                    name = declaration.name.orEmpty(),
                    kind = BlockKind.SPEC,
                    spec = context.spec,
                    style = context.style?.className,
                    filePath = file.path,
                    line = startLine(declaration),
                    endLine = declaration.toCodeLocation(file.path).endLine,
                    disabledBy = DisabledBy.SELF.takeIf { enablement is Enablement.Disabled },
                ),
            enablement = enablement,
            hasVirtualTime = context.hasVirtualTime,
        )

    /** First line of the element, with its annotations and modifiers but not its documentation. */
    private fun startLine(element: KtElement): Int {
        val start = (element as? KtDeclaration)?.modifierList?.textRange?.startOffset ?: element.textOffset
        return minOf(start, element.textOffset).let { offset ->
            element.containingFile.text
                .substring(0, offset)
                .count { it == '\n' } + 1
        }
    }

    private fun uniqueId(base: String): String =
        (generateSequence(1) { it + 1 })
            .map { if (it == 1) base else "$base#$it" }
            .first(usedIds::add)

    private fun KtStringTemplateExpression.content(): String = entries.joinToString("") { it.text }

    private fun KtClassOrObject.isCompanion(): Boolean = this is KtObjectDeclaration && isCompanion()

    private companion object {
        val NOT_INSTANTIABLE = listOf(KtTokens.ABSTRACT_KEYWORD, KtTokens.SEALED_KEYWORD)
    }
}
