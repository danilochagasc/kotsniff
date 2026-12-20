package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.enums.TestSmell.DUPLICATE_ASSERT
import br.com.kotsniff.core.enums.TestSmell.EXCEPTION_HANDLING
import br.com.kotsniff.core.enums.TestSmell.IGNORED_TEST
import br.com.kotsniff.core.enums.TestSmell.MAGIC_NUMBER_TEST
import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import br.com.kotsniff.core.models.BlockKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Kotest was called KotlinTest, with the package io.kotlintest, until version 3.4. Every name used here was
 * checked in the sources of KotlinTest 2.0.7, 3.0.6, 3.1.11, 3.2.1, 3.3.3 and 3.4.2.
 */
class KotlinTestRecognitionTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun analyze(
            body: String,
            vararg imports: String,
        ): FileAnalysisResult {
            val header = (listOf("io.kotlintest.specs.FunSpec") + imports).joinToString("\n") { "import $it" }
            return engine.analyzeDetailed("$header\nclass S : FunSpec({ test(\"a\") {\n$body\n} })", "S.kt")
        }

        fun FileAnalysisResult.count(rule: TestSmell) = diagnostics.count { it.ruleId == rule }

        /** c:name for a container and t:name for a test, in source order. */
        fun outline(code: String): List<String> =
            engine.analyzeDetailed(code, "S.kt").blocks.map { (if (it.kind == BlockKind.CONTAINER) "c:" else "t:") + it.name }

        listOf(
            "shouldThrow<Foo> { run() }" to "io.kotlintest.shouldThrow",
            "shouldThrow<Foo> { run() }" to "io.kotlintest.matchers.shouldThrow",
            "shouldThrowAny { run() }" to "io.kotlintest.shouldThrowAny",
            "shouldThrowExactlyUnit<Foo> { run() }" to "io.kotlintest.shouldThrowExactlyUnit",
            "shouldNotThrowAny { run() }" to "io.kotlintest.shouldNotThrowAny",
            "shouldFail { run() }" to "io.kotlintest.shouldFail",
            "shouldCompleteWithin(1, SECONDS) { run() }" to "io.kotlintest.matchers.concurrent.shouldCompleteWithin",
            "fail(\"x\")" to "io.kotlintest.fail",
            "fail(\"x\")" to "io.kotlintest.matchers.fail",
            "io.kotlintest.fail(\"x\")" to "io.kotlintest.shouldBe",
            "x shouldBe y" to "io.kotlintest.shouldBe",
            "with(x) { shouldBeEmpty() }" to "io.kotlintest.matchers.collections.shouldBeEmpty",
            "until(limit) { done }" to "io.kotlintest.until.until",
            "forAll<Int> { a -> a == a }" to "io.kotlintest.properties.forAll",
            "forAll({ a: Int -> a == a })" to "io.kotlintest.properties.forAll",
            "forNone(gen) { a -> a != a }" to "io.kotlintest.properties.*",
            "Gen.int().forAll { a -> a == a }" to "io.kotlintest.properties.forAll",
            "verifyAll<Int> { a -> a == a }" to "io.kotlintest.properties.verifyAll",
            "verifyNone(gen) { a -> a != a }" to "io.kotlintest.properties.verifyNone",
            "assertAll { a: Int -> a shouldBe a }" to "io.kotlintest.properties.assertAll",
            "forall(row(1, 1)) { a, b -> a shouldBe b }" to "io.kotlintest.data.forall",
            "forAll(table(headers(\"a\"), row(1))) { a -> a shouldBe 1 }" to "io.kotlintest.tables.forAll",
            "forAll(xs) { it shouldBe 1 }" to "io.kotlintest.forAll",
        ).forEach { (body, import) -> test("asserts: $body with $import") { analyze(body, import).count(UNKNOWN_TEST) shouldBe 0 } }

        listOf(
            "forall(row(1, 1)) { a, b -> run(a, b) }" to "io.kotlintest.data.forall",
            "forAll(table(headers(\"a\"), row(1))) { a -> run(a) }" to "io.kotlintest.tables.forAll",
            // Until 3.0 the tables were in the package of the properties.
            "val t = table(headers(\"a\"), row(1))\nforAll(t) { a -> run(a) }" to "io.kotlintest.properties.*",
            "forAll(xs) { run(it) }" to "io.kotlintest.forAll",
            "forAll(xs) { run(it) }" to "io.kotlintest.*",
            "xs.forAll { run(it) }" to "io.kotlintest.inspectors.forAll",
            "assertAll { a: Int -> run(a) }" to "io.kotlintest.properties.assertAll",
            "eventually(5.seconds) { run() }" to "io.kotlintest.eventually",
            "assertSoftly { run() }" to "io.kotlintest.assertSoftly",
            "fail(\"x\")" to "io.kotlintestish.fail",
            "verifyNone(x) { it.run() }" to "com.acme.verifyNone",
        ).forEach { (body, import) -> test("does not assert: $body with $import") { analyze(body, import).count(UNKNOWN_TEST) shouldBe 1 } }

        test("the other rules see the same assertions") {
            val repeated = "val x = f()\nshouldThrow<Foo> { x }\nshouldThrow<Foo> { x }"
            analyze(repeated, "io.kotlintest.shouldThrow").count(DUPLICATE_ASSERT) shouldBe 1
            analyze("shouldThrow<Foo> { f(42) }", "io.kotlintest.shouldThrow").count(MAGIC_NUMBER_TEST) shouldBe 1
            analyze("verifyAll<Int> { a -> f(a) == 42 }", "io.kotlintest.properties.verifyAll").count(MAGIC_NUMBER_TEST) shouldBe 1
            analyze("forall(row(42)) { a -> a shouldBe f() }", "io.kotlintest.data.forall").count(MAGIC_NUMBER_TEST) shouldBe 1
            val expects = analyze("try { f()\nfail(\"x\") } catch (e: Foo) { }", "io.kotlintest.fail")
            expects.diagnostics.single { it.ruleId == EXCEPTION_HANDLING }.metadata["pattern"] shouldBe "EXPECTS_EXCEPTION"
            val table = "val t = table(headers(\"a\"), row(1))\nforAll(t) { a -> run(42)\na shouldBe 1 }"
            analyze(table, "io.kotlintest.properties.forAll").count(MAGIC_NUMBER_TEST) shouldBe 0
        }

        test("functions that run their lambda in place separate no assertions") {
            val code = "val x = f()\nx shouldBe 1\ninspecting(x) { a shouldBe 1 }\nx shouldBe 1"
            analyze(code, "io.kotlintest.inspecting", "io.kotlintest.shouldBe").count(DUPLICATE_ASSERT) shouldBe 1
        }

        test("a helper that asserts with KotlinTest is followed") {
            val code =
                "import io.kotlintest.shouldThrow\nimport io.kotlintest.specs.StringSpec\n" +
                    "fun rejects(x: Int) { shouldThrow<Foo> { f(x) } }\nclass S : StringSpec({ \"a\" { rejects(1) } })"
            engine.analyzeDetailed(code, "S.kt").excluded.map { it.ruleId } shouldBe listOf(UNKNOWN_TEST)
        }

        test("the blocks that only KotlinTest had are containers") {
            outline("class S : ShouldSpec({ \"c\" { \"d\" { should(\"t\") { } } } })") shouldBe listOf("c:c", "c:d", "t:t")
            outline("class S : DescribeSpec({ describe(\"c\") { and(\"d\") { it(\"t\") { } } } })") shouldBe listOf("c:c", "c:d", "t:t")
            outline("class S : FeatureSpec({ feature(\"c\") { and(\"d\") { scenario(\"t\") { } } } })") shouldBe listOf("c:c", "c:d", "t:t")
        }

        test("the configuration may come after the body, as until KotlinTest 3.0") {
            val disabled =
                listOf(
                    "class S : StringSpec({ \"t\" { }.config(enabled = false) })",
                    "class S : FunSpec({ test(\"t\") { }.config(enabled = false) })",
                    "class S : ShouldSpec({ \"c\" { should(\"t\") { }.config(enabled = false) } })",
                    "class S : StringSpec() { override val defaultTestCaseConfig = TestCaseConfig(enabled = false)\n init { \"t\" { } } }",
                )
            disabled.forEach { code ->
                outline(code).last() shouldBe "t:t"
                engine.analyze(code, "S.kt").count { it.ruleId == IGNORED_TEST } shouldBe 1
            }
            outline("class S : StringSpec({ \"t\" { }.config(invocations = 3) })") shouldBe listOf("t:t")
        }

        test("the abstract styles and their scopes declare tests outside a class") {
            val specs = "import io.kotlintest.specs.*\n"
            outline("${specs}fun FunSpec.shared() { test(\"t\") { } }") shouldBe listOf("t:t")
            outline("import io.kotlintest.specs.FunSpec\nfun FunSpec.shared() { test(\"t\") { } }") shouldBe listOf("t:t")
            outline("${specs}fun AbstractFunSpec.shared() { test(\"t\") { } }") shouldBe listOf("t:t")
            outline("${specs}class S : AbstractStringSpec({ \"t\" { } })") shouldBe listOf("t:t")
            outline("${specs}fun AbstractDescribeSpec.DescribeScope.shared() { it(\"t\") { } }") shouldBe listOf("t:t")
            val scope = "import io.kotlintest.specs.AbstractFreeSpec.FreeSpecScope\n"
            outline("${scope}fun FreeSpecScope.shared() { \"t\" { } }") shouldBe listOf("t:t")
            outline("fun DescribeScope.shared() { it(\"t\") { } }") shouldBe emptyList()
            outline("import com.acme.AbstractFunSpec\nfun AbstractFunSpec.shared() { test(\"t\") { } }") shouldBe emptyList()
        }
    })
