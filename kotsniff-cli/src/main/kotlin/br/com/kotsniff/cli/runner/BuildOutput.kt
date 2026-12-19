package br.com.kotsniff.cli.runner

/**
 * Recognises files that a tool copied or generated (`build/`, `out/`, `bin/`, …), which would count
 * the same test twice.
 *
 * `bin`, `out` and `build` are also legitimate package names. A directory is therefore ignored only
 * when it is neither inside a source root (`src/`) nor explained by the package of the file:
 * `bin/main/com/acme/A.kt` is a copy, `src/main/kotlin/com/acme/bin/A.kt` is not.
 */
internal object BuildOutput {
    /** Output directories of Gradle and Maven-style builds, IntelliJ IDEA (`out`) and Eclipse/Buildship (`bin`). */
    private val OUTPUT_DIRECTORIES = setOf("build", "out", "bin")

    /** Directories of tools, never part of the sources of a project. */
    private val TOOL_DIRECTORIES = setOf(".gradle", ".git", "node_modules")

    private const val SOURCE_ROOT = "src"
    private val PACKAGE = Regex("^\\s*package\\s+([\\w.`]+)", RegexOption.MULTILINE)

    /**
     * @param path Path relative to the scanned root, with `/` as separator.
     * @param readCode Reads the file; called only when the package is needed to decide.
     */
    fun contains(
        path: String,
        readCode: () -> String,
    ): Boolean {
        val directories = path.split('/').dropLast(1)
        if (directories.any { it in TOOL_DIRECTORIES }) return true
        val outsideSources = directories.takeWhile { it != SOURCE_ROOT }
        if (outsideSources.none { it in OUTPUT_DIRECTORIES }) return false
        if (outsideSources.size < directories.size) return true
        return directories.dropLast(packageDepth(directories, readCode())).any { it in OUTPUT_DIRECTORIES }
    }

    /** How many of the last [directories] repeat the package declared in [code]. */
    private fun packageDepth(
        directories: List<String>,
        code: String,
    ): Int {
        val segments =
            PACKAGE
                .find(code)
                ?.groupValues
                ?.get(1)
                ?.replace("`", "")
                ?.split('.')
                .orEmpty()
        return directories
            .reversed()
            .zip(segments.reversed())
            .takeWhile { (directory, segment) -> directory == segment }
            .size
    }
}
