package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.ExclusionReason.DIFFERENT_SCOPE
import br.com.kotsniff.core.enums.ExclusionReason.RESOURCE_CLEANUP_ONLY
import br.com.kotsniff.core.enums.ExclusionReason.VALUE_PRODUCING_CONDITIONAL
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.enums.TestSmell.DUPLICATE_ASSERT
import br.com.kotsniff.core.enums.TestSmell.IGNORED_TEST
import br.com.kotsniff.core.enums.TestSmell.MAGIC_NUMBER_TEST
import br.com.kotsniff.core.enums.TestSmell.SLEEPY_TEST
import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The problems confirmed by probing version 0.2.0, one row each. The ids (P01…) only name the
 * rows; P21 and P23 were never used. Every row states the complete set of rules reported for the
 * snippet and of exclusions, so a fix cannot trade one wrong answer for another.
 */
class ConfirmedProblemsTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun funSpec(body: String) = "class S : FunSpec({\n$body\n})"

        fun stringSpec(body: String) = "class S : StringSpec({\n$body\n})"

        data class Row(
            val id: String,
            val code: String,
            val expected: Set<TestSmell>,
            val excluded: Set<ExclusionReason> = emptySet(),
        )

        listOf(
            Row(
                "P01 logger.error is not an assertion",
                funSpec("""test("a") { service.run(); logger.error("boom") }"""),
                setOf(UNKNOWN_TEST),
            ),
            Row("P02 error() is not an assertion", funSpec("""test("a") { service.run() ?: error("missing") }"""), setOf(UNKNOWN_TEST)),
            Row("P03 a domain verify is not a verification", funSpec("""test("a") { signature.verify(payload) }"""), setOf(UNKNOWN_TEST)),
            Row(
                "P04 test().config() is a test",
                funSpec("""test("a").config(enabled = true) { Thread.sleep(500) }"""),
                setOf(SLEEPY_TEST, UNKNOWN_TEST),
            ),
            Row(
                "P05 enabled = false is an ignored test",
                stringSpec(""""a".config(enabled = false) { x shouldBe 42 }"""),
                setOf(IGNORED_TEST, MAGIC_NUMBER_TEST),
            ),
            Row(
                "P06 withData is a test",
                funSpec("""context("c") { withData(1, 2) { n -> Thread.sleep(500) } }"""),
                setOf(SLEEPY_TEST, UNKNOWN_TEST),
            ),
            Row(
                "P07 test factories hold tests",
                """fun common() = funSpec { test("a") { Thread.sleep(500) } }""",
                setOf(SLEEPY_TEST, UNKNOWN_TEST),
            ),
            Row("P08 F is a hexadecimal digit", funSpec("""test("a") { x shouldBe 0xF }"""), setOf(MAGIC_NUMBER_TEST)),
            Row("P09 1.0 equals the allowed 1", funSpec("""test("a") { y shouldBe 1.0 }"""), emptySet()),
            Row("P10 AssertJ chains assert", funSpec("""test("a") { assertThat(x).isEqualTo(y) }"""), emptySet()),
            Row("P11 assertIs asserts", funSpec("""test("a") { assertIs<String>(x) }"""), emptySet()),
            Row(
                "P12 a boolean property asserts",
                stringSpec(""""a" { forAll<String, String> { a, b -> (a + b).length == a.length + b.length } }"""),
                emptySet(),
            ),
            Row(
                "P13 a stubbed answer is a value",
                funSpec("""test("a") { every { m.f(any()) } answers { if (c) "a" else "b" }; x shouldBe y }"""),
                emptySet(),
                setOf(VALUE_PRODUCING_CONDITIONAL),
            ),
            Row(
                "P14 duplicates inside assertSoftly",
                funSpec("test(\"a\") { assertSoftly {\n x shouldBe y\n x shouldBe y\n } }"),
                setOf(DUPLICATE_ASSERT),
            ),
            Row(
                "P15 try/finally is cleanup",
                funSpec("""test("a") { try { x shouldBe y } finally { close() } }"""),
                emptySet(),
                setOf(RESOURCE_CLEANUP_ONLY),
            ),
            Row("P16 TimeUnit.sleep sleeps", funSpec("""test("a") { TimeUnit.SECONDS.sleep(1); x shouldBe y }"""), setOf(SLEEPY_TEST)),
            Row(
                "P17 qualified Thread.sleep sleeps",
                funSpec("""test("a") { java.lang.Thread.sleep(10); x shouldBe y }"""),
                setOf(SLEEPY_TEST),
            ),
            Row(
                "P18 virtual time is still reported",
                funSpec("""test("a") { runTest { delay(1000) }; x shouldBe y }"""),
                setOf(SLEEPY_TEST),
            ),
            Row(
                "P19 different receivers are not duplicates",
                funSpec("test(\"a\") {\n with(a) { n shouldBe y }\n with(b) { n shouldBe y }\n }"),
                emptySet(),
                setOf(DIFFERENT_SCOPE),
            ),
            Row(
                "P20 a consuming assertion is kept",
                funSpec("test(\"a\") {\n it.next() shouldBe y\n it.next() shouldBe y\n }"),
                setOf(DUPLICATE_ASSERT),
            ),
            Row("P22 kotlin.test expect asserts", funSpec("""test("a") { expect(y) { sut.run() } }"""), emptySet()),
            Row(
                "P25 a conditional value is not test logic",
                funSpec("""test("a") { val r = xs.map { if (c) a else b }; r shouldBe y }"""),
                emptySet(),
                setOf(VALUE_PRODUCING_CONDITIONAL),
            ),
            Row("P26 JUnit assertThrows asserts", funSpec("""test("a") { assertThrows<Foo> { sut.run() } }"""), emptySet()),
        ).forEach { row ->
            test(row.id) {
                val result = engine.analyzeDetailed(row.code, "S.kt")
                result.diagnostics.map { it.ruleId }.toSet() shouldBe row.expected
                result.excluded.map { it.reason }.toSet() shouldBe row.excluded
            }
        }

        test("P18 virtual time is recorded") {
            val sleepy = engine.analyze(funSpec("""test("a") { runTest { delay(1000) }; x shouldBe y }"""), "S.kt").single()
            sleepy.metadata["virtualTime"] shouldBe "true"
        }

        test("P20 the doubt about a consuming assertion is recorded") {
            val duplicate = engine.analyze(funSpec("test(\"a\") {\n it.next() shouldBe y\n it.next() shouldBe y\n }"), "S.kt").single()
            duplicate.metadata["requiresConfirmation"] shouldBe "true"
        }

        test("P24 a base class in another file makes a specification") {
            val child = SourceFile("src/test/kotlin/A.kt", """class A : IntegrationBase({ test("a") { Thread.sleep(5) } })""")
            val base =
                SourceFile("src/test/kotlin/IntegrationBase.kt", "abstract class IntegrationBase(body: FunSpec.() -> Unit) : FunSpec(body)")

            engine.analyzeProject(listOf(child)).single().blocks shouldBe emptyList()
            val (result) = engine.analyzeProject(listOf(child, base))
            result.diagnostics.map { it.ruleId }.toSet() shouldBe setOf(SLEEPY_TEST, UNKNOWN_TEST)
            result.blocks.single().style shouldBe "FunSpec"
        }
    })
