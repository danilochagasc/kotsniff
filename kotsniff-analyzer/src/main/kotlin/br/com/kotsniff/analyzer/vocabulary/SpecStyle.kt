package br.com.kotsniff.analyzer.vocabulary

/**
 * The ten Kotest specification styles and the names each one uses to declare blocks.
 *
 * The names come from the scope classes in `io.kotest.core.spec.style.scopes` of Kotest 5.9.1 and
 * 6.3.0, and from the styles in `io.kotlintest.specs` of KotlinTest 2.0.7 and 3.0.6 to 3.4.2. Names that
 * exist in only one version are always accepted: code for the others would not compile with them.
 *
 * Knowing the style matters because the same word means different things: `should` declares a
 * test in ShouldSpec, a container in WordSpec and is a matcher everywhere else.
 *
 * @property className Base class of the style.
 * @property factoryName Function that builds a reusable test factory in this style, if any.
 * @property containers Functions that declare a container: `context("name") { }`.
 * @property tests Functions that declare a leaf test: `test("name") { }`.
 * @property infixContainers Operators that declare a container: `"name" - { }`.
 * @property stringInvoke Whether `"name" { }` declares a leaf test.
 * @property stringContainer Whether `"name" { }` declares a container, as in the ShouldSpec of KotlinTest.
 * @property scopes Classes, nested in the style, whose instances receive the blocks of KotlinTest.
 */
enum class SpecStyle(
    val className: String,
    val factoryName: String?,
    val containers: Set<String> = emptySet(),
    val tests: Set<String> = emptySet(),
    val infixContainers: Set<String> = emptySet(),
    val stringInvoke: Boolean = false,
    val stringContainer: Boolean = false,
    val scopes: Set<String> = emptySet(),
) {
    STRING("StringSpec", "stringSpec", stringInvoke = true),
    FUN(
        "FunSpec",
        "funSpec",
        containers = setOf("context", "xcontext", "fcontext"),
        tests = setOf("test", "xtest", "ftest"),
        scopes = setOf("ContextScope"),
    ),
    BEHAVIOR(
        "BehaviorSpec",
        "behaviorSpec",
        containers =
            setOf("context", "Context", "xcontext", "xContext", "fcontext", "fContext") +
                setOf("given", "Given", "xgiven", "xGiven", "fgiven", "fGiven") +
                setOf("when", "When", "xwhen", "xWhen") +
                setOf("and", "And", "xand", "xAnd"),
        tests = setOf("then", "Then", "xthen", "xThen"),
        scopes = setOf("Given", "When", "GivenContext", "GivenAndContext", "WhenContext", "WhenAndContext"),
    ),
    DESCRIBE(
        "DescribeSpec",
        "describeSpec",
        containers = setOf("describe", "xdescribe", "fdescribe", "context", "xcontext", "fcontext", "and"),
        tests = setOf("it", "xit", "fit"),
        scopes = setOf("DescribeScope"),
    ),
    SHOULD(
        "ShouldSpec",
        "shouldSpec",
        containers = setOf("context", "xcontext", "fcontext"),
        tests = setOf("should", "xshould", "fshould"),
        stringContainer = true,
        scopes = setOf("ShouldContext", "ShouldScope"),
    ),
    EXPECT(
        "ExpectSpec",
        "expectSpec",
        containers = setOf("context", "xcontext", "fcontext"),
        tests = setOf("expect", "xexpect", "fexpect"),
        scopes = setOf("ExpectContext", "ExpectScope"),
    ),
    FREE(
        "FreeSpec",
        "freeSpec",
        infixContainers = setOf("-"),
        stringInvoke = true,
        scopes = setOf("FreeSpecContext", "FreeSpecScope"),
    ),
    WORD(
        "WordSpec",
        "wordSpec",
        infixContainers =
            setOf("should", "Should", "xshould", "fshould") +
                setOf("when", "When", "xwhen", "xWhen", "fwhen", "fWhen"),
        stringInvoke = true,
        scopes = setOf("WordContext", "WordScope", "WhenContext"),
    ),
    FEATURE(
        "FeatureSpec",
        "featureSpec",
        containers = setOf("feature", "xfeature", "ffeature", "and"),
        tests = setOf("scenario", "xscenario", "fscenario"),
        scopes = setOf("FeatureScope"),
    ),

    /** Tests are methods annotated with `@Test`; it has no factory function. */
    ANNOTATION("AnnotationSpec", null),
    ;

    companion object {
        private val byClassName = entries.associateBy { it.className }
        private val byFactoryName = entries.filter { it.factoryName != null }.associateBy { it.factoryName }

        fun ofClass(simpleName: String): SpecStyle? = byClassName[simpleName]

        /**
         * The style in which `fun <simpleName>.shared() { … }` declares blocks: its receiver is a
         * specification or one of the scopes of `io.kotest.core.spec.style.scopes` that accept blocks
         * (`FunSpecRootScope`, `BehaviorSpecGivenContainerScope`). The scopes of a running test, such as
         * `StringSpecScope` and `FreeSpecTerminalScope`, do not.
         */
        fun ofReceiver(simpleName: String): SpecStyle? =
            ofClass(simpleName)
                ?: entries.firstOrNull { simpleName.startsWith(it.className) }?.takeIf { DECLARING_SCOPES.any(simpleName::endsWith) }

        /**
         * The style whose base class is [qualifiedName]. Only the package of the library counts: a class of the
         * project that happens to be called `FunSpec` is not a style.
         */
        fun ofLibraryClass(qualifiedName: String): SpecStyle? {
            val name = qualifiedName.substringAfterLast('.')
            return when (qualifiedName.substringBeforeLast('.', "")) {
                KOTEST_STYLES -> ofClass(name)
                KOTLINTEST_STYLES -> ofClass(name.removePrefix("Abstract"))
                else -> null
            }
        }

        private const val KOTEST_STYLES = "io.kotest.core.spec.style"
        private const val KOTLINTEST_STYLES = "io.kotlintest.specs"

        private val DECLARING_SCOPES = listOf("RootScope", "ContainerScope")

        /**
         * The style of a class of `io.kotlintest.specs`: `FunSpec`, its base `AbstractFunSpec` or one of the
         * scopes nested in it, `AbstractFunSpec.ContextScope`.
         */
        fun ofKotlinTest(name: String): SpecStyle? {
            fun styleOf(path: String) = ofClass(path.substringAfterLast('.').removePrefix("Abstract"))
            return styleOf(name) ?: styleOf(name.substringBeforeLast('.', ""))?.takeIf { name.substringAfterLast('.') in it.scopes }
        }

        fun ofFactory(functionName: String): SpecStyle? = byFactoryName[functionName]
    }
}
