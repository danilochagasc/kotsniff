package br.com.kotsniff.cli.models

import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.CodeLocation
import br.com.kotsniff.core.models.Diagnostic
import kotlinx.serialization.Serializable

/**
 * A block with a smell: the unit of analysis. All the occurrences of the smell in the block belong to
 * the same instance.
 *
 * @property blockId Identifier of the block ([br.com.kotsniff.core.models.TestBlockInfo.id]).
 */
@Serializable
data class SmellInstance(
    val ruleId: TestSmell,
    val blockId: String,
    val occurrences: Int,
    val locations: List<CodeLocation>,
) {
    companion object {
        /** Groups [diagnostics], keeping their order. A finding without a block is its own instance. */
        fun from(diagnostics: List<Diagnostic>): List<SmellInstance> =
            diagnostics
                .groupBy { it.ruleId to (it.testBlock?.id ?: with(it.location) { "$filePath:$line:$column" }) }
                .map { (key, occurrences) -> SmellInstance(key.first, key.second, occurrences.size, occurrences.map { it.location }) }
    }
}
