package br.com.kotsniff.analyzer.utils

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Interprets Kotlin numeric literals by **value**, so that `1`, `1L`, `1.0`, `1u` and `0x1` are equal.
 *
 * A suffix is removed only where the Kotlin grammar allows it: `F` is a digit in `0xF` and a type
 * suffix in `1F`. Values have arbitrary precision, so literals beyond `Long` are also read.
 */
object NumericLiterals {
    /**
     * Literals that are considered self-explanatory and thus not "magic".
     *
     * It is the list that Checkstyle (`MagicNumber.ignoreNumbers`) and detekt (`MagicNumber`) ignore by
     * default, taken as a whole so that no value depends on a choice of ours.
     */
    val DEFAULT_ALLOWED: Set<String> = setOf("-1", "0", "1", "2")

    private val HEXADECIMAL = Regex("0[xX]([0-9a-fA-F]+)[uU]?L?")
    private val BINARY = Regex("0[bB]([01]+)[uU]?L?")
    private val INTEGER = Regex("(\\d+)[uU]?L?")

    /** The largest exponent of a `Double` has three digits. The limit keeps absurd values from exhausting the memory. */
    private val REAL = Regex("((?:\\d+(?:\\.\\d+)?|\\.\\d+)(?:[eE][+-]?\\d{1,4})?)[fF]?")

    private const val HEXADECIMAL_RADIX = 16
    private const val BINARY_RADIX = 2
    private const val DECIMAL_RADIX = 10

    /** Magnitude of a literal without sign, or `null` when [text] is not a numeric literal. */
    fun valueOf(text: String): BigDecimal? {
        val digits = text.replace("_", "")
        HEXADECIMAL.matchEntire(digits)?.let { return integer(it.groupValues[1], HEXADECIMAL_RADIX) }
        BINARY.matchEntire(digits)?.let { return integer(it.groupValues[1], BINARY_RADIX) }
        INTEGER.matchEntire(digits)?.let { return integer(it.groupValues[1], DECIMAL_RADIX) }
        return REAL.matchEntire(digits)?.let { canonical(BigDecimal(it.groupValues[1])) }
    }

    /** Same as [valueOf], for a text that may start with a minus sign (as in the configuration). */
    fun signedValueOf(text: String): BigDecimal? {
        val trimmed = text.trim()
        return if (trimmed.startsWith("-")) valueOf(trimmed.drop(1).trim())?.negate() else valueOf(trimmed)
    }

    private fun integer(
        digits: String,
        radix: Int,
    ): BigDecimal = canonical(BigDecimal(BigInteger(digits, radix)))

    /** One representation per value, because the equality of [BigDecimal] also compares the scale. */
    private fun canonical(value: BigDecimal): BigDecimal = if (value.signum() == 0) BigDecimal.ZERO else value.stripTrailingZeros()
}
