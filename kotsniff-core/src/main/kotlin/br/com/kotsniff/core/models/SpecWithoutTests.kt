package br.com.kotsniff.core.models

import kotlinx.serialization.Serializable

/**
 * A specification in which no test was recognised: an empty one, one that takes its tests from another
 * declaration, or one written in a way that KotSniff does not know. Abstract classes are not listed,
 * because they do not run.
 *
 * @property spec Qualified name of the class.
 * @property style Kotest style, or `null` when it could not be determined.
 * @property testsDeclaredIn Declarations of the project used by the specification in which tests were
 *   recognised (a base class, a function with the body, a factory). Empty when there is none, which is the
 *   case worth a look.
 */
@Serializable
data class SpecWithoutTests(
    val spec: String,
    val filePath: String,
    val line: Int,
    val style: String?,
    val testsDeclaredIn: List<String> = emptyList(),
)
