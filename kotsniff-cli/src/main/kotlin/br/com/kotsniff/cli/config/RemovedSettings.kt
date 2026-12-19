package br.com.kotsniff.cli.config

/**
 * Settings that existed until version 0.2.0 and are still accepted, with a warning, so that an old
 * `kotsniff.json` keeps working. The Assertion Roulette rule counted assertions, which is not the
 * smell: it is about not knowing which assertion failed, and Kotest reports that.
 */
internal object RemovedSettings {
    private const val MAX_ASSERTIONS = "maxAssertions"
    private val ROULETTE_IDS = setOf("ASSERTION_ROULETTE", "ASSERTION ROULETTE", "ASSERTION-ROULETTE")

    fun isRemovedRule(id: String): Boolean = id.trim().uppercase() in ROULETTE_IDS

    /** Warning for a configuration whose top-level keys are [keys], or `null`. */
    fun warningForKeys(keys: Set<String>): String? =
        if (MAX_ASSERTIONS in keys) {
            "The setting '$MAX_ASSERTIONS' was removed in version 0.3.0, with the Assertion Roulette rule; it is ignored."
        } else {
            null
        }

    fun warningForRule(
        id: String,
        source: String,
    ): String = "The rule '$id' ($source) was removed in version 0.3.0; it is ignored."
}
