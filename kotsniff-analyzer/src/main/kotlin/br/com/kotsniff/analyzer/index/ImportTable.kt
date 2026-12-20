package br.com.kotsniff.analyzer.index

import org.jetbrains.kotlin.psi.KtFile

/**
 * The names a file brings into scope, as written: no symbol is resolved.
 *
 * @property packageName Package of the file (empty for the root package).
 * @property explicit Visible name (the alias, when there is one) to the imported qualified names.
 *   One name may be imported from several packages (overloads).
 * @property wildcards Qualified names imported with `.*`.
 */
data class ImportTable(
    val packageName: String,
    val explicit: Map<String, List<String>>,
    val wildcards: List<String>,
) {
    /** Qualified names explicitly imported as [name]; empty when it is not explicitly imported. */
    fun originsOf(name: String): List<String> = explicit[name].orEmpty()

    /** [name], which may be dotted, with its first part replaced by the qualified name it is imported from. */
    fun expand(name: String): String {
        val first = name.substringBefore('.')
        return (originsOf(first).firstOrNull() ?: first) + name.removePrefix(first)
    }

    /** Name of the declaration behind [name], undoing an import alias. */
    fun originalName(name: String): String = originsOf(name).firstOrNull()?.substringAfterLast('.') ?: name

    /** Whether [name] comes from [packages] or its origin is unknown (no explicit import). */
    fun mayComeFrom(
        name: String,
        packages: Set<String>,
    ): Boolean = originsOf(name).isEmpty() || isImportedFrom(name, packages)

    /** Whether [name] is explicitly imported from one of [packages]. */
    fun isImportedFrom(
        name: String,
        packages: Set<String>,
    ): Boolean = originsOf(name).any { origin -> packages.any { origin.isIn(it) } }

    fun hasWildcardFrom(packages: Set<String>): Boolean = wildcards.any { wildcard -> packages.any { wildcard == it || wildcard.isIn(it) } }

    companion object {
        fun of(file: KtFile): ImportTable {
            val directives = file.importDirectives.mapNotNull { directive -> directive.importedFqName?.let { directive to it.asString() } }
            val (wildcards, explicit) = directives.partition { (directive, _) -> directive.isAllUnder }
            return ImportTable(
                packageName = file.packageFqName.asString(),
                explicit = explicit.groupBy({ (directive, name) -> directive.aliasName ?: name.substringAfterLast('.') }, { it.second }),
                wildcards = wildcards.map { it.second },
            )
        }

        private fun String.isIn(packageName: String): Boolean = startsWith("$packageName.")
    }
}
