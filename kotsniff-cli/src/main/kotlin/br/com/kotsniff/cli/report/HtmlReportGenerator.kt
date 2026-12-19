package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.cli.utils.HtmlEscape.escape
import java.io.File

/**
 * Generates a **self-contained** HTML report (no external CSS, fonts or JavaScript) with three pages:
 *
 * - **Overview**: totals, smells, files, exclusions and settings; each row opens the matching list;
 * - **Findings**: a list that can be searched, filtered and grouped, next to the details of the
 *   selected finding and the source of its file;
 * - **Excluded**: the same, for the candidates discarded by a rule.
 *
 * Every page and entry has its own address (`#finding-12`), so it can be bookmarked and shared.
 *
 * Security: the analysed code is untrusted. Every dynamic value is escaped here, for its context; the
 * script (`report/report.js`) reads `data-*` attributes and writes only text, and **no dynamic data is
 * ever concatenated into JavaScript**. A content security policy blocks any request to the network.
 *
 * @property sourceMode Whether to embed the analysed file contents ([SourceMode.FULL])
 *   or only the recorded snippets ([SourceMode.SNIPPET]).
 * @property maxFileLines Files longer than this are rendered as context windows
 *   around each entry instead of in full.
 */
class HtmlReportGenerator(
    private val sourceMode: SourceMode = SourceMode.FULL,
    private val maxFileLines: Int = DEFAULT_MAX_FILE_LINES,
) : ReportGenerator {
    /** How the source code is embedded in the report. */
    enum class SourceMode {
        FULL,
        SNIPPET,
    }

    override fun generate(
        report: Report,
        outputFile: File,
        targetDir: File,
    ) {
        val entries = HtmlEntry.of(report)
        // The places that explain an entry (a helper, another repetition) may be in other files.
        val paths = entries.flatMap { entry -> entry.places.map { it.filePath } }.distinct().sorted()
        val fileIds = paths.withIndex().associate { (index, path) -> path to "f$index" }
        val sources = paths.associateWith { if (sourceMode == SourceMode.FULL) readLines(targetDir, it) else null }
        val missingNote =
            if (sourceMode == SourceMode.SNIPPET) {
                "This report was generated with snippets only."
            } else {
                "The source is unavailable: only the recorded snippets are shown."
            }

        outputFile.writeText(
            buildString {
                appendLine(head(report))
                appendLine("<body>")
                appendLine(topBar(report))
                appendLine("<main>")
                appendLine(HtmlOverview(report, fileIds).render())
                appendLine(HtmlExplorer(entries, fileIds, sources, missingNote, maxFileLines).render())
                appendLine("</main>")
                appendLine(HELP)
                appendLine("<template id=\"arrow\">${HtmlIcons.ARROW}</template>")
                appendLine("<script>\n${resource("report.js")}</script>")
                appendLine("</body>\n</html>")
            },
        )
    }

    private fun head(report: Report): String =
        buildString {
            appendLine("<!DOCTYPE html>\n<html lang=\"en\" data-theme=\"light\">\n<head>\n<meta charset=\"UTF-8\">")
            appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            appendLine("<meta http-equiv=\"Content-Security-Policy\" content=\"$CONTENT_POLICY\">")
            appendLine("<title>${escape(report.projectName)} · KotSniff</title>")
            appendLine("<style>\n${resource("report.css")}</style>")
            append("$THEME_SCRIPT\n</head>")
        }

    private fun topBar(report: Report): String =
        buildString {
            append("<header class=\"topbar\"><div class=\"brand\"><h1>${escape(report.projectName)}</h1>")
            appendLine("<span>KotSniff ${escape(report.toolVersion)}</span></div>")
            appendLine("<nav class=\"tabs\" aria-label=\"Pages\"><button type=\"button\" data-page=\"overview\">Overview</button>")
            appendLine(tab(HtmlEntry.Kind.FINDING, "Findings", report.occurrences))
            appendLine("${tab(HtmlEntry.Kind.EXCLUDED, "Excluded", report.excludedCandidates.size)}</nav>")
            append(ACTIONS)
        }

    private fun tab(
        kind: HtmlEntry.Kind,
        name: String,
        count: Int,
    ): String = "<button type=\"button\" data-page=\"${kind.id}\">$name <span class=\"count\">$count</span></button>"

    private fun resource(name: String): String =
        checkNotNull(HtmlReportGenerator::class.java.getResource("/report/$name")) { "Missing resource: $name" }
            .readText()
            .replace("\r\n", "\n")

    private fun readLines(
        targetDir: File,
        path: String,
    ): List<String>? =
        try {
            File(targetDir, path)
                .takeIf { it.isFile }
                ?.readText()
                ?.replace("\r\n", "\n")
                ?.removeSuffix("\n")
                ?.split("\n")
        } catch (e: Exception) {
            null
        }

    private companion object {
        const val DEFAULT_MAX_FILE_LINES = 2000

        /** Nothing is loaded from anywhere; styles and scripts are only the ones written in the file. */
        const val CONTENT_POLICY = "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'"

        /** Runs before the page is drawn, so that it does not flash in the wrong theme. */
        val THEME_SCRIPT =
            """
            <script>
            (function () {
              var saved = null;
              try { saved = localStorage.getItem('kotsniff-theme'); } catch (e) { /* storage may be blocked */ }
              var system = window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
              document.documentElement.dataset.theme = saved === 'dark' || saved === 'light' ? saved : system;
            })();
            </script>
            """.trimIndent()

        val ACTIONS =
            """
            <div class="actions">
            <button id="helpBtn" class="icon-btn" type="button" aria-label="Keyboard shortcuts" title="Keyboard shortcuts">?</button>
            <button id="themeBtn" class="icon-btn" type="button" aria-label="Switch theme" title="Switch theme">${HtmlIcons.THEME}</button>
            </div></header>
            """.trimIndent()

        val HELP =
            """
            <dialog id="help" aria-labelledby="helpTitle"><h2 id="helpTitle">Keyboard shortcuts</h2><dl>
            <dt><kbd>1</kbd> <kbd>2</kbd> <kbd>3</kbd></dt><dd>Overview, findings, excluded</dd>
            <dt><kbd>j</kbd> <kbd>k</kbd></dt><dd>Next and previous entry (also the arrow keys)</dd>
            <dt><kbd>]</kbd> <kbd>[</kbd></dt><dd>Next and previous file or smell</dd>
            <dt><kbd>/</kbd></dt><dd>Search</dd>
            <dt><kbd>Esc</kbd></dt><dd>Clear the search</dd>
            </dl><form method="dialog"><button class="button">Close</button></form></dialog>
            """.trimIndent()
    }
}
