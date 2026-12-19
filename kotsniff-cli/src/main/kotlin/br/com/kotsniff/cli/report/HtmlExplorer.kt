package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.utils.HtmlEscape.escape
import br.com.kotsniff.cli.utils.KotlinHighlighter
import br.com.kotsniff.core.enums.Severity
import br.com.kotsniff.core.models.CodeLocation

/**
 * Page that lists the entries next to their details and source.
 *
 * Everything is written here, already escaped. The script only filters, groups, shows and hides.
 *
 * @property sources Lines of each file, or `null` when only the recorded snippets can be shown.
 * @property missingNote Why a file has no source.
 * @property maxFileLines Longer files show only the lines around each entry and related place.
 */
internal class HtmlExplorer(
    private val entries: List<HtmlEntry>,
    private val fileIds: Map<String, String>,
    private val sources: Map<String, List<String>?>,
    private val missingNote: String,
    private val maxFileLines: Int,
) {
    fun render(): String =
        buildString {
            appendLine("<section id=\"explorer\" class=\"explorer\" aria-label=\"Findings and exclusions\" hidden>")
            appendLine("<div class=\"list-pane\">")
            appendLine(filters())
            appendLine(LIST_STATUS)
            appendLine("<div id=\"groups\" class=\"groups\">")
            entries.forEach { appendLine(item(it)) }
            appendLine("</div></div>")
            appendLine("<div class=\"reader\">")
            appendLine(READER_BAR)
            entries.forEach { appendLine(detail(it)) }
            val entriesByPath = entries.groupBy { it.path }
            val placesByPath = entries.flatMap { it.places }.distinct().groupBy { it.filePath }
            fileIds.keys.forEach { path ->
                // Without its source, a file that has only related places has nothing to show.
                if (path in entriesByPath || sources[path] != null) {
                    appendLine(filePanel(path, entriesByPath[path].orEmpty(), placesByPath[path].orEmpty()))
                }
            }
            append("</div></section>")
        }

    // ------------------------------------------------------------------- list

    private fun filters(): String =
        buildString {
            append("<div class=\"filters\"><div class=\"search\">${HtmlIcons.SEARCH}")
            appendLine("<input id=\"search\" type=\"search\" autocomplete=\"off\" ")
            appendLine("placeholder=\"Search test, file, message or code\" aria-label=\"Search\"></div>")
            val rules = entries.map { it.rule }.distinct().sortedBy { it.ruleName }
            appendLine(select("ruleFilter", "Smell", "All smells", rules.map { it.name to it.ruleName }))
            val severities =
                labels(HtmlEntry.Kind.FINDING)
                    .sortedByDescending { Severity.fromId(it) }
                    .map { it to it.replaceFirstChar(Char::uppercase) }
            appendLine(select("severityFilter", "Severity", "All severities", severities))
            appendLine(select("reasonFilter", "Reason", "All reasons", labels(HtmlEntry.Kind.EXCLUDED).sorted().map { it to it }))
            append("<select id=\"groupBy\" aria-label=\"Group by\">")
            append("<option value=\"file\">Group by file</option><option value=\"rule\">Group by smell</option></select></div>")
        }

    private fun labels(kind: HtmlEntry.Kind): List<String> = entries.filter { it.kind == kind }.map { it.label }.distinct()

    private fun select(
        id: String,
        name: String,
        everything: String,
        options: List<Pair<String, String>>,
    ): String {
        val choices = options.joinToString("") { (value, text) -> "<option value=\"${escape(value)}\">${escape(text)}</option>" }
        return "<select id=\"$id\" aria-label=\"$name\"><option value=\"\">$everything</option>$choices</select>"
    }

    private fun item(entry: HtmlEntry): String {
        val isFinding = entry.kind == HtmlEntry.Kind.FINDING
        val test = entry.block?.let { (it.containers + it.name).joinToString(" › ") } ?: entry.message
        val search =
            listOf(entry.rule.ruleName, entry.label, entry.message, entry.path, test, entry.snippet)
                .joinToString(" ")
                .replace(SPACES, " ")
                .lowercase()
        return buildString {
            append("<button type=\"button\" class=\"item\" data-idx=\"${entry.index}\" data-kind=\"${entry.kind.id}\"")
            append(" data-file=\"${fileIds.getValue(entry.path)}\" data-path=\"${escape(entry.path)}\"")
            append(" data-rule=\"${entry.rule.name}\" data-rule-name=\"${escape(entry.rule.ruleName)}\"")
            append(" data-${if (isFinding) "severity" else "reason"}=\"${escape(entry.label)}\"")
            append(" data-start=\"${entry.location.line}\" data-end=\"${entry.location.endLine}\" data-search=\"${escape(search)}\">")
            append("<span class=\"dot ${if (isFinding) escape(entry.label) else "excluded"}\" title=\"${escape(entry.label)}\"></span>")
            append("<span class=\"by-file-label\">${escape(entry.rule.ruleName)}</span>")
            append("<span class=\"by-rule-label\">${escape(fileName(entry.path))}</span>")
            append("<span class=\"at\">${entry.location.line}</span><span class=\"in\">${escape(test)}</span></button>")
        }
    }

    // ---------------------------------------------------------------- details

    private fun detail(entry: HtmlEntry): String =
        buildString {
            appendLine("<article id=\"d${entry.index}\" class=\"detail\" hidden>")
            append("<div class=\"detail-head\"><h2>${escape(entry.rule.ruleName)}</h2>")
            if (entry.kind == HtmlEntry.Kind.FINDING) {
                append(HtmlOverview.severity(entry.label))
            } else {
                append("<span class=\"tag\">Excluded: <code>${escape(entry.label)}</code></span>")
            }
            if (entry.metadata[REQUIRES_CONFIRMATION] == "true") append("<span class=\"tag\">Requires confirmation</span>")
            entry.block?.disabledBy?.let { append("<span class=\"tag\">Disabled by ${it.name.lowercase()}</span>") }
            appendLine("</div>")
            entry.block?.let { block ->
                val parents = (listOf(block.spec) + block.containers).joinToString("") { "${escape(it)} › " }
                appendLine("<p class=\"path\">$parents<b>${escape(block.name)}</b></p>")
            }
            appendLine("<p class=\"message\">${escape(entry.message)}</p>")
            listOfNotNull(entry.hint, entry.suggestion).forEach { appendLine("<p class=\"hint\">${escape(it)}</p>") }
            val metadata = entry.metadata - REQUIRES_CONFIRMATION
            if (metadata.isNotEmpty()) {
                append("<dl class=\"meta\">")
                metadata.forEach { (key, value) -> append("<div><dt>${escape(key)}</dt><dd><code>${escape(value)}</code></dd></div>") }
                appendLine("</dl>")
            }
            // The place of the entry comes first, to return to it after reading the others.
            if (entry.places.size > 1) {
                val places = entry.places.joinToString("") { place(it) }
                appendLine("<p class=\"related\"><span class=\"muted\">Related code</span>$places</p>")
            }
            append("</article>")
        }

    /** A place in the code: a link when the source of its file is in the report. */
    private fun place(location: CodeLocation): String {
        val name = "${escape(fileName(location.filePath))}:${location.line}"
        val file = fileIds[location.filePath]
        if (file == null || sources[location.filePath] == null) return "<code title=\"${escape(location.filePath)}\">$name</code>"
        return "<button type=\"button\" class=\"link\" data-jump=\"$file\" data-start=\"${location.line}\" " +
            "data-end=\"${location.endLine}\" title=\"${escape(location.filePath)}\">$name</button>"
    }

    private fun fileName(path: String): String = path.replace('\\', '/').substringAfterLast('/')

    // ------------------------------------------------------------------- code

    /** Lines to mark: the ones of the findings, and the ones where an entry starts. */
    private class Marks(
        val hits: Set<Int>,
        val starts: Set<Int>,
    )

    private fun filePanel(
        path: String,
        inFile: List<HtmlEntry>,
        places: List<CodeLocation>,
    ): String {
        val file = fileIds.getValue(path)
        val source = sources[path]
        val findings = inFile.filter { it.kind == HtmlEntry.Kind.FINDING }
        val marks =
            Marks(
                hits = findings.flatMap { it.location.line..it.location.endLine }.toSet(),
                starts = inFile.map { it.location.line }.toSet(),
            )
        return buildString {
            appendLine("<div class=\"file-panel\" id=\"file-$file\" data-file=\"$file\" hidden>")
            if (source == null) appendLine("<p class=\"note\">$missingNote</p>")
            append("<div class=\"code-wrap\" tabindex=\"0\" role=\"region\" aria-label=\"${escape(path)}\"><pre class=\"code\"><code>")
            if (source == null) {
                inFile.distinctBy { it.location }.forEachIndexed { index, entry ->
                    if (index > 0) append("<span class=\"omitted\">Next snippet</span>")
                    appendLines(KotlinHighlighter.highlight(snippetLines(entry)), entry.location.line, marks)
                }
            } else {
                appendSource(source, places, marks)
            }
            append("</code></pre></div></div>")
        }
    }

    private fun StringBuilder.appendSource(
        source: List<String>,
        places: List<CodeLocation>,
        marks: Marks,
    ) {
        val highlighted = KotlinHighlighter.highlight(source)
        val windows = if (source.size <= maxFileLines) listOf(1..source.size) else windowsAround(places, source.size)
        var previousEnd = 0
        windows.forEach { window ->
            appendOmitted(window.first - previousEnd - 1)
            appendLines(highlighted.subList(window.first - 1, window.last), window.first, marks)
            previousEnd = window.last
        }
        appendOmitted(source.size - previousEnd)
    }

    private fun StringBuilder.appendOmitted(count: Int) {
        if (count > 0) append("<span class=\"omitted\">$count lines omitted</span>")
    }

    private fun StringBuilder.appendLines(
        highlighted: List<String>,
        firstLineNumber: Int,
        marks: Marks,
    ) {
        highlighted.forEachIndexed { index, html ->
            val number = firstLineNumber + index
            val hit = if (number in marks.hits) " hit" else ""
            val starts = if (number in marks.starts) " starts" else ""
            append("<span class=\"line$hit$starts\" data-line=\"$number\"><span class=\"ln\">$number</span>$html\n</span>")
        }
    }

    private fun snippetLines(entry: HtmlEntry): List<String> =
        entry.snippet
            .replace("\r\n", "\n")
            .trimEnd('\n')
            .split("\n")

    private fun windowsAround(
        places: List<CodeLocation>,
        size: Int,
    ): List<IntRange> {
        val merged = mutableListOf<IntRange>()
        places
            .map { (it.line - CONTEXT_LINES).coerceAtLeast(1)..(it.endLine + CONTEXT_LINES).coerceAtMost(size) }
            .sortedBy { it.first }
            .forEach { window ->
                val last = merged.lastOrNull()
                if (last == null || window.first > last.last + 1) {
                    merged.add(window)
                } else {
                    merged[merged.lastIndex] = last.first..maxOf(last.last, window.last)
                }
            }
        return merged
    }

    private companion object {
        /** Lines shown before and after each place of a long file. It only limits the size of the report. */
        const val CONTEXT_LINES = 20

        const val REQUIRES_CONFIRMATION = "requiresConfirmation"

        val SPACES = Regex("\\s+")

        val LIST_STATUS =
            """
            <div class="list-status"><span id="listCount" role="status"></span>
            <button id="clearBtn" class="icon-btn" type="button" hidden>Clear filters</button>
            <button id="expandBtn" class="icon-btn" type="button" title="Expand or collapse every group">Expand all</button></div>
            <div id="none" class="none" hidden><p id="noneText"></p>
            <button id="noneClear" class="link" type="button">Clear filters</button></div>
            """.trimIndent()

        val READER_BAR =
            """
            <div class="reader-bar">
            <button id="backBtn" class="icon-btn back" type="button">${HtmlIcons.LEFT} List</button>
            <button id="prevBtn" class="icon-btn" type="button" aria-label="Previous" title="Previous (k)">${HtmlIcons.UP}</button>
            <span id="pos" class="pos"></span>
            <button id="nextBtn" class="icon-btn" type="button" aria-label="Next" title="Next (j)">${HtmlIcons.DOWN}</button>
            <span id="where" class="where"></span>
            <button id="copyBtn" class="icon-btn copy" type="button">${HtmlIcons.COPY} <span id="copyLabel" role="status">Copy location</span></button>
            </div>
            <p id="readerEmpty" class="none" hidden>No entry is selected.</p>
            """.trimIndent()
    }
}
