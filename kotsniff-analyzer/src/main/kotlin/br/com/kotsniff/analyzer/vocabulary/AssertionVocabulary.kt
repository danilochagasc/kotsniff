package br.com.kotsniff.analyzer.vocabulary

/**
 * Names of assertion functions, with the packages that declare them.
 *
 * Every entry was confirmed in the sources of the library (see the README for versions). The package
 * is compared with the import, when there is one: `import com.acme.verify` is not MockK's `verify`.
 */
object AssertionVocabulary {
    private const val KOTLIN_TEST = "kotlin.test"
    private const val KOTEST_ASSERTIONS = "io.kotest.assertions"
    private const val KOTEST_DATA = "io.kotest.data"
    private const val KOTEST_INSPECTORS = "io.kotest.inspectors"
    private const val KOTEST_PROPERTY = "io.kotest.property"
    private const val KOTLINTEST = KotestDsl.KOTLINTEST_PACKAGE
    private const val KOTLINTEST_PROPERTIES = "io.kotlintest.properties"
    private const val JUNIT5 = "org.junit.jupiter.api"
    private const val JUNIT4 = "org.junit"
    private const val ASSERTJ = "org.assertj.core.api"
    private const val MOCKITO = "org.mockito"
    private const val STRIKT = "strikt.api"

    /** Every Kotest matcher is named `should`, or `should` followed by a capitalised word. */
    private val MATCHER_NAME = Regex("should(\\P{Ll}.*)?")

    fun isMatcherName(name: String): Boolean = MATCHER_NAME.matches(name)

    /** Kotest functions that start with `should` but are called without a receiver. */
    private val KOTEST_SHOULD_FUNCTIONS =
        setOf("shouldThrow", "shouldThrowAny", "shouldThrowExactly", "shouldThrowMessage", "shouldThrowSoftly") +
            setOf("shouldThrowUnit", "shouldThrowAnyUnit", "shouldThrowExactlyUnit") +
            setOf("shouldThrowWithMessage", "shouldThrowUnitWithMessage") +
            setOf("shouldNotThrow", "shouldNotThrowAny", "shouldNotThrowExactly", "shouldNotThrowMessage") +
            setOf("shouldNotThrowUnit", "shouldNotThrowAnyUnit", "shouldNotThrowExactlyUnit") +
            setOf("shouldFail", "shouldFailWithMessage", "shouldTimeout", "shouldCompleteWithin", "shouldCompleteBetween")

    private val KOTLIN_TEST_FUNCTIONS =
        setOf("assertContains", "assertContentEquals", "assertEquals", "assertFails", "assertFailsWith", "assertFalse") +
            setOf("assertIs", "assertIsNot", "assertNotEquals", "assertNotNull", "assertNotSame", "assertNull", "assertSame") +
            setOf("assertTrue", "fail")

    private val JUNIT5_FUNCTIONS =
        setOf("assertArrayEquals", "assertDoesNotThrow", "assertEquals", "assertFalse", "assertInstanceOf") +
            setOf("assertIterableEquals", "assertLinesMatch", "assertNotEquals", "assertNotNull", "assertNotSame") +
            setOf("assertNull", "assertSame", "assertThrows", "assertThrowsExactly", "assertTimeout") +
            setOf("assertTimeoutPreemptively", "assertTrue", "fail")

    private val ASSERTJ_FUNCTIONS = setOf("assertThatThrownBy", "failBecauseExceptionWasNotThrown", "fail")

    /** Functions that assert by themselves when called without a receiver, with their packages. */
    private val STANDALONE: Map<String, Set<String>> =
        buildMap<String, MutableSet<String>> {
            fun add(
                names: Set<String>,
                vararg packages: String,
            ) = names.forEach { getOrPut(it) { mutableSetOf() }.addAll(packages) }
            add(setOf("assert"), "kotlin")
            add(KOTEST_SHOULD_FUNCTIONS, *KotestDsl.ROOT_PACKAGES.toTypedArray())
            add(setOf("fail"), KOTEST_ASSERTIONS, KOTLINTEST)
            add(KOTLIN_TEST_FUNCTIONS, KOTLIN_TEST)
            add(JUNIT5_FUNCTIONS, JUNIT5, JUNIT4)
            add(ASSERTJ_FUNCTIONS, ASSERTJ)
            add(MockkDsl.MOCK_VERIFICATIONS, MockkDsl.ROOT_PACKAGE)
        }

    /** Packages that declare [name] as a stand-alone assertion; empty when it is not one. */
    fun standalonePackages(name: String): Set<String> = STANDALONE[name].orEmpty()

    /** Assertions that need a lambda: without it, the name belongs to something else. */
    private val WITH_BLOCK: Map<String, Set<String>> =
        mapOf("expect" to setOf(KOTLIN_TEST)) + MockkDsl.BLOCK_VERIFICATIONS.associateWith { setOf(MockkDsl.ROOT_PACKAGE) }

    fun blockPackages(name: String): Set<String> = WITH_BLOCK[name].orEmpty()

    /**
     * Names too common to be recognised without an explicit import. `until` fails unless its boolean
     * condition becomes true; Mockito's `verify(mock).call()` verifies an interaction.
     */
    private val ONLY_WHEN_IMPORTED: Map<String, Set<String>> =
        mapOf("until" to setOf(KOTEST_ASSERTIONS, "io.kotlintest.until"), "verify" to setOf(MOCKITO))

    fun importedPackages(name: String): Set<String> = ONLY_WHEN_IMPORTED[name].orEmpty()

    /**
     * First call of a fluent assertion. It verifies nothing by itself: the assertion is the whole
     * chain, and only if some later call verifies something.
     */
    private val FLUENT: Map<String, Set<String>> =
        setOf("assertThat", "assertThatCode", "assertThatException", "assertThatExceptionOfType", "assertThatNoException")
            .plus(setOf("assertThatIllegalArgumentException", "assertThatIllegalStateException", "assertThatIOException"))
            .plus(setOf("assertThatNullPointerException", "assertThatIndexOutOfBoundsException"))
            .plus(setOf("assertThatObject", "assertThatList", "assertThatCollection", "assertThatIterable"))
            .associateWith { setOf(ASSERTJ, JUNIT4, "org.hamcrest", "com.google.common.truth") } +
            mapOf("expectThat" to setOf(STRIKT))

    fun fluentPackages(name: String): Set<String> = FLUENT[name].orEmpty()

    /**
     * AssertJ's BDD aliases. `then` also declares a BehaviorSpec test, so they require an import.
     */
    private val BDD_FLUENT = setOf("then", "thenCode", "thenExceptionOfType", "thenNoException")

    fun isImportedFluent(
        name: String,
        importedFrom: String?,
    ): Boolean = name in BDD_FLUENT && importedFrom.orEmpty().startsWith(ASSERTJ)

    /**
     * AssertJ calls that only configure or navigate the chain. A chain with nothing but these
     * verifies nothing, e.g. `assertThat(x).describedAs("total")`.
     */
    private val FLUENT_CONFIGURATION =
        setOf("as", "describedAs", "withFailMessage", "overridingErrorMessage", "withRepresentation") +
            setOf("extracting", "flatExtracting", "map", "flatMap", "filteredOn", "asInstanceOf", "asString") +
            setOf("usingRecursiveComparison", "usingComparator", "usingDefaultComparator", "usingElementComparator") +
            setOf("ignoringFields", "ignoringCollectionOrder", "ignoringActualNullFields", "ignoringExpectedNullFields")

    fun isFluentConfiguration(name: String): Boolean = name in FLUENT_CONFIGURATION

    /**
     * Whether a function [name] declared in [packageName] is the library function that the vocabulary
     * describes. It matters when the sources of a library are analysed with its own tests.
     */
    fun isLibraryDeclaration(
        name: String,
        packageName: String,
    ): Boolean {
        val libraries =
            standalonePackages(name) + blockPackages(name) + importedPackages(name) + fluentPackages(name) +
                (if (isMatcherName(name)) KotestDsl.ROOT_PACKAGES else emptySet()) +
                (if (name in AMBIGUOUS_QUANTIFIERS || name in BOOLEAN_PROPERTIES) PROPERTY_PACKAGES else emptySet())
        return libraries.any { packageName == it || packageName.startsWith("$it.") }
    }

    /** Classes and objects whose members are assertions, as in `Assertions.assertThrows(...)`. */
    private val ASSERTION_CLASSES = setOf("Assertions", "Assert", "AssertionsForClassTypes", "AssertionsForInterfaceTypes")

    private val LIBRARY_PACKAGES =
        setOf(
            "kotlin",
            KOTLIN_TEST,
            KOTEST_ASSERTIONS,
            KOTLINTEST,
            "io.kotlintest.matchers",
            JUNIT5,
            JUNIT4,
            ASSERTJ,
            MockkDsl.ROOT_PACKAGE,
        )

    /** Whether [receiver] names an assertion class or the package of an assertion library. */
    fun isAssertionOwner(receiver: String): Boolean = receiver.substringAfterLast('.') in ASSERTION_CLASSES || receiver in LIBRARY_PACKAGES

    /**
     * Functions called `forAll`/`forNone` mean three things in Kotest: property tests, where the
     * boolean result *is* the assertion; data tables; and collection inspectors. The last two only
     * run the assertions inside their lambda.
     */
    val AMBIGUOUS_QUANTIFIERS = setOf("forAll", "forNone")

    val PROPERTY_PACKAGES = setOf(KOTEST_PROPERTY, KOTLINTEST_PROPERTIES)
    val INNER_ASSERTION_PACKAGES =
        setOf(KOTEST_DATA, KOTEST_INSPECTORS, "io.kotlintest.data", "io.kotlintest.tables", "io.kotlintest.inspectors")

    /**
     * Property tests of KotlinTest with a name that MockK also uses (`verifyAll`), or that is too common:
     * they need an import from [BOOLEAN_PROPERTY_PACKAGES].
     */
    val BOOLEAN_PROPERTIES = setOf("verifyAll", "verifyNone")
    val BOOLEAN_PROPERTY_PACKAGES = setOf(KOTLINTEST_PROPERTIES)

    /** Functions that build a data table or its rows (`io.kotest.data`; in KotlinTest, `tables` and `properties`). */
    val TABLE_FUNCTIONS = setOf("row", "table")

    /**
     * Kotest collection inspectors: they require assertions in their lambda and add a verification of
     * how many elements satisfy them, so their own arguments are part of an assertion. `forall` is the
     * name that KotlinTest 3 and Kotest 4 gave to the `forAll` of the data tables.
     */
    private val INSPECTORS =
        setOf("forAll", "forNone", "forOne", "forSingle", "forSome", "forAny", "forExactly") +
            setOf("forAtLeast", "forAtLeastOne", "forAtMost", "forAtMostOne", "forall")

    private val SHOULD_INSPECTORS = INSPECTORS.map { "should" + it.replaceFirstChar(Char::uppercase) }.toSet()

    fun isInspector(name: String): Boolean = name in INSPECTORS || name in SHOULD_INSPECTORS

    const val SOFT_ASSERTIONS = "assertSoftly"

    /** JUnit 5: runs every executable and reports the failures together. */
    const val GROUPED_ASSERTIONS = "assertAll"

    /** Functions that throw unconditionally to mark that a point should not have been reached. */
    val FAILURE_FUNCTIONS = setOf("fail", "failBecauseExceptionWasNotThrown")

    /** Literal that makes an assertion about a condition always fail: `assertTrue(false)`. */
    val FAILING_ARGUMENTS = mapOf("assertTrue" to "false", "assertFalse" to "true")

    const val ASSERTION_ERROR = "AssertionError"
    val ASSERTION_ERROR_PACKAGES = setOf("kotlin", "java.lang")

    /** Function of Kotest that creates, without throwing it, the AssertionError of a failure: `throw failure("…")`. */
    const val FAILURE_FACTORY = "failure"

    /** Types that catch the AssertionError thrown by [FAILURE_FUNCTIONS]. */
    val FAILURE_SUPERTYPES = setOf(ASSERTION_ERROR, "Error", "Throwable")

    /**
     * Functions whose first argument is the expected value (kotlin.test and JUnit order). The last,
     * optional argument of `assertEquals` is a tolerance or a message.
     */
    val EXPECTED_FIRST =
        setOf("assertEquals", "assertNotEquals", "assertSame", "assertNotSame", "assertContentEquals", "assertArrayEquals") +
            setOf("assertIterableEquals", "assertLinesMatch", "expect")

    /** Kotest and AssertJ matchers that compare with a given value (instead of testing a property of it). */
    val EQUALITY_MATCHERS =
        setOf("shouldBe", "shouldNotBe", "shouldBeEqual", "shouldNotBeEqual", "shouldBeExactly", "shouldNotBeExactly") +
            setOf("isEqualTo", "isNotEqualTo", "isSameAs", "isNotSameAs")
}
