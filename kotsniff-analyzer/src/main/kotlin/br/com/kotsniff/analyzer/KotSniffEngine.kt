package br.com.kotsniff.analyzer

import br.com.kotsniff.analyzer.detectors.Detection
import br.com.kotsniff.analyzer.detectors.DetectionContext
import br.com.kotsniff.analyzer.detectors.TestSmellDetector
import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.index.FileSummarizer
import br.com.kotsniff.analyzer.index.FileSummary
import br.com.kotsniff.analyzer.index.ProjectIndex
import br.com.kotsniff.analyzer.index.TestCode
import br.com.kotsniff.analyzer.parser.KotlinParser
import br.com.kotsniff.analyzer.parser.SyntaxError
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.analyzer.visitors.KotestBlockExtractor
import br.com.kotsniff.core.enums.Severity
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.CodeLocation
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import br.com.kotsniff.core.models.SpecWithoutTests
import br.com.kotsniff.core.models.TestBlockInfo
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * The outcome of analysing a single file.
 *
 * @property diagnostics The detected smells.
 * @property syntaxError Why the file could not be parsed, or `null` when it is valid.
 * @property excluded Candidates discarded by a documented rule.
 * @property blocks Tests and containers declared in the file, in source order.
 * @property specsWithoutTests Specifications of the file in which no test was recognised. Their
 *   `testsDeclaredIn` has every declaration they use: whether it has tests is only known after all the files.
 */
data class FileAnalysisResult(
    val diagnostics: List<Diagnostic>,
    val syntaxError: SyntaxError? = null,
    val excluded: List<ExcludedCandidate> = emptyList(),
    val blocks: List<TestBlockInfo> = emptyList(),
    val specsWithoutTests: List<SpecWithoutTests> = emptyList(),
) {
    val hasSyntaxErrors: Boolean get() = syntaxError != null
}

/** A Kotlin file given to [KotSniffEngine.analyzeProject]. */
data class SourceFile(
    val path: String,
    val code: String,
)

/**
 * Orchestrates the parsing of Kotlin code, extraction of Kotest blocks,
 * and the execution of test smell detectors.
 *
 * The analysis of a project has two passes. [summarize] reduces each file to the names it declares, and
 * the summaries form a [ProjectIndex]; then [analyzeDetailed] runs the detectors on each file with the
 * index at hand. Without an index, a file is analysed with one that contains only itself.
 *
 * @property severityOverrides Per-rule severities applied to every diagnostic
 *   (rules absent from the map keep the severity assigned by the detector).
 * @property assertionFunctions Additional assertion functions (see [AnalysisSettings.assertionFunctions]).
 */
class KotSniffEngine(
    private val detectors: List<TestSmellDetector>,
    private val severityOverrides: Map<TestSmell, Severity> = emptyMap(),
    private val assertionFunctions: Set<String> = emptySet(),
) {
    private val summarizer = FileSummarizer(assertionFunctions)

    /**
     * Analyzes a single Kotlin file's content and returns all detected test smells.
     *
     * @param code The source code to analyze.
     * @param filePath The path of the file (used for reporting locations).
     * @return A list of [Diagnostic] containing any found smells.
     */
    fun analyze(
        code: String,
        filePath: String,
    ): List<Diagnostic> = analyzeDetailed(code, filePath).diagnostics

    /**
     * First pass: summarises a file for the index.
     *
     * @param isTestPath Whether the location of the file marks it as test code.
     * @return `null` when the file has syntax errors.
     */
    fun summarize(
        code: String,
        filePath: String,
        isTestPath: Boolean = TestCode.isTestPath(filePath),
    ): FileSummary? = parse(code).takeIf { KotlinParser.syntaxErrorOf(it) == null }?.let { summarizer.summarize(it, filePath, isTestPath) }

    /**
     * Second pass: like [analyze], but with an [index] of the project and all the information about the
     * file. Files with syntax errors are flagged so that callers can report them as failed.
     */
    fun analyzeDetailed(
        code: String,
        filePath: String,
        index: ProjectIndex? = null,
    ): FileAnalysisResult {
        // A malformed file cannot be analysed reliably: report it as failed
        // instead of emitting diagnostics derived from a partial PSI tree.
        val file = parse(code)
        KotlinParser.syntaxErrorOf(file)?.let { return FileAnalysisResult(emptyList(), it) }
        val summary = index?.file(filePath) ?: summarizer.summarize(file, filePath)
        val projectIndex = index ?: ProjectIndex(listOf(summary))

        val extractor = KotestBlockExtractor(projectIndex, summary)
        file.accept(extractor)

        val context = DetectionContext(summary, projectIndex, assertionFunctions)
        val detections =
            (extractor.foundSpecs + extractor.foundTests).flatMap { block ->
                detectors.map { it.detect(block, context).attributedTo(block.info) }
            }
        return FileAnalysisResult(
            diagnostics =
                detections.flatMap { it.diagnostics }.sortedWith(
                    compareBy(LOCATION_ORDER, Diagnostic::location).thenBy { it.ruleId },
                ),
            excluded =
                detections.flatMap { it.excluded }.sortedWith(
                    compareBy(LOCATION_ORDER, ExcludedCandidate::location).thenBy { it.ruleId },
                ),
            blocks = extractor.foundTests.map { it.info },
            specsWithoutTests = extractor.specsWithoutTests.map { withoutTests(it, summary, projectIndex) },
        )
    }

    private fun withoutTests(
        spec: KotestBlock,
        file: FileSummary,
        index: ProjectIndex,
    ): SpecWithoutTests {
        val declaration = spec.body as KtClassOrObject
        val calls = FileSummarizer.callsIn(declaration).map { it.second }
        val values = declaration.collectDescendantsOfType<KtNameReferenceExpression>().map(CallSites::ofValue)
        val used = index.declarationsUsedBy(spec.info.spec.removePrefix("${file.imports.packageName}."), calls + values, file)
        return with(spec.info) { SpecWithoutTests(this.spec, filePath, line, style, (used - this.spec).sorted()) }
    }

    /** Analyses [files] as one project, with both passes. Results are in the order of [files]. */
    fun analyzeProject(files: List<SourceFile>): List<FileAnalysisResult> {
        val index = ProjectIndex(files.mapNotNull { summarize(it.code, it.path) })
        return files.map { analyzeDetailed(it.code, it.path, index) }
    }

    private fun parse(code: String): KtFile = KotlinParser.parse(code.removePrefix("\uFEFF").replace("\r\n", "\n"))

    /** Records the block of every result and applies the configured severities. */
    private fun Detection.attributedTo(block: TestBlockInfo): Detection =
        Detection(
            diagnostics = diagnostics.map { it.copy(testBlock = block, severity = severityOverrides[it.ruleId] ?: it.severity) },
            excluded = excluded.map { it.copy(testBlock = block) },
        )

    companion object {
        private val LOCATION_ORDER: Comparator<CodeLocation> = compareBy({ it.line }, { it.column }, { it.endLine }, { it.endColumn })

        /**
         * Creates an engine with the default set of Test Smell Detectors.
         */
        fun createDefault(settings: AnalysisSettings = AnalysisSettings()): KotSniffEngine =
            KotSniffEngine(
                DetectorRegistry.create(settings).enabled(settings),
                severityOverrides = settings.severityOverrides,
                assertionFunctions = settings.assertionFunctions,
            )
    }
}
