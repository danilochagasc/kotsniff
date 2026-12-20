package br.com.kotsniff.analyzer.visitors

import br.com.kotsniff.core.models.TestBlockInfo
import org.jetbrains.kotlin.psi.KtElement

/**
 * Represents a Kotest block found during AST traversal.
 *
 * @property name The display name of the block (e.g., the string passed to `test("...")` or `"..." { }`).
 * @property body The lambda or function body with the code of the block; the class itself for a specification.
 * @property originalExpression The whole declaration, including `.config(...)`, used for locating the block.
 * @property isTerminal Whether this block is a leaf test (as opposed to a container or a specification).
 * @property info Identity of the block in the reports.
 * @property enablement Whether the block *itself* is disabled; [TestBlockInfo.disabledBy] also considers its parents.
 * @property isBodyAvailable Whether [body] is the code of the block. Otherwise it is the expression given in its
 *   place (`test("name", body)`), which the analysis does not follow.
 * @property hasVirtualTime Whether `coroutineTestScope` is in effect, so that `delay` uses a virtual clock.
 */
data class KotestBlock(
    val name: String,
    val body: KtElement,
    val originalExpression: KtElement,
    val isTerminal: Boolean,
    val info: TestBlockInfo,
    val enablement: Enablement = Enablement.Enabled,
    val hasVirtualTime: Boolean = false,
    val isBodyAvailable: Boolean = true,
)

/** Whether a declaration disables its own block. */
sealed interface Enablement {
    data object Enabled : Enablement

    /**
     * The block never runs.
     *
     * @property evidence The element that disables it, or `null` for the declaration itself.
     * @property mechanism Short description, e.g. `the '!' prefix`.
     */
    data class Disabled(
        val evidence: KtElement?,
        val mechanism: String,
    ) : Enablement

    /** The block runs depending on a condition evaluated at run time. */
    data class Conditional(
        val evidence: KtElement,
        val mechanism: String,
    ) : Enablement
}
