package br.com.kotsniff.cli

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.cli.models.ScanSummary
import br.com.kotsniff.cli.models.SourceTotals
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.BlockKind
import br.com.kotsniff.core.models.CodeLocation
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import br.com.kotsniff.core.models.TestBlockInfo

/** Small builders shared by CLI tests. */
object TestReports {
    const val TOOL_VERSION = "0.4.0"

    fun diagnostic(
        path: String = "src/Test.kt",
        snippet: String = "if (true) println(1)",
        line: Int = 3,
    ): Diagnostic =
        Diagnostic.of(
            TestSmell.CONDITIONAL_TEST_LOGIC,
            CodeLocation(path, line, 5, line, 5),
            snippet,
        )

    fun single(
        diagnostic: Diagnostic,
        projectName: String = "sample-project",
    ): Report = of(listOf(diagnostic), projectName = projectName)

    fun of(
        diagnostics: List<Diagnostic>,
        excluded: List<ExcludedCandidate> = emptyList(),
        projectName: String = "sample-project",
    ): Report =
        Report.of(
            scan =
                ScanSummary(
                    sources =
                        SourceTotals(
                            kotlinFiles = 5,
                            kotlinLines = 100,
                            testFiles = 1,
                            testFileLines = 10,
                            tests = 2,
                            containers = 1,
                        ),
                    diagnostics = diagnostics,
                    excluded = excluded,
                    failedFiles = emptyList(),
                ),
            projectName = projectName,
            toolVersion = TOOL_VERSION,
            timeTakenMs = 1,
        )

    fun block(
        name: String,
        line: Int = 2,
    ): TestBlockInfo =
        TestBlockInfo(
            id = "src/Test.kt::Sample::$name",
            name = name,
            kind = BlockKind.TEST,
            spec = "Sample",
            style = "FunSpec",
            filePath = "src/Test.kt",
            line = line,
            endLine = line + 3,
        )
}
