package br.com.kotsniff.core.models

import kotlinx.serialization.Serializable

/** What a [TestBlockInfo] stands for. */
@Serializable
enum class BlockKind {
    /** A leaf test: the unit the smells are measured on. */
    TEST,

    /** A block that only groups other blocks (`context`, `describe`, `"x" - { }`, …). */
    CONTAINER,

    /** A whole specification, for findings that concern it (e.g. `@Ignored` on the class). */
    SPEC,
}

/** Which level disables a block. */
@Serializable
enum class DisabledBy {
    SELF,
    CONTAINER,
    SPEC,
}

/**
 * Identifies the test block a finding belongs to.
 *
 * @property id Identifier that is unique within a report and stable between runs on the same
 *   sources: `path::spec::container > … > name`, followed by `#n` for the n-th block with the
 *   same path and name. It does not depend on line numbers, so edits elsewhere in the file keep it.
 * @property name Display name as written in the source (interpolations are not evaluated).
 * @property containers Names of the enclosing containers, outermost first.
 * @property spec Qualified name of the specification class, or of the declaration holding a test factory.
 * @property style Kotest style (`FunSpec`, `StringSpec`, …), or `null` when it could not be determined.
 * @property disabledBy Level that unconditionally disables the block, or `null` when it is enabled.
 */
@Serializable
data class TestBlockInfo(
    val id: String,
    val name: String,
    val kind: BlockKind,
    val containers: List<String> = emptyList(),
    val spec: String,
    val style: String? = null,
    val filePath: String,
    val line: Int,
    val endLine: Int,
    val disabledBy: DisabledBy? = null,
)
