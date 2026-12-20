package br.com.kotsniff.cli.runner

import br.com.kotsniff.analyzer.FileAnalysisResult
import br.com.kotsniff.analyzer.KotSniffEngine
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.index.TestCode
import br.com.kotsniff.cli.models.FailedFile
import br.com.kotsniff.cli.models.ScanSummary
import br.com.kotsniff.cli.models.SourceTotals
import br.com.kotsniff.cli.utils.GlobMatcher
import br.com.kotsniff.core.models.BlockKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Discovers Kotlin files under a root directory and analyses them concurrently, in two passes: the
 * first builds the index of the project and the second runs the detectors with it.
 *
 * Files matching any exclusion glob, and copies in build directories, are skipped. Files that cannot
 * be read or that contain syntax errors are reported as failures instead of being silently
 * ignored or producing unreliable diagnostics.
 */
class KotSniffRunner(
    private val engine: KotSniffEngine,
) {
    /**
     * Scans a directory for Kotlin files and analyzes them concurrently.
     *
     * @param rootDir Directory to scan.
     * @param excludePatterns Glob patterns to exclude.
     * @param onProgress Optional callback invoked after each file of the second pass with
     *   `(processed, total)`. Must be safe to call from worker threads.
     * @return A [ScanSummary] containing the results and any failed files.
     */
    fun scanDirectory(
        rootDir: File,
        excludePatterns: List<String> = emptyList(),
        onProgress: ((processed: Int, total: Int) -> Unit)? = null,
    ): ScanSummary {
        val matcher = GlobMatcher(excludePatterns)
        val candidates =
            rootDir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .map { Source(it, it.relativeTo(rootDir).invariantSeparatorsPath) }
                // The order of a directory listing depends on the file system.
                .sortedBy { it.path }
                .toList()
        val (buildFiles, sources) = candidates.partition { source -> BuildOutput.contains(source.path) { source.readOrEmpty() } }
        val files = sources.filterNot { matcher.matches(it.path) }

        val index = ProjectIndex(inParallel(files) { summarize(it, rootDir) }.filterNotNull())
        val processed = AtomicInteger(0)
        val outcomes =
            inParallel(files) { source ->
                analyze(source, index).also { onProgress?.invoke(processed.incrementAndGet(), files.size) }
            }
        return summarize(outcomes, ignored = candidates.size - files.size, ignoredBuildFiles = buildFiles.size)
    }

    private fun <T, R> inParallel(
        items: List<T>,
        action: (T) -> R,
    ): List<R> = runBlocking(Dispatchers.Default) { items.map { async { action(it) } }.awaitAll() }

    private fun summarize(
        source: Source,
        rootDir: File,
    ) = try {
        engine.summarize(source.file.readText(), source.path, TestCode.isTestPath(pathFromSourceRoot(source, rootDir)))
    } catch (_: IOException) {
        // Every failure is reported by the second pass, which reads the file again.
        null
    } catch (_: RuntimeException) {
        null
    } catch (_: StackOverflowError) {
        null
    }

    /**
     * Path used to tell test code from production code. It is the path inside the scanned directory,
     * unless that directory is itself inside a source root (`…/src/test/kotlin`): then the part that names
     * the source set is above it. The full layout `src/<source set>/<language>` is required, so that the
     * place where a project was cloned has no influence.
     */
    private fun pathFromSourceRoot(
        source: Source,
        rootDir: File,
    ): String {
        if (SOURCE_ROOT in source.path.split('/')) return source.path
        val segments = rootDir.canonicalFile.invariantSeparatorsPath.split('/') + source.path.split('/')
        val sourceRoot = segments.indices.lastOrNull { segments[it] == SOURCE_ROOT && segments.getOrNull(it + 2) in LANGUAGES }
        return if (sourceRoot == null) source.path else segments.drop(sourceRoot).joinToString("/")
    }

    private fun analyze(
        source: Source,
        index: ProjectIndex,
    ): Outcome =
        try {
            val code = source.file.readText()
            val lines = if (code.isEmpty()) 0 else code.lines().size
            val analysis = engine.analyzeDetailed(code, source.path, index)
            Outcome(analysis, lines, analysis.syntaxError?.let { FailedFile(source.path, "syntax error", it.line, it.message) })
        } catch (e: IOException) {
            failed(source, "I/O error: ${e.message}")
        } catch (e: RuntimeException) {
            // One problematic file must not hide the results of the others.
            failed(source, "internal error: $e")
        } catch (_: StackOverflowError) {
            // The syntax tree is visited recursively.
            failed(source, "the code is nested too deeply")
        }

    private fun failed(
        source: Source,
        reason: String,
    ) = Outcome(FileAnalysisResult(emptyList()), 0, FailedFile(source.path, reason))

    private fun summarize(
        outcomes: List<Outcome>,
        ignored: Int,
        ignoredBuildFiles: Int,
    ): ScanSummary {
        val withTests = outcomes.filter { it.analysis.blocks.isNotEmpty() }
        val blocks = withTests.flatMap { it.analysis.blocks }
        val declaringTests = blocks.filter { it.kind == BlockKind.TEST }.map { it.spec }.toSet()
        return ScanSummary(
            sources =
                SourceTotals(
                    kotlinFiles = outcomes.size,
                    kotlinLines = outcomes.sumOf { it.lines },
                    testFiles = withTests.size,
                    testFileLines = withTests.sumOf { it.lines },
                    tests = blocks.count { it.kind == BlockKind.TEST },
                    containers = blocks.count { it.kind == BlockKind.CONTAINER },
                    ignoredFiles = ignored,
                    ignoredBuildFiles = ignoredBuildFiles,
                ),
            diagnostics = outcomes.flatMap { it.analysis.diagnostics },
            excluded = outcomes.flatMap { it.analysis.excluded },
            failedFiles = outcomes.mapNotNull { it.failure },
            specsWithoutTests =
                outcomes.flatMap { it.analysis.specsWithoutTests }.map { spec ->
                    spec.copy(testsDeclaredIn = spec.testsDeclaredIn.filter { it in declaringTests })
                },
        )
    }

    private class Source(
        val file: File,
        val path: String,
    ) {
        fun readOrEmpty(): String =
            try {
                file.readText()
            } catch (_: IOException) {
                ""
            }
    }

    private class Outcome(
        val analysis: FileAnalysisResult,
        val lines: Int,
        val failure: FailedFile?,
    )

    private companion object {
        const val SOURCE_ROOT = "src"

        /** Directories that hold Kotlin files in a source set. */
        val LANGUAGES = setOf("kotlin", "java")
    }
}
