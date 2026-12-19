package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** A test is unknown exactly when nothing in it is recognised as an assertion. */
class AssertionRecognitionTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun asserts(
            body: String,
            vararg imports: String,
        ): Boolean {
            val header = imports.joinToString("\n") { "import $it" }
            return engine.analyze("$header\nclass S : FunSpec({ test(\"a\") {\n$body\n} })", "S.kt").none { it.ruleId == UNKNOWN_TEST }
        }

        listOf(
            "x shouldBe y",
            "x.shouldBe(y)",
            "x?.shouldNotBeNull()",
            "x should beEmpty()",
            "xs.forEach { it shouldBe 1 }",
            "shouldThrow<Foo> { run() }",
            "shouldNotThrowAny { run() }",
            "assert(x == y)",
            "assertTrue(x)",
            "assertEquals(1, x)",
            "kotlin.test.assertEquals(1, x)",
            "assertContains(xs, x)",
            "assertIsNot<String>(x)",
            "assertFailsWith<Foo> { run() }",
            "expect(1) { run() }",
            "fail(\"not reached\")",
            "Assertions.assertThrows(Foo::class.java) { run() }",
            "org.junit.jupiter.api.Assertions.assertEquals(1, x)",
            "assertInstanceOf(Foo::class.java, x)",
            "assertTimeout(limit) { run() }",
            "assertAll({ assertEquals(1, x) }, { assertEquals(2, y) })",
            "assertThatThrownBy { run() }",
            "assertThat(x).describedAs(\"total\").isEqualTo(1)",
            "softly.assertThat(x).isTrue()",
            "assertThat(x, equalTo(1))",
            "assertThatThrownBy { run() }.isInstanceOf(Foo::class.java)",
            "expectThat(x) { isEqualTo(1) }",
            "verify { repo.save(any()) }",
            "coVerify(exactly = 1) { repo.save(any()) }",
            "verifyCount { 2 * { repo.save(any()) } }",
            "io.mockk.verify { repo.save(any()) }",
            "confirmVerified(repo)",
            "checkAll<Int> { it shouldBe it }",
            "xs.forAll { it shouldBe 1 }",
            "withClue(\"x\") { x shouldBe 1 }",
            "eventually(5.seconds) { x shouldBe 1 }",
            "forAll<Int> { it + 0 == it }",
        ).forEach { body -> test("asserts: $body") { asserts(body) shouldBe true } }

        listOf(
            "logger.error(\"boom\")",
            "error(\"boom\")",
            "validator.verify(x)",
            "verify(x)",
            "result.fail()",
            "mock.expect(1) { run() }",
            "checker.assert(x)",
            "shouldRetry()",
            "shouldering(x)",
            "cart.shoulder()",
            "assertThat(x)",
            "assertThat(x).describedAs(\"total\")",
            "assertThatCode { run() }",
            "every { repo.save(any()) } returns Unit",
            "assertSoftly { run() }",
            "withClue(\"x\") { run() }",
            "checkAll<Int> { run(it) }",
            "xs.forAll { run(it) }",
            "eventually(5.seconds) { run() }",
            "assertAll({ run() })",
            "until(x)",
            "then(x).isEqualTo(1)",
            "check(x)",
            "require(x)",
        ).forEach { body -> test("does not assert: $body") { asserts(body) shouldBe false } }

        test("an import from another library changes the meaning of a known name") {
            asserts("verify { run() }", "com.acme.verify") shouldBe false
            asserts("assertEquals(1, x)", "com.acme.assertEquals") shouldBe false
            asserts("assertThat(x).isEqualTo(1)", "com.google.common.truth.Truth.assertThat") shouldBe true
        }

        test("an import alias keeps the meaning of the function") {
            asserts("verifyMock { repo.save(any()) }", "io.mockk.verify as verifyMock") shouldBe true
            asserts("x mustBe y", "io.kotest.matchers.shouldBe as mustBe") shouldBe true
        }

        test("common names count only with the import of the library") {
            asserts("until(5.seconds) { done }", "io.kotest.assertions.nondeterministic.until") shouldBe true
            asserts("then(x).isEqualTo(1)", "org.assertj.core.api.BDDAssertions.then") shouldBe true
            asserts("verify(repo).save(x)", "org.mockito.kotlin.verify") shouldBe true
        }

        test("an imported matcher may use an implicit receiver") {
            asserts("with(x) { shouldNotBeNull() }", "io.kotest.matchers.nulls.shouldNotBeNull") shouldBe true
        }

        test("forAll verifies its result only when it is a property") {
            asserts("forAll(row(1, 2)) { a, b -> run(a, b) }") shouldBe false
            asserts("forAll(row(1, 2)) { a, b -> a shouldBe b }") shouldBe true
            asserts("forAll(rows) { a, b -> run(a, b) }", "io.kotest.data.forAll") shouldBe false
            asserts("Arb.int().forAll { it == it }", "io.kotest.property.forAll") shouldBe true
            asserts("xs.forAll { it == 1 }", "io.kotest.property.forAll", "io.kotest.inspectors.forAll") shouldBe false
        }

        test("AnnotationSpec declares an expected exception in the annotation") {
            fun count(annotation: String) =
                engine.analyze("class S : AnnotationSpec() { $annotation fun a() { run() } }", "S.kt").count { it.ruleId == UNKNOWN_TEST }
            count("@Test") shouldBe 1
            count("@Test(expected = Foo::class)") shouldBe 0
        }
    })
