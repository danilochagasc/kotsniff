package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.visitors.Enablement
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell.IGNORED_TEST
import br.com.kotsniff.core.models.BlockKind
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate

/**
 * Detects tests, containers and specifications that never run:
 *
 * 1. `@Ignored`, `@Ignore` or `@Disabled` on the specification or on an AnnotationSpec method;
 * 2. a name that starts with `!`, e.g. `test("!disabled") { }`;
 * 3. the functions with an `x` prefix: `xtest`, `xdescribe`, `xit`, …;
 * 4. the literal `enabled = false` in the configuration of a test or container, or in the default
 *    configuration of the specification.
 *
 * The block that is disabled is reported once; the blocks inside it are not. A block whose execution
 * depends on a condition (`enabledIf`, `@EnabledIf`, `enabled = expression`) is not ignored and is
 * excluded with [ExclusionReason.CONDITIONAL_EXECUTION].
 */
class IgnoredTestDetector : TestSmellDetector {
    override val id = IGNORED_TEST

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection =
        when (val enablement = testBlock.enablement) {
            is Enablement.Enabled -> Detection.NONE
            is Enablement.Disabled -> Detection(diagnostics = listOf(diagnostic(testBlock, enablement, context)))
            is Enablement.Conditional -> Detection(excluded = listOf(exclusion(testBlock, enablement, context)))
        }

    private fun diagnostic(
        testBlock: KotestBlock,
        enablement: Enablement.Disabled,
        context: DetectionContext,
    ): Diagnostic {
        // Settings and annotations are precise places; a prefix concerns the whole declaration.
        val evidence = enablement.evidence ?: testBlock.originalExpression
        return Diagnostic.of(
            IGNORED_TEST,
            evidence.toCodeLocation(context.filePath),
            evidence.text,
            message = "${testBlock.label()} is disabled by ${enablement.mechanism}.",
            suggestion = "Re-enable the test if it should run, or remove it if obsolete.",
            metadata = mapOf("mechanism" to enablement.mechanism, "level" to testBlock.info.kind.name),
        )
    }

    private fun exclusion(
        testBlock: KotestBlock,
        enablement: Enablement.Conditional,
        context: DetectionContext,
    ) = ExcludedCandidate(
        ruleId = IGNORED_TEST,
        reason = ExclusionReason.CONDITIONAL_EXECUTION,
        explanation = "${testBlock.label()} runs depending on ${enablement.mechanism}.",
        location = enablement.evidence.toCodeLocation(context.filePath),
        codeSnippet = enablement.evidence.text,
        metadata = mapOf("mechanism" to enablement.mechanism, "level" to testBlock.info.kind.name),
    )

    private fun KotestBlock.label(): String =
        when (info.kind) {
            BlockKind.SPEC -> "The whole specification '$name'"
            BlockKind.CONTAINER -> "Container '$name'"
            BlockKind.TEST -> "Test '$name'"
        }
}
