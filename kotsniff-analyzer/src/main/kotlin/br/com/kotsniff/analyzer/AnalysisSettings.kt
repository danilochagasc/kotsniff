package br.com.kotsniff.analyzer

import br.com.kotsniff.analyzer.utils.NumericLiterals
import br.com.kotsniff.core.enums.Severity
import br.com.kotsniff.core.enums.TestSmell

/**
 * User-facing configuration for a single analysis run.
 *
 * @property disabledRules Rules that should not run.
 * @property reportDelay Whether `delay(...)` calls are analysed by `SLEEPY_TEST`. Enabled by default:
 *   each wait is classified, so delays that only simulate a slow operation are excluded.
 * @property allowedNumbers The effective allowlist of numeric literals reported
 *   as *not* magic. Defaults to [NumericLiterals.DEFAULT_ALLOWED]. The CLI
 *   composes it by adding user-provided values (`--allowed-number` / config) to
 *   the defaults.
 * @property severityOverrides Per-rule severity overrides. Rules absent from the
 *   map keep their [TestSmell.defaultSeverity].
 * @property assertionFunctions Additional functions that make assertions, by simple name
 *   (`checkThat`) or qualified name (`com.acme.testing.checkThat`). Meant for libraries whose
 *   sources are not analysed.
 */
data class AnalysisSettings(
    val disabledRules: Set<TestSmell> = emptySet(),
    val reportDelay: Boolean = true,
    val allowedNumbers: Set<String> = NumericLiterals.DEFAULT_ALLOWED,
    val severityOverrides: Map<TestSmell, Severity> = emptyMap(),
    val assertionFunctions: Set<String> = emptySet(),
)
