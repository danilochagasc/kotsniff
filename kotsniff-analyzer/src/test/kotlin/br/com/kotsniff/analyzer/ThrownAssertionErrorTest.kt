package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/** Throwing an AssertionError fails the test as `fail()` does, so it is an assertion. */
class ThrownAssertionErrorTest :
    FunSpec({
        fun analyze(
            body: String,
            import: String = "io.kotest.core.spec.style.FunSpec",
            declarations: String = "",
        ): FileAnalysisResult {
            val code = "import $import\n$declarations\nclass S : FunSpec({ test(\"a\") { $body } })"
            return KotSniffEngine.createDefault().analyzeDetailed(code, "S.kt")
        }

        fun rules(
            body: String,
            import: String = "io.kotest.core.spec.style.FunSpec",
        ): List<TestSmell> = analyze(body, import).diagnostics.map { it.ruleId }

        test("throwing an AssertionError is an assertion") {
            rules("run()\nthrow AssertionError(\"x\")").shouldBeEmpty()
            rules("run()\nthrow failure(\"x\")", "io.kotest.assertions.failure").shouldBeEmpty()
            rules("try { run()\nthrow AssertionError(\"x\") } catch (e: Foo) { }") shouldContainExactly listOf(TestSmell.EXCEPTION_HANDLING)
        }

        test("any other exception, or one that is only created, is not an assertion") {
            rules("throw IllegalStateException(\"x\")") shouldContainExactly listOf(TestSmell.UNKNOWN_TEST)
            rules("AssertionError(\"x\")") shouldContainExactly listOf(TestSmell.UNKNOWN_TEST)
            rules("throw AssertionError(\"x\")", "com.acme.AssertionError") shouldContainExactly listOf(TestSmell.UNKNOWN_TEST)
            rules("throw failure(\"x\")", "com.acme.failure") shouldContainExactly listOf(TestSmell.UNKNOWN_TEST)
        }

        test("a helper that throws an AssertionError asserts") {
            val helper = "fun check(x: Int) { if (x > 1) throw AssertionError(\"x\") }"
            val result = analyze("check(run())", declarations = helper)
            result.diagnostics.shouldBeEmpty()
            result.excluded.map { it.reason } shouldContainExactly listOf(ExclusionReason.ASSERTION_IN_HELPER)
            result.excluded.single().metadata["assertionMayNotRun"] shouldBe "true"
        }

        test("a thrown AssertionError does not change the state between other assertions") {
            rules("x shouldBe y\nif (z) throw AssertionError(\"x\")\nx shouldBe y") shouldContainExactly
                listOf(TestSmell.CONDITIONAL_TEST_LOGIC, TestSmell.DUPLICATE_ASSERT)
        }
    })
