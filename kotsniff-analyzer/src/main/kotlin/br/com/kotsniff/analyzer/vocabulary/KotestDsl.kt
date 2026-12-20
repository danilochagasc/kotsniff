package br.com.kotsniff.analyzer.vocabulary

/** Kotest names that do not depend on the specification style. */
object KotestDsl {
    /** The package of KotlinTest, the name of Kotest until version 3.4. */
    const val KOTLINTEST_PACKAGE = "io.kotlintest"

    /** Both names of the library: a project that uses the old one is analysed with the same rules. */
    val ROOT_PACKAGES = setOf("io.kotest", KOTLINTEST_PACKAGE)

    /** Whether [qualifiedName], of a declaration or of a package, belongs to the library. */
    fun isInLibrary(qualifiedName: String): Boolean = ROOT_PACKAGES.any { qualifiedName == it || qualifiedName.startsWith("$it.") }

    /** Function that configures a block: `test("x").config(...) { }` or, until KotlinTest 3.0, `test("x") { }.config(...)`. */
    const val CONFIG_FUNCTION = "config"

    /**
     * Data-driven blocks. `withData` exists since Kotest 5 (`io.kotest.datatest`); the variants named
     * after the block they generate were added in Kotest 6. A block of this kind is a container when
     * its lambda declares other blocks and a test otherwise, exactly as Kotest treats it.
     */
    val DATA_FUNCTIONS =
        setOf("withData", "withTests", "withContexts", "withDescribes", "withIts", "withShoulds", "withExpects") +
            setOf("withFeatures", "withScenarios", "withGivens", "withWhens", "withThens", "withAnds")

    /**
     * Annotations that disable a spec or an `AnnotationSpec` method: Kotest's `@Ignored` (spec) and
     * `AnnotationSpec.Ignore` (method). JUnit 5's `@Disabled` was already accepted by KotSniff 0.2.0.
     */
    val IGNORE_ANNOTATIONS = setOf("Ignored", "Ignore", "Disabled")

    /** Annotations that decide at run time whether a spec runs (`@DisabledIf` exists since Kotest 6). */
    val CONDITIONAL_ANNOTATIONS = setOf("EnabledIf", "DisabledIf")

    const val ENABLED_PARAMETER = "enabled"
    val CONDITIONAL_PARAMETERS = setOf("enabledIf", "enabledOrReasonIf")
    const val VIRTUAL_TIME_PARAMETER = "coroutineTestScope"

    /** Configuration objects that may be passed to `config(...)` or used as the default of a spec. */
    val CONFIG_CLASSES = setOf("TestConfig", "TestCaseConfig", "DefaultTestConfig")

    /** Members of a spec that define the default configuration of its tests (a property and a function). */
    val SPEC_DEFAULT_CONFIG = setOf("defaultTestConfig", "defaultTestCaseConfig")

    /** Name of the last parameter of the functions that declare a test: its body. */
    const val BODY_PARAMETER = "test"

    const val TEST_ANNOTATION = "Test"

    /** Parameter of `AnnotationSpec.Test` that declares the exception the test must throw. */
    const val EXPECTED_EXCEPTION_PARAMETER = "expected"

    /**
     * Whether an unresolved supertype should be treated as a Kotest spec because of its name. Used
     * only when the declaration is not part of the analysed sources. JDK classes such as
     * `javax.crypto.spec.SecretKeySpec` share the suffix and are ruled out by their package.
     */
    fun looksLikeSpec(
        simpleName: String,
        importedFrom: String?,
    ): Boolean = simpleName.endsWith("Spec") && JDK_PACKAGES.none { importedFrom.orEmpty().startsWith(it) }

    private val JDK_PACKAGES = listOf("java.", "javax.")
}
