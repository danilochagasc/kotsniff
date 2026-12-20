package br.com.kotsniff.analyzer.assertions

import br.com.kotsniff.analyzer.index.AssertionFact
import br.com.kotsniff.analyzer.index.CallSite
import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.index.ImportTable
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.children
import br.com.kotsniff.analyzer.utils.dottedName
import br.com.kotsniff.analyzer.utils.explicitReceiver
import br.com.kotsniff.analyzer.utils.infixFunctionName
import br.com.kotsniff.analyzer.utils.lambdas
import br.com.kotsniff.analyzer.utils.trailingLambda
import br.com.kotsniff.analyzer.utils.withReceiver
import br.com.kotsniff.analyzer.vocabulary.AssertionVocabulary
import br.com.kotsniff.analyzer.vocabulary.KotestDsl
import br.com.kotsniff.analyzer.vocabulary.MockkDsl
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThrowExpression

/**
 * Recognises assertions and mock verifications by the **shape** of the call and the imports of the
 * file, and not only by name:
 *
 * - matchers: `actual shouldBe expected`, `actual.shouldBe(expected)`;
 * - functions of the known libraries, called without a receiver or through an assertion class:
 *   `assertEquals(a, b)`, `Assertions.assertThrows(...)`, `verify { }`. With any other receiver the
 *   same name is a method of the domain (`signature.verify(payload)`, `logger.error(...)`);
 * - fluent chains, taken as a whole: `assertThat(x).isEqualTo(y)`. `assertThat(x)` verifies nothing;
 * - boolean properties: `forAll<Int> { it + 0 == it }`;
 * - an AssertionError thrown by the test itself, which is what `fail()` does.
 *
 * Functions that only run the assertions of their lambda (`assertSoftly`, `withClue`, `checkAll`,
 * inspectors, `eventually`, …) are not assertions: what counts is inside them.
 *
 * @property assertionFunctions Additional functions configured by the user, by simple or qualified name.
 * @property projectMeaning Tells whether the project redefines an assertion-like name
 *   (see [br.com.kotsniff.analyzer.index.ProjectIndex.projectMeaning]).
 */
class AssertionRecognizer(
    private val imports: ImportTable,
    private val assertionFunctions: Set<String> = emptySet(),
    private val projectMeaning: (CallSite) -> Boolean? = { null },
) {
    /**
     * Assertions inside [root], in source order. Each one is the largest expression that forms a
     * single assertion, and nothing is searched inside it, so `x shouldBe y` is never counted twice.
     */
    fun assertionsIn(root: PsiElement): List<KtExpression> = search(root).map { it.expression }

    fun hasAssertion(root: PsiElement): Boolean = search(root).isNotEmpty()

    /** Same as [assertionsIn], in the form stored by the index. */
    fun assertionFacts(root: PsiElement): List<AssertionFact> = search(root).map { AssertionFact(it.call) }

    /**
     * Expressions evaluated by an assertion: what is verified, what it is compared with and the code it
     * runs. `null` when [assertion] is not one. Verifications of mocks only describe calls and evaluate
     * nothing.
     */
    fun operandsOf(assertion: PsiElement): List<KtElement>? {
        if (match(assertion) == null) return null
        if (assertion is KtBinaryExpression) return listOfNotNull(assertion.left, assertion.right)
        if (assertion is KtThrowExpression) return thrownCall(assertion)?.valueArguments.orEmpty().mapNotNull { it.getArgumentExpression() }
        val calls = chainOf(assertion as KtExpression)
        val first = calls.indexOfFirst(::startsFluentAssertion).takeIf { it >= 0 } ?: calls.lastIndex
        if (isMockVerification(calls[first])) return emptyList()
        return listOfNotNull(calls[first].explicitReceiver()) +
            calls.drop(first).flatMap { call -> call.valueArguments.mapNotNull { it.getArgumentExpression() } }
    }

    /**
     * Position of [call] in a fluent assertion, counted from its first call (`assertThat(x)` is 0), or
     * `null` when it is not part of one.
     */
    fun fluentPosition(call: KtCallExpression): Int? {
        var chain: KtExpression = call.withReceiver()
        while (true) {
            val parent = chain.parent as? KtQualifiedExpression ?: break
            if (parent.receiverExpression !== chain) break
            chain = parent
        }
        if (matchFluentChain(chain) == null) return null
        val calls = chainOf(chain)
        return (calls.indexOf(call) - calls.indexOfFirst(::startsFluentAssertion)).takeIf { it >= 0 }
    }

    /** Whether [call] describes the expected calls of a mock, as in `verify { }`. */
    fun isMockVerification(call: KtCallExpression): Boolean = originalName(call) in MockkDsl.BLOCK_VERIFICATIONS && !isBooleanProperty(call)

    /** Whether [element] itself is an assertion. */
    fun isAssertion(element: PsiElement): Boolean = match(element) != null

    /** Whether [element] always fails the test: `fail("…")`, `assertTrue(false)`, `throw AssertionError("…")`. */
    fun isFailure(element: PsiElement?): Boolean {
        if (element is KtThrowExpression) return throwsAssertionError(element)
        val call = if (element is KtQualifiedExpression) element.selectorExpression else element
        return call is KtCallExpression && isCalledAsAssertion(call) &&
            (originalName(call) in AssertionVocabulary.FAILURE_FUNCTIONS || isContradiction(call))
    }

    private fun isContradiction(call: KtCallExpression): Boolean {
        val failing = AssertionVocabulary.FAILING_ARGUMENTS[originalName(call)] ?: return false
        return call.valueArguments.any { it.getArgumentExpression()?.text == failing }
    }

    private fun throwsAssertionError(expression: KtThrowExpression): Boolean {
        val written = thrownCall(expression)?.calleeName() ?: return false
        return when (imports.originalName(written)) {
            AssertionVocabulary.ASSERTION_ERROR -> imports.mayComeFrom(written, AssertionVocabulary.ASSERTION_ERROR_PACKAGES)
            AssertionVocabulary.FAILURE_FACTORY -> imports.isImportedFrom(written, KotestDsl.ROOT_PACKAGES)
            else -> false
        }
    }

    private fun thrownCall(expression: KtThrowExpression): KtCallExpression? = expression.thrownExpression as? KtCallExpression

    /** Whether [element] is `error("…")` of the standard library, which throws IllegalStateException. */
    fun isStandardError(element: PsiElement?): Boolean =
        element is KtCallExpression && originalName(element) == "error" && imports.mayComeFrom("error", setOf("kotlin"))

    /** Whether [call] groups the assertions of its lambda (`assertSoftly`, `assertAll`, inspectors). */
    fun isGroup(call: KtCallExpression): Boolean {
        val name = originalName(call)
        val isGroupName =
            name == AssertionVocabulary.SOFT_ASSERTIONS ||
                name == AssertionVocabulary.GROUPED_ASSERTIONS ||
                AssertionVocabulary.isInspector(name)
        return isGroupName && call.lambdas().isNotEmpty() && match(call.withReceiver()) == null
    }

    /**
     * Expressions whose literals belong to an assertion: every assertion, the whole of an
     * `assertSoftly` that contains one, and the arguments of an inspector (`forExactly(3) { … }`
     * verifies the number 3).
     */
    fun literalScopesIn(root: PsiElement): List<KtElement> {
        val result = mutableListOf<KtElement>()

        fun visit(element: PsiElement) {
            match(element)?.let {
                result.add(it.expression)
                return
            }
            if (element is KtCallExpression && isGroup(element) && hasAssertion(element)) {
                if (originalName(element) == AssertionVocabulary.SOFT_ASSERTIONS) {
                    result.add(element)
                    return
                }
                val lambdas = element.lambdas()
                result.addAll(element.valueArguments.mapNotNull { it.getArgumentExpression() }.filterNot { it in lambdas })
            }
            element.children().forEach(::visit)
        }
        visit(root)
        return result
    }

    private class Match(
        val expression: KtExpression,
        val call: CallSite?,
    )

    private fun search(root: PsiElement): List<Match> {
        val result = mutableListOf<Match>()

        fun visit(element: PsiElement) {
            val match = match(element)
            if (match != null) result.add(match) else element.children().forEach(::visit)
        }
        visit(root)
        return result
    }

    private fun match(element: PsiElement): Match? =
        when (element) {
            is KtBinaryExpression -> {
                matchInfix(element)
            }

            is KtQualifiedExpression -> {
                matchFluentChain(element) ?: (element.selectorExpression as? KtCallExpression)?.let { matchCall(it) }
            }

            is KtCallExpression -> {
                if (element.explicitReceiver() == null) matchFluentChain(element) ?: matchCall(element) else null
            }

            is KtThrowExpression -> {
                if (throwsAssertionError(element)) Match(element, call = null) else null
            }

            else -> {
                null
            }
        }

    private fun matchInfix(expression: KtBinaryExpression): Match? {
        val name = expression.infixFunctionName() ?: return null
        val isMatcher = AssertionVocabulary.isMatcherName(imports.originalName(name))
        return if (isMatcher || isConfigured(name)) confirm(expression, CallSites.ofInfix(expression), name) else null
    }

    private fun matchCall(call: KtCallExpression): Match? {
        val name = call.calleeName() ?: return null
        val isAssertion = isConfigured(name) || isBooleanProperty(call) || isLibraryAssertion(call)
        return if (isAssertion) confirm(call.withReceiver(), CallSites.of(call), name) else null
    }

    /** The name says it is an assertion; a declaration of the project has the last word. */
    private fun confirm(
        expression: KtExpression,
        call: CallSite?,
        name: String,
    ): Match? {
        if (isConfigured(name)) return Match(expression, call = null)
        val meaning = call?.let(projectMeaning)
        return if (meaning == false) null else Match(expression, call)
    }

    private fun isLibraryAssertion(call: KtCallExpression): Boolean {
        val written = call.calleeName() ?: return false
        val name = imports.originalName(written)
        // Inspectors and `assertAll { }` run the assertions of their lambda; they are not matchers.
        if (AssertionVocabulary.isInspector(name) && call.lambdas().isNotEmpty()) return false
        if (name == AssertionVocabulary.GROUPED_ASSERTIONS) {
            return call.lambdas().isEmpty() && call.valueArguments.isNotEmpty() && isCalledAsAssertion(call)
        }
        val receiver = call.explicitReceiver()
        if (receiver != null && !isAssertionOwner(receiver)) return AssertionVocabulary.isMatcherName(name)
        return isFunctionOf(written, AssertionVocabulary.standalonePackages(name)) ||
            (hasBlock(call) && isFunctionOf(written, AssertionVocabulary.blockPackages(name))) ||
            imports.isImportedFrom(written, AssertionVocabulary.importedPackages(name)) ||
            (AssertionVocabulary.isMatcherName(name) && isMatcherOnImplicitReceiver(call, written))
    }

    /** `with(result) { shouldNotBeNull() }`: the matcher must be Kotest's or one that the project declares. */
    private fun isMatcherOnImplicitReceiver(
        call: KtCallExpression,
        written: String,
    ): Boolean =
        imports.isImportedFrom(written, KotestDsl.ROOT_PACKAGES) ||
            CallSites.of(call)?.let(projectMeaning) == true

    private fun isCalledAsAssertion(call: KtCallExpression): Boolean = call.explicitReceiver()?.let(::isAssertionOwner) ?: true

    private fun isAssertionOwner(receiver: KtExpression): Boolean =
        receiver.dottedName()?.let(AssertionVocabulary::isAssertionOwner) == true

    private fun isFunctionOf(
        written: String,
        packages: Set<String>,
    ): Boolean = packages.isNotEmpty() && imports.mayComeFrom(written, packages)

    private fun hasBlock(call: KtCallExpression): Boolean = call.lambdas().isNotEmpty()

    /** `forAll`/`forNone` of the property module, where the boolean returned by the lambda is verified. */
    private fun isBooleanProperty(call: KtCallExpression): Boolean {
        val written = call.calleeName() ?: return false
        val name = imports.originalName(written)
        if (!hasBlock(call)) return false
        if (name in AssertionVocabulary.BOOLEAN_PROPERTIES) return isKotlinTestProperty(written)
        if (name !in AssertionVocabulary.AMBIGUOUS_QUANTIFIERS) return false
        val property = AssertionVocabulary.PROPERTY_PACKAGES
        val inner = AssertionVocabulary.INNER_ASSERTION_PACKAGES
        val isProperty = imports.isImportedFrom(written, property)
        val isInner = imports.isImportedFrom(written, inner)
        return when {
            call.explicitReceiver() != null -> isProperty && !isInner
            isTable(call) -> false
            isProperty -> true
            isInner || imports.originsOf(written).isNotEmpty() -> false
            else -> imports.hasWildcardFrom(property) || !hasInnerWildcard(inner)
        }
    }

    /** The inspectors of KotlinTest that receive the collection (`forAll(xs) { }`) are in its root package. */
    private fun hasInnerWildcard(inner: Set<String>): Boolean =
        imports.hasWildcardFrom(inner) || KotestDsl.KOTLINTEST_PACKAGE in imports.wildcards

    private fun isKotlinTestProperty(written: String): Boolean {
        val packages = AssertionVocabulary.BOOLEAN_PROPERTY_PACKAGES
        return imports.isImportedFrom(written, packages) ||
            (imports.originsOf(written).isEmpty() && imports.hasWildcardFrom(packages) && !imports.hasWildcardFrom(MOCKK))
    }

    private fun isTable(call: KtCallExpression): Boolean = call.valueArguments.any { isTable(it.getArgumentExpression()) }

    /** `table(...)` or `row(...)`, or a variable initialised with one of them. */
    private fun isTable(expression: KtExpression?): Boolean {
        val value =
            if (expression is KtNameReferenceExpression) {
                (CallSites.findDeclaration(expression.getReferencedName(), expression) as? KtProperty)?.initializer
            } else {
                expression
            }
        return (value as? KtCallExpression)?.calleeName() in AssertionVocabulary.TABLE_FUNCTIONS
    }

    /**
     * Matches the outermost expression of a fluent assertion. The chain asserts when a call after the
     * first one does more than configure it, or when the first call already carries the expectation:
     * `assertThat(actual, matcher)` (Hamcrest) and `expectThat(x) { … }` (Strikt).
     */
    private fun matchFluentChain(expression: KtExpression): Match? {
        val calls = chainOf(expression)
        val start = calls.indexOfFirst(::startsFluentAssertion)
        if (start == -1) return null
        val first = calls[start]
        val carriesExpectation =
            first.valueArgumentList
                ?.arguments
                .orEmpty()
                .size > 1 || first.trailingLambda().isExpectationOf(first)
        val verifies = calls.drop(start + 1).any { !AssertionVocabulary.isFluentConfiguration(it.calleeName().orEmpty()) }
        return if (carriesExpectation || verifies) confirm(expression, CallSites.of(first), first.calleeName().orEmpty()) else null
    }

    /** AssertJ's `assertThatCode { }` receives the code to run, not an expectation. */
    private fun PsiElement?.isExpectationOf(first: KtCallExpression): Boolean =
        this != null &&
            first.valueArgumentList
                ?.arguments
                .orEmpty()
                .isNotEmpty()

    private fun startsFluentAssertion(call: KtCallExpression): Boolean {
        val written = call.calleeName() ?: return false
        val name = imports.originalName(written)
        return isFunctionOf(written, AssertionVocabulary.fluentPackages(name)) ||
            AssertionVocabulary.isImportedFluent(name, imports.originsOf(written).firstOrNull())
    }

    /** Calls of `a().b().c()` in the order they are made. */
    private fun chainOf(expression: KtExpression): List<KtCallExpression> {
        val calls = mutableListOf<KtCallExpression>()
        var current: KtExpression? = expression
        while (current is KtQualifiedExpression) {
            (current.selectorExpression as? KtCallExpression)?.let(calls::add)
            current = current.receiverExpression
        }
        (current as? KtCallExpression)?.let(calls::add)
        return calls.reversed()
    }

    private fun isConfigured(name: String): Boolean {
        if (assertionFunctions.isEmpty()) return false
        val origins = imports.originsOf(name)
        return imports.originalName(name) in assertionFunctions ||
            origins.any { it in assertionFunctions } ||
            (origins.isEmpty() && (imports.wildcards + imports.packageName).any { "$it.$name" in assertionFunctions })
    }

    private fun originalName(call: KtCallExpression): String = call.calleeName()?.let(imports::originalName).orEmpty()

    private companion object {
        val MOCKK = setOf(MockkDsl.ROOT_PACKAGE)
    }
}
