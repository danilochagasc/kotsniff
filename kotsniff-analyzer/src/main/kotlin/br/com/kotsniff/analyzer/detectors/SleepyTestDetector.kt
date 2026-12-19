package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.flow.FlowVerdict
import br.com.kotsniff.analyzer.flow.Runner
import br.com.kotsniff.analyzer.index.CallSites
import br.com.kotsniff.analyzer.utils.ancestorsWithin
import br.com.kotsniff.analyzer.utils.calleeName
import br.com.kotsniff.analyzer.utils.dottedName
import br.com.kotsniff.analyzer.utils.explicitReceiver
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.utils.withReceiver
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.analyzer.vocabulary.CallCatalog
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell.SLEEPY_TEST
import br.com.kotsniff.core.models.Diagnostic
import br.com.kotsniff.core.models.ExcludedCandidate
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Detects tests that wait for a fixed time.
 *
 * Recognised waits: `Thread.sleep`, `TimeUnit.X.sleep` and, unless [reportDelay] is off, `delay` of
 * kotlinx.coroutines. Each one is classified by who waits (see
 * [br.com.kotsniff.analyzer.flow.ExecutionFlow]):
 *
 * - **synchronization**: the test itself waits, hoping that something has happened;
 * - **simulation**: the wait is in a function or double given to the code under test, to imitate a slow
 *   operation. The test does not wait, so it is excluded ([ExclusionReason.SIMULATED_DURATION]);
 * - **undetermined**: the structure does not tell, e.g. inside `launch`. It is reported.
 */
class SleepyTestDetector(
    private val reportDelay: Boolean = true,
) : TestSmellDetector {
    override val id = SLEEPY_TEST

    private enum class Mechanism(
        val label: String,
        val suggestion: String,
    ) {
        THREAD_SLEEP("Thread.sleep", "Await the condition (e.g. eventually) instead of sleeping for a fixed time."),
        TIME_UNIT_SLEEP("TimeUnit.sleep", "Await the condition (e.g. eventually) instead of sleeping for a fixed time."),
        COROUTINE_DELAY("delay", "Await the condition (e.g. eventually) or use virtual time (runTest)."),
    }

    private class Wait(
        val call: KtCallExpression,
        val mechanism: Mechanism,
        val verdict: FlowVerdict,
    )

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection {
        if (!testBlock.isTerminal) return Detection.NONE
        val waits =
            testBlock.body.collectDescendantsOfType<KtCallExpression>().mapNotNull { call ->
                mechanismOf(call, context)?.let { Wait(call, it, context.flow.runnerOf(call, testBlock.body)) }
            }
        val (simulated, reported) = waits.partition { it.verdict.runner == Runner.SUPPLIED }
        return Detection(
            diagnostics = reported.map { diagnostic(it, testBlock, context) },
            excluded = simulated.map { exclusion(it, context) },
        )
    }

    private fun mechanismOf(
        call: KtCallExpression,
        context: DetectionContext,
    ): Mechanism? {
        val name = call.calleeName() ?: return null
        val receiver = call.explicitReceiver()
        val owner = receiver?.dottedName()
        return when {
            receiver == null && context.file.imports.originsOf(name) == listOf("$THREAD.sleep") -> Mechanism.THREAD_SLEEP
            receiver == null && isDelay(call, name, context) -> Mechanism.COROUTINE_DELAY
            owner == null -> null
            name == "sleep" && isThread(owner, context) -> Mechanism.THREAD_SLEEP
            name == "sleep" && isTimeUnit(owner, context) -> Mechanism.TIME_UNIT_SLEEP
            name == "delay" && owner == COROUTINES -> Mechanism.COROUTINE_DELAY
            else -> null
        }.takeUnless { it == Mechanism.COROUTINE_DELAY && !reportDelay }
    }

    /** `java.lang.Thread`, unless the file or the project gives another meaning to `Thread`. */
    private fun isThread(
        owner: String,
        context: DetectionContext,
    ): Boolean {
        val isImplicit = owner == "Thread" && context.file.imports.mayComeFrom(owner, setOf("java.lang"))
        return owner == THREAD || (isImplicit && context.index.findClass(owner, context.file) == null)
    }

    /** `TimeUnit.SECONDS`, qualified or not, or `SECONDS` imported from the enum. */
    private fun isTimeUnit(
        owner: String,
        context: DetectionContext,
    ): Boolean {
        val imports = context.file.imports
        val constant = owner.substringAfterLast('.')
        if (imports.originalName(constant) !in TIME_UNITS) return false
        return when (val type = owner.substringBeforeLast('.', "")) {
            "" -> imports.isImportedFrom(constant, setOf(TIME_UNIT)) || imports.hasWildcardFrom(setOf(TIME_UNIT))
            else -> type == TIME_UNIT || (type == "TimeUnit" && imports.mayComeFrom(type, setOf("java.util.concurrent")))
        }
    }

    private fun isDelay(
        call: KtCallExpression,
        name: String,
        context: DetectionContext,
    ): Boolean {
        val imports = context.file.imports
        val mayBeCoroutines = imports.originalName(name) == "delay" && imports.mayComeFrom(name, setOf(COROUTINES))
        return mayBeCoroutines && CallSites.of(call)?.let { context.index.resolve(it, context.file).isEmpty() } == true
    }

    /** Whether `delay` advances a virtual clock: the innermost function that chooses a clock decides. */
    private fun hasVirtualTime(
        call: KtCallExpression,
        testBlock: KotestBlock,
    ): Boolean =
        call
            .ancestorsWithin(testBlock.body)
            .filterIsInstance<KtCallExpression>()
            .firstNotNullOfOrNull(::clockOf) ?: testBlock.hasVirtualTime

    /** `true` for a virtual clock, `false` for the real one and `null` when [function] keeps the current one. */
    private fun clockOf(function: KtCallExpression): Boolean? {
        val name = function.calleeName()
        val usesDispatcher =
            function.valueArgumentList
                ?.arguments
                .orEmpty()
                .any { it.text.contains(REAL_DISPATCHERS) }
        return when {
            name in CallCatalog.VIRTUAL_TIME -> true
            name == "runBlocking" || (name in CallCatalog.DISPATCHER_CHANGING && usesDispatcher) -> false
            else -> null
        }
    }

    private fun diagnostic(
        wait: Wait,
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Diagnostic {
        val isDelay = wait.mechanism == Mechanism.COROUTINE_DELAY
        val isVirtual = isDelay && hasVirtualTime(wait.call, testBlock)
        val isSynchronization = wait.verdict.runner == Runner.TEST
        val expression = wait.call.withReceiver()
        return Diagnostic.of(
            SLEEPY_TEST,
            expression.toCodeLocation(context.filePath),
            expression.text,
            message = "Test waits for a fixed time with ${wait.mechanism.label}(...)${if (isVirtual) " (virtual time)" else ""}.",
            suggestion = wait.mechanism.suggestion,
            metadata =
                buildMap {
                    put("mechanism", wait.mechanism.label)
                    put("purpose", if (isSynchronization) "SYNCHRONIZATION" else "UNDETERMINED")
                    if (!isSynchronization) wait.verdict.because?.let { put("runBy", it) }
                    if (isDelay) put("virtualTime", isVirtual.toString())
                },
        )
    }

    private fun exclusion(
        wait: Wait,
        context: DetectionContext,
    ): ExcludedCandidate {
        val expression = wait.call.withReceiver()
        return ExcludedCandidate(
            ruleId = SLEEPY_TEST,
            reason = ExclusionReason.SIMULATED_DURATION,
            explanation = "The wait is in code run by '${wait.verdict.because}', not by the test: it imitates a slow operation.",
            location = expression.toCodeLocation(context.filePath),
            codeSnippet = expression.text,
            metadata =
                mapOf(
                    "mechanism" to wait.mechanism.label,
                    "purpose" to "SIMULATION",
                    "runBy" to wait.verdict.because.orEmpty(),
                ),
        )
    }

    private companion object {
        const val THREAD = "java.lang.Thread"
        const val TIME_UNIT = "java.util.concurrent.TimeUnit"
        const val COROUTINES = "kotlinx.coroutines"

        /** `Dispatchers.IO`, `Dispatchers.Default`, …: dispatchers that run on the real clock. */
        const val REAL_DISPATCHERS = "Dispatchers."

        /** The constants of `java.util.concurrent.TimeUnit`. */
        val TIME_UNITS = setOf("NANOSECONDS", "MICROSECONDS", "MILLISECONDS", "SECONDS", "MINUTES", "HOURS", "DAYS")
    }
}
