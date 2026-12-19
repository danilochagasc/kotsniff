package br.com.kotsniff.analyzer.index

/**
 * Decides from its path whether a file is test code.
 *
 * The rule follows the Gradle/Maven layout `<modules>/src/<source set>/<language>/<packages>`: a file
 * is test code when the name of a module or of the source set contains the word *test* (`test`,
 * `jvmTest`, `integrationTest`, `testFixtures`, `my-app-tests`, `testing`). Package directories are
 * ignored, because production code may well have a package called `test`. Without a `src` directory
 * the layout is unknown and every directory is considered.
 */
object TestCode {
    private const val SOURCE_ROOT = "src"
    private val TEST_WORDS = setOf("test", "tests", "testing")

    /** Splits `jvmTest`, `test-fixtures` and `my_tests` into words. */
    private val WORD_BOUNDARY = Regex("(?<=\\p{Ll})(?=\\p{Lu})|[^\\p{L}\\p{N}]+")

    fun isTestPath(path: String): Boolean {
        val directories = path.split('/').dropLast(1)
        // The first `src` is the source root; a later one could only be a package.
        val sourceRoot = directories.indexOf(SOURCE_ROOT)
        val relevant = if (sourceRoot == -1) directories else directories.take(sourceRoot + 2)
        return relevant.any { directory -> directory.split(WORD_BOUNDARY).any { it.lowercase() in TEST_WORDS } }
    }
}
