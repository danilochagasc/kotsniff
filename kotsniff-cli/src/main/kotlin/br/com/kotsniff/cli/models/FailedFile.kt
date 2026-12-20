package br.com.kotsniff.cli.models

import kotlinx.serialization.Serializable

/**
 * A file that could not be analysed.
 *
 * @property filePath Path relative to the scanned root.
 * @property reason Human-readable cause (syntax error, I/O error, ...).
 * @property line Line of the syntax error, 1-based; `null` for other causes.
 * @property message Message of the Kotlin parser; `null` for other causes.
 */
@Serializable
data class FailedFile(
    val filePath: String,
    val reason: String,
    val line: Int? = null,
    val message: String? = null,
) {
    /** The cause with everything known about it, in one sentence. */
    fun describe(): String = reason + (if (line == null) "" else " at line $line") + (if (message == null) "" else ": $message")
}
