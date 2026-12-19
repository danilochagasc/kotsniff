package br.com.kotsniff.analyzer.visitors

import br.com.kotsniff.analyzer.utils.booleanLiteral
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.writtenName
import br.com.kotsniff.analyzer.vocabulary.KotestDsl
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtValueArgument

/**
 * Reads the settings of a block that matter to the analysis: whether it is enabled and whether
 * `delay` runs on virtual time. Only literal values are conclusive.
 */
internal object BlockConfiguration {
    /** Setting of a `config(...)` call, or of a configuration object such as `TestCaseConfig(...)`. */
    fun enablementOf(config: KtCallExpression): Enablement {
        val arguments = settings(config)
        val disabled = arguments.firstOrNull { (name, value) -> name == KotestDsl.ENABLED_PARAMETER && value.booleanLiteral() == false }
        if (disabled != null) return Enablement.Disabled(disabled.second, "'enabled = false'")
        val conditional =
            arguments.firstOrNull { (name, value) ->
                name in KotestDsl.CONDITIONAL_PARAMETERS || (name == KotestDsl.ENABLED_PARAMETER && value.booleanLiteral() == null)
            }
        return conditional?.let { (name, value) -> Enablement.Conditional(value, "'$name'") } ?: Enablement.Enabled
    }

    fun enablementOf(declaration: KtAnnotated): Enablement {
        val annotations = declaration.annotationEntries
        val ignoring = annotations.firstOrNull { it.shortName?.asString() in KotestDsl.IGNORE_ANNOTATIONS }
        if (ignoring != null) return Enablement.Disabled(ignoring, "@${ignoring.shortName}")
        val conditional = annotations.firstOrNull { it.shortName?.asString() in KotestDsl.CONDITIONAL_ANNOTATIONS }
        return conditional?.let { Enablement.Conditional(it, "@${it.shortName}") } ?: Enablement.Enabled
    }

    /** The annotations of a specification and the default configuration it gives to its tests. */
    fun enablementOf(spec: KtClassOrObject): Enablement {
        val annotated = enablementOf(spec as KtAnnotated)
        if (annotated is Enablement.Disabled) return annotated
        val defaults = defaultConfigs(spec).map(::enablementOf)
        return defaults.firstOrNull { it is Enablement.Disabled }
            ?: annotated.takeIf { it != Enablement.Enabled }
            ?: defaults.firstOrNull { it != Enablement.Enabled }
            ?: Enablement.Enabled
    }

    /** Value of `coroutineTestScope`, or `null` when the block does not set it. */
    fun virtualTimeOf(config: KtCallExpression): Boolean? =
        settings(config).firstOrNull { (name, _) -> name == KotestDsl.VIRTUAL_TIME_PARAMETER }?.second?.booleanLiteral()

    fun virtualTimeOf(spec: KtClassOrObject): Boolean? =
        assignments(spec).firstOrNull { (name, _) -> name == KotestDsl.VIRTUAL_TIME_PARAMETER }?.second?.booleanLiteral()
            ?: defaultConfigs(spec).firstNotNullOfOrNull(::virtualTimeOf)

    /** Named arguments of [config], including those of a configuration object given to it. */
    private fun settings(config: KtCallExpression): List<Pair<String, KtExpression>> =
        config.valueArgumentList?.arguments.orEmpty().flatMapIndexed { position, argument ->
            val value = argument.getArgumentExpression() ?: return@flatMapIndexed emptyList()
            val name = argument.writtenName
            when {
                value is KtCallExpression && value.calleeName() in KotestDsl.CONFIG_CLASSES -> settings(value)

                name != null -> listOf(name to value)

                // `enabled` is the first parameter of every overload that takes settings.
                isPositionalEnabled(position, argument, value) -> listOf(KotestDsl.ENABLED_PARAMETER to value)

                else -> emptyList()
            }
        }

    private fun isPositionalEnabled(
        position: Int,
        argument: KtValueArgument,
        value: KtExpression,
    ): Boolean = position == 0 && argument.writtenName == null && value.booleanLiteral() != null

    private fun defaultConfigs(spec: KtClassOrObject): List<KtCallExpression> =
        assignments(spec)
            .filter { (name, value) -> name in KotestDsl.SPEC_DEFAULT_CONFIG && value is KtCallExpression }
            .map { it.second as KtCallExpression }
            .filter { it.calleeName() in KotestDsl.CONFIG_CLASSES }

    /**
     * Values given to members of the specification: `name = value` in the constructor lambda or in an
     * `init` block, `override val name = value` and `override fun name() = value`.
     */
    private fun assignments(spec: KtClassOrObject): List<Pair<String, KtExpression>> {
        val lambdas =
            spec.superTypeListEntries
                .flatMap { it.children.toList() }
                .flatMap { it.children.toList() }
                .filterIsInstance<KtValueArgument>()
                .mapNotNull { (it.getArgumentExpression() as? KtLambdaExpression)?.bodyExpression }
        val initializers = spec.getAnonymousInitializers().mapNotNull { it.body as? KtBlockExpression }
        val assigned =
            (lambdas + initializers)
                .flatMap { it.statements }
                .filterIsInstance<KtBinaryExpression>()
                .filter { it.operationToken == KtTokens.EQ }
                .mapNotNull { statement ->
                    statement.right?.let {
                        statement.left
                            ?.text
                            .orEmpty()
                            .removePrefix("this.") to it
                    }
                }
        val overridden =
            spec.declarations
                .filterIsInstance<KtCallableDeclaration>()
                .filter { it.hasModifier(KtTokens.OVERRIDE_KEYWORD) }
                .mapNotNull { member -> member.value()?.let { (member as KtNamedDeclaration).name.orEmpty() to it } }
        return assigned + overridden
    }

    private fun KtCallableDeclaration.value(): KtExpression? =
        when (this) {
            is KtProperty -> initializer ?: getter?.returnedValue()
            is KtNamedFunction -> returnedValue()
            else -> null
        }

    private fun KtDeclarationWithBody.returnedValue(): KtExpression? {
        val body = bodyExpression
        return if (body is KtBlockExpression) (body.statements.lastOrNull() as? KtReturnExpression)?.returnedExpression else body
    }
}
