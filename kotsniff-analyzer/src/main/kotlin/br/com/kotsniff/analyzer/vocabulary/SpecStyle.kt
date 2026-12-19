package br.com.kotsniff.analyzer.vocabulary

/**
 * The ten Kotest specification styles and the names each one uses to declare blocks.
 *
 * The names come from the scope classes in `io.kotest.core.spec.style.scopes` of Kotest 5.9.1 and
 * 6.3.0. Knowing the style matters because the same word means different things: `should` declares a
 * test in ShouldSpec, a container in WordSpec and is a matcher everywhere else.
 *
 * @property className Base class of the style.
 * @property factoryName Function that builds a reusable test factory in this style, if any.
 * @property containers Functions that declare a container: `context("name") { }`.
 * @property tests Functions that declare a leaf test: `test("name") { }`.
 * @property infixContainers Operators that declare a container: `"name" - { }`.
 * @property stringInvoke Whether `"name" { }` declares a leaf test.
 */
enum class SpecStyle(
    val className: String,
    val factoryName: String?,
    val containers: Set<String> = emptySet(),
    val tests: Set<String> = emptySet(),
    val infixContainers: Set<String> = emptySet(),
    val stringInvoke: Boolean = false,
) {
    STRING("StringSpec", "stringSpec", stringInvoke = true),
    FUN(
        "FunSpec",
        "funSpec",
        containers = setOf("context", "xcontext", "fcontext"),
        tests = setOf("test", "xtest", "ftest"),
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
    ),
    DESCRIBE(
        "DescribeSpec",
        "describeSpec",
        containers = setOf("describe", "xdescribe", "fdescribe", "context", "xcontext", "fcontext"),
        tests = setOf("it", "xit", "fit"),
    ),
    SHOULD(
        "ShouldSpec",
        "shouldSpec",
        containers = setOf("context", "xcontext", "fcontext"),
        tests = setOf("should", "xshould", "fshould"),
    ),
    EXPECT(
        "ExpectSpec",
        "expectSpec",
        containers = setOf("context", "xcontext", "fcontext"),
        tests = setOf("expect", "xexpect", "fexpect"),
    ),
    FREE("FreeSpec", "freeSpec", infixContainers = setOf("-"), stringInvoke = true),
    WORD(
        "WordSpec",
        "wordSpec",
        infixContainers =
            setOf("should", "Should", "xshould", "fshould") +
                setOf("when", "When", "xwhen", "xWhen", "fwhen", "fWhen"),
        stringInvoke = true,
    ),
    FEATURE(
        "FeatureSpec",
        "featureSpec",
        containers = setOf("feature", "xfeature", "ffeature"),
        tests = setOf("scenario", "xscenario", "fscenario"),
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

        private val DECLARING_SCOPES = listOf("RootScope", "ContainerScope")

        fun ofFactory(functionName: String): SpecStyle? = byFactoryName[functionName]
    }
}
