package br.com.kotsniff.analyzer.detectors.scope

import br.com.kotsniff.analyzer.AnalysisSettings
import br.com.kotsniff.analyzer.KotSniffEngine
import br.com.kotsniff.core.enums.TestSmell
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Verifies that diagnostics stay within the intended leaf-test scope.
 */
class DetectorScopeTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun count(
            code: String,
            rule: TestSmell,
            settings: AnalysisSettings = AnalysisSettings(),
        ): Int = KotSniffEngine.createDefault(settings).analyze(code, "Test.kt").count { it.ruleId == rule }

        test("a WordSpec container is not treated as a leaf (no literal is reported twice)") {
            val code =
                """
                class W : WordSpec({
                    "container" should {
                        "a" { 1 shouldBe 1 }
                        "b" { 2 shouldBe 2 }
                        "c" { 3 shouldBe 3 }
                        "d" { 4 shouldBe 4 }
                    }
                })
                """.trimIndent()
            count(code, TestSmell.MAGIC_NUMBER_TEST) shouldBe 4
        }

        test("a WordSpec container does not compare assertions across sibling leaves") {
            val code =
                """
                class W : WordSpec({
                    "container" should {
                        "a" { value() shouldBe 1 }
                        "b" { value() shouldBe 1 }
                    }
                })
                """.trimIndent()
            count(code, TestSmell.DUPLICATE_ASSERT) shouldBe 0
        }

        test("two sibling tests with different assertions are analyzed independently") {
            val code =
                """
                class S : FunSpec({
                    test("a") { 1 shouldBe 1 }
                    test("b") { 2 shouldBe 2 }
                })
                """.trimIndent()
            count(code, TestSmell.DUPLICATE_ASSERT) shouldBe 0
        }

        test("a nested container does not leak; the offending leaf is reported once") {
            val code =
                """
                class S : FunSpec({
                    context("c") {
                        test("empty handed") {
                            val a = 1
                        }
                        test("few") { 1 shouldBe 1 }
                    }
                })
                """.trimIndent()
            count(code, TestSmell.UNKNOWN_TEST) shouldBe 1
        }

        test("assertions inside assertSoftly count as assertions of the test") {
            val code =
                """
                class S : FunSpec({
                    test("soft") {
                        assertSoftly {
                            1 shouldBe 1
                            2 shouldBe 2
                            3 shouldBe 3
                            4 shouldBe 4
                        }
                    }
                })
                """.trimIndent()
            count(code, TestSmell.UNKNOWN_TEST) shouldBe 0
        }

        test("delay(...) is analysed by default and can be turned off") {
            val code =
                """
                class S : FunSpec({
                    test("d") {
                        delay(10)
                        1 shouldBe 1
                    }
                })
                """.trimIndent()
            count(code, TestSmell.SLEEPY_TEST) shouldBe 1
            count(code, TestSmell.SLEEPY_TEST, AnalysisSettings(reportDelay = false)) shouldBe 0
        }

        test("a helper that is not declared in the analysed code still reports Unknown Test (documented limitation)") {
            val code =
                """
                class S : FunSpec({
                    test("helper") {
                        val a = compute()
                        assertResult(a)
                    }
                })
                """.trimIndent()
            count(code, TestSmell.UNKNOWN_TEST) shouldBe 1
        }

        test("engine default is unchanged by the shared assertion policy (smoke)") {
            val code =
                """
                class S : StringSpec({
                    "no assertion" { val a = 1 }
                })
                """.trimIndent()
            engine.analyze(code, "Test.kt").map { it.ruleId } shouldBe listOf(TestSmell.UNKNOWN_TEST)
        }
    })
