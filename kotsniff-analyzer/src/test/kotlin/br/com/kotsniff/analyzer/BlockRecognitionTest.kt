package br.com.kotsniff.analyzer

import br.com.kotsniff.analyzer.index.TestCode
import br.com.kotsniff.core.enums.ExclusionReason.CONDITIONAL_EXECUTION
import br.com.kotsniff.core.enums.TestSmell.IGNORED_TEST
import br.com.kotsniff.core.models.BlockKind
import br.com.kotsniff.core.models.DisabledBy
import br.com.kotsniff.core.models.TestBlockInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Which blocks are found, how they are identified and whether they are enabled. */
class BlockRecognitionTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun blocks(code: String): List<TestBlockInfo> = engine.analyzeDetailed(code, "S.kt").blocks

        /** `c:name` for a container and `t:name` for a test, in source order. */
        fun outline(code: String): List<String> = blocks(code).map { (if (it.kind == BlockKind.CONTAINER) "c:" else "t:") + it.name }

        val config = ".config(tags = setOf(Slow))"
        listOf(
            "StringSpec" to "\"t\"% { }",
            "FunSpec" to "context(\"c\")% { test(\"t\")% { } }",
            "BehaviorSpec" to "context(\"x\")% { given(\"c\")% { `when`(\"w\")% { and(\"n\")% { then(\"t\")% { } } } } }",
            "DescribeSpec" to "describe(\"c\")% { context(\"d\")% { it(\"t\")% { } } }",
            "ShouldSpec" to "context(\"c\")% { should(\"t\")% { } }",
            "ExpectSpec" to "context(\"c\")% { expect(\"t\")% { } }",
            "FreeSpec" to "\"c\"% - { \"t\"% { } }",
            "WordSpec" to "\"w\" When { \"c\" should { \"t\"% { } } }",
            "FeatureSpec" to "feature(\"c\")% { scenario(\"t\")% { } }",
        ).forEach { (style, body) ->
            test("$style: the plain and the configured forms declare the same blocks") {
                val plain = outline("class S : $style({ ${body.replace("%", "")} })")
                plain.last() shouldBe "t:t"
                plain.dropLast(1).all { it.startsWith("c:") } shouldBe true
                outline("class S : $style({ ${body.replace("%", config)} })") shouldBe plain
                val factory = style.replaceFirstChar(Char::lowercase)
                outline("val shared = $factory { ${body.replace("%", "")} }") shouldBe plain
                blocks("class S : $style({ ${body.replace("%", config)} })").last().style shouldBe style
            }
        }

        test("AnnotationSpec: methods annotated with @Test") {
            outline("class S : AnnotationSpec() { @Test fun a() { }\n @BeforeEach fun b() { } }") shouldBe listOf("t:a")
        }

        test("withData is a container only when it declares blocks") {
            outline("class S : FunSpec({ context(\"c\") { withData(1, 2) { n -> run(n) } } })") shouldBe listOf("c:c", "t:withData")
            outline("class S : FunSpec({ withData(1, 2) { n -> test(\"t\") { run(n) } } })") shouldBe listOf("c:withData", "t:t")
            outline("class S : FunSpec({ withContexts(1, 2) { withTests(3) { run(it) } } })") shouldBe
                listOf("c:withContexts", "t:withTests")
            outline("import com.acme.withData\nclass S : FunSpec({ withData(1) { run() } })") shouldBe emptyList()
        }

        test("names that declare a test in one style are ordinary calls in the others") {
            outline("class S : FunSpec({ test(\"a\") { x }\n expect(\"b\") { y }\n should(\"c\") { z } })") shouldBe listOf("t:a")
            outline("class S : ExpectSpec({ expect(\"a\") { expect(1) { run() } } })") shouldBe listOf("t:a")
        }

        test("with an unknown style, a block needs a name given as text") {
            val unknown = "class S : CompanySpec({ test(\"a\") { x }\n expect(value) { y }\n it(\"b\" + n) { z } })"
            outline(unknown) shouldBe listOf("t:a", "t:\"b\" + n")
            blocks(unknown).first().style shouldBe null
        }

        test("with a known style, the name may be any expression") {
            outline("class S : FunSpec({ cases.forEach { test(it.name) { x } } })") shouldBe listOf("t:it.name")
        }

        test("only Kotest specifications have tests") {
            outline("class S : Base({ test(\"a\") { } })") shouldBe emptyList()
            outline("class S { fun run() { test(\"a\") { } } }") shouldBe emptyList()
            outline("class S : FunSpec({ client.test(\"a\") { } })") shouldBe emptyList()
            outline("import javax.crypto.spec.SecretKeySpec\nclass S : SecretKeySpec({ test(\"a\") { } })") shouldBe emptyList()
            outline("fun funSpec(block: () -> Unit) = block()\nval x = funSpec { test(\"a\") { } }") shouldBe emptyList()
        }

        test("identifiers are unique, and stable when lines move") {
            val code = "class S : FunSpec({\n context(\"c\") { test(\"a\") { } }\n context(\"c\") { test(\"a\") { } }\n test(\"a\") { }\n})"
            val ids = blocks(code).map { it.id }
            ids shouldBe listOf("S.kt::S::c", "S.kt::S::c > a", "S.kt::S::c#2", "S.kt::S::c > a#2", "S.kt::S::a")
            blocks("// moved\n\n$code").map { it.id } shouldBe ids
        }

        test("a block knows its place") {
            val block =
                blocks(
                    "package p\n\nclass S : FunSpec({\n context(\"c\") {\n  test(\"a\").config(tags = t) {\n   x\n  }\n }\n})",
                ).last()
            block.spec shouldBe "p.S"
            block.containers shouldBe listOf("c")
            (block.line to block.endLine) shouldBe (5 to 7)
        }

        test("a factory is identified by the declaration that holds it") {
            fun specs(code: String) = blocks(code).map { it.spec }
            specs("package p\nfun shared() = funSpec { test(\"a\") { } }") shouldBe listOf("p.shared")
            specs("package p\nclass S : FunSpec({ include(funSpec { test(\"a\") { } }) })") shouldBe listOf("p.S")
        }

        test("an extension function of a specification or of its scopes declares tests") {
            val kotest = "import io.kotest.core.spec.style.*\n"
            outline("${kotest}fun FunSpec.shared() { context(\"c\") { test(\"a\") { } } }") shouldBe listOf("c:c", "t:a")
            outline("${kotest}fun FunSpecRootScope.shared() { test(\"a\") { } }") shouldBe listOf("t:a")
            outline("${kotest}suspend fun DescribeSpecContainerScope.shared() { it(\"a\") { } }") shouldBe listOf("t:a")
            outline("${kotest}suspend fun BehaviorSpecWhenContainerScope.shared() { Then(\"a\") { } }") shouldBe listOf("t:a")
            outline("${kotest}fun StringSpec.shared(n: Int) { \"a\" { } }") shouldBe listOf("t:a")
            outline("abstract class Base : FunSpec()\nfun Base.shared() { test(\"a\") { } }") shouldBe listOf("t:a")
            val block = blocks("package p\nfun FunSpec.shared() { test(\"a\") { } }").single()
            (block.spec to block.style) shouldBe ("p.shared" to "FunSpec")
        }

        test("extension functions of other types, or of the scope of a running test, declare none") {
            outline("fun Client.shared() { test(\"a\") { } }") shouldBe emptyList()
            outline("import com.acme.FunSpec\nfun FunSpec.shared() { test(\"a\") { } }") shouldBe emptyList()
            outline("class FunSpec\nfun FunSpec.shared() { test(\"a\") { } }") shouldBe emptyList()
            outline("suspend fun StringSpecScope.shared() { \"a\" { } }") shouldBe emptyList()
            outline("suspend fun FreeSpecTerminalScope.shared() { \"a\" { } }") shouldBe emptyList()
        }

        test("an extension function inside a specification belongs to it") {
            blocks("class S : FunSpec({ fun FunSpec.shared() { test(\"a\") { } } })").map { it.spec } shouldBe listOf("S")
        }

        fun ignored(code: String) = engine.analyzeDetailed(code, "S.kt").diagnostics.filter { it.ruleId == IGNORED_TEST }

        fun conditional(code: String) = engine.analyzeDetailed(code, "S.kt").excluded.filter { it.reason == CONDITIONAL_EXECUTION }

        test("every literal way to disable is an ignored test") {
            listOf(
                "class S : FunSpec({ test(\"a\").config(enabled = false) { } })",
                "class S : FunSpec({ test(\"a\").config(false) { } })",
                "class S : FunSpec({ context(\"a\").config(enabled = false) { test(\"b\") { } } })",
                "class S : FreeSpec({ \"a\".config(enabled = false) - { \"b\" { } } })",
                "class S : FunSpec({ test(\"a\").config(TestCaseConfig(enabled = false)) { } })",
                "class S : FunSpec({ xcontext(\"a\") { test(\"b\") { } } })",
                "class S : FunSpec({ context(\"!a\") { test(\"b\") { } } })",
                "class S : WordSpec({ \"a\" xshould { \"b\" { } } })",
                "class S : BehaviorSpec({ xGiven(\"a\") { Then(\"b\") { } } })",
                "class S : FunSpec({ defaultTestConfig = TestCaseConfig(enabled = false)\n test(\"b\") { } })",
                "class S : FunSpec() { override fun defaultTestCaseConfig() = TestCaseConfig(enabled = false)\n init { test(\"b\") { } } }",
                "@Ignored class S : FunSpec({ test(\"b\") { } })",
                "class S : AnnotationSpec() { @Ignore @Test fun b() { } }",
            ).forEach { code ->
                ignored(code).size shouldBe 1
                conditional(code) shouldBe emptyList()
            }
        }

        test("execution that depends on a condition is excluded, not ignored") {
            listOf(
                "class S : FunSpec({ test(\"a\").config(enabledIf = { isLinux }) { } })",
                "class S : FunSpec({ test(\"a\").config(enabledOrReasonIf = check) { } })",
                "class S : FunSpec({ test(\"a\").config(enabled = isLinux) { } })",
                "@EnabledIf(OnLinux::class) class S : FunSpec({ test(\"a\") { } })",
            ).forEach { code ->
                ignored(code) shouldBe emptyList()
                conditional(code).size shouldBe 1
            }
        }

        test("an enabled test is neither") {
            val code = "class S : FunSpec({ test(\"a\").config(enabled = true, timeout = t) { } })"
            ignored(code) shouldBe emptyList()
            conditional(code) shouldBe emptyList()
        }

        test("a block tells which level disables it") {
            fun levels(code: String) = blocks(code).map { it.disabledBy }
            levels("class S : FunSpec({ xcontext(\"c\") { context(\"d\") { test(\"a\") { } } }\n test(\"b\") { } })") shouldBe
                listOf(DisabledBy.SELF, DisabledBy.CONTAINER, DisabledBy.CONTAINER, null)
            levels("@Ignored class S : FunSpec({ context(\"c\") { test(\"a\") { } } })") shouldBe listOf(DisabledBy.SPEC, DisabledBy.SPEC)
        }

        test("test code is told from the module and the source set, not from the package") {
            listOf(
                "src/test/kotlin/A.kt",
                "lib/src/integrationTest/kotlin/A.kt",
                "src/testFixtures/kotlin/A.kt",
                "my-tests/src/main/kotlin/A.kt",
            ).forEach { TestCode.isTestPath(it) shouldBe true }
            listOf("src/main/kotlin/A.kt", "src/main/kotlin/com/acme/test/A.kt", "latest/src/main/kotlin/A.kt", "contest/A.kt", "A.kt")
                .forEach { TestCode.isTestPath(it) shouldBe false }
        }
    })
