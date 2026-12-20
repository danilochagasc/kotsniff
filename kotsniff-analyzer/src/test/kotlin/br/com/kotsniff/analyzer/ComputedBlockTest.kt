package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.ExclusionReason.ASSERTION_IN_HELPER
import br.com.kotsniff.core.enums.TestSmell.MAGIC_NUMBER_TEST
import br.com.kotsniff.core.enums.TestSmell.SLEEPY_TEST
import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import br.com.kotsniff.core.models.BlockKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Blocks whose name is computed, or whose body is not a lambda written after the call. */
class ComputedBlockTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun analyze(code: String) = engine.analyzeDetailed(code, "S.kt")

        fun outline(code: String) = analyze(code).blocks.map { (if (it.kind == BlockKind.CONTAINER) "c:" else "t:") + it.name }

        fun inStyle(
            style: String,
            body: String,
            others: String = "",
        ) = outline("class S : $style({ $body })\n$others")

        fun FileAnalysisResult.reasons() = excluded.map { it.reason }

        test("the name of a FreeSpec container may be any expression") {
            inStyle("FreeSpec", "X::run.name - { \"a\" { } }") shouldBe listOf("c:X::run.name", "t:a")
            inStyle("FreeSpec", "\"a\" + x - { \"b\" { } }") shouldBe listOf("c:\"a\" + x", "t:b")
            inStyle("FreeSpec", "cases.forEach { it.title - { \"b\" { } } }") shouldBe listOf("c:it.title", "t:b")
            inStyle("FreeSpec", "x.name.config(tags = t) - { \"b\" { } }") shouldBe listOf("c:x.name", "t:b")
            inStyle("FunSpec", "x.name - { run() }") shouldBe emptyList()
            inStyle("FreeSpec", "val n = total - count") shouldBe emptyList()
        }

        test("in WordSpec the same word is a matcher, so the name must be text") {
            inStyle("WordSpec", "(\"a\" + x) should { \"b\" { } }") shouldBe listOf("c:(\"a\" + x)", "t:b")
            inStyle("WordSpec", "X::run.name When { \"c\" should { \"b\" { } } }") shouldBe listOf("c:X::run.name", "c:c", "t:b")
            inStyle("WordSpec", "result should { it.run() }") shouldBe emptyList()
        }

        listOf(
            "(\"a\" + x) { }",
            "(\"a\") { }",
            "(x.toString()) { }",
            "val title = \"a\"\ntitle { }",
            "val title = \"a\" + x\ntitle { }",
            "val title: String = f()\ntitle { }",
            "X::run.name { }",
            "listOf(\"a\", \"b\").forEach { title -> title { } }",
            "listOf(\"a\", \"b\").forEach { it { } }",
            "for (title in listOf(\"a\", \"b\")) { title { } }",
            "(\"a\" + x).config(tags = t) { }",
        ).forEach { body -> test("text invoked in StringSpec is a test: $body") { inStyle("StringSpec", body).size shouldBe 1 } }

        listOf(
            "(x) { }",
            "(x + \"a\") { }",
            "title { }",
            "val title = f()\ntitle { }",
            "val title: String? = f()\ntitle { }",
            "val title = \"a\"\ntitle(1) { }",
            "xs.forEach { }",
            "xs.forEach { title -> title { } }",
            "client.use { }",
        ).forEach { body ->
            test("without evidence of text nothing is guessed: $body") { inStyle("StringSpec", body) shouldBe emptyList() }
        }

        val case = "data class Case(val description: String, val run: () -> Unit, val note: String?)"

        listOf(
            "val case = Case(\"a\")\ncase.description { }",
            "val case: Case = f()\ncase.description { }",
            "listOf(Case(\"a\"), Case(\"b\")).forEach { case -> case.description { } }",
            "val cases = listOf(Case(\"a\"))\ncases.forEach { case -> case.description { } }",
            "val cases: List<Case> = f()\nfor (case in cases) { case.description { } }",
            "cases.forEach { case -> case.description { } }",
        ).forEach { body ->
            test("a property declared as String is evidence: $body") {
                inStyle("StringSpec", body, case) shouldBe listOf("t:case.description")
            }
        }

        test("a property of another type, or of unknown origin, is not evidence") {
            val each = "cases.forEach { case -> case.description { } }"
            inStyle("StringSpec", each) shouldBe emptyList()
            inStyle("StringSpec", "case.description { }", case) shouldBe emptyList()
            inStyle("StringSpec", "cases.forEach { case -> case.run { } }", case) shouldBe emptyList()
            inStyle("StringSpec", "cases.forEach { case -> case.note { } }", case) shouldBe emptyList()
            inStyle("StringSpec", each, "$case\nclass Doc(val description: Builder)") shouldBe emptyList()
            inStyle("StringSpec", each, "$case\nfun Doc.description(block: () -> Unit) { }") shouldBe emptyList()
            inStyle("StringSpec", "val case = Doc()\ncase.description { }", "$case\nclass Doc") shouldBe emptyList()
            inStyle("FunSpec", "val case = Case(\"a\")\ncase.description { }", case) shouldBe emptyList()
        }

        test("the property may be declared in another file") {
            val spec = "package p\nclass S : StringSpec({ val case = Case(\"a\")\n case.description { x shouldBe 1 } })"
            val files = listOf(SourceFile("S.kt", spec), SourceFile("Case.kt", "package p\ndata class Case(val description: String)"))
            engine
                .analyzeProject(files)
                .first()
                .blocks
                .map { it.name } shouldBe listOf("case.description")
        }

        test("the body may be inside the parentheses") {
            inStyle("FunSpec", "test(\"a\", { })") shouldBe listOf("t:a")
            inStyle("FunSpec", "context(\"c\", { test(\"a\", fun TestScope.() { }) })") shouldBe listOf("c:c", "t:a")
            inStyle("FunSpec", "test(name = \"a\", test = { })") shouldBe listOf("t:a")
            inStyle("FunSpec", "withData(listOf(1), { n -> run(n) })") shouldBe listOf("t:withData")
            inStyle("FunSpec", "withData(listOf(1), { n -> test(\"a\") { } })") shouldBe listOf("c:withData", "t:a")
            inStyle("FunSpec", "test(\"a\")\ntest(\"a\", 1)\ntest(\"a\", \"b\")\nwithData(1, 2)") shouldBe emptyList()
        }

        test("a body kept in a variable or in a function of the file is the one that is analysed") {
            fun rules(code: String) = analyze(code).diagnostics.map { it.ruleId }
            val silent = "class S : FunSpec({ withData(listOf(1), t) })\nval t: suspend TestScope.(Int) -> Unit = { n -> run(n) }"
            outline(silent) shouldBe listOf("t:withData")
            rules(silent) shouldBe listOf(UNKNOWN_TEST)
            val local = "class S : FunSpec({ val t = { n: Int -> n shouldBe 5 }\n withData(listOf(1), t) })"
            outline(local) shouldBe listOf("t:withData")
            rules(local) shouldBe listOf(MAGIC_NUMBER_TEST)
            rules("class S : FunSpec({ test(\"a\", t) })\nprivate val t: suspend TestScope.() -> Unit = { x shouldBe 1 }") shouldBe
                emptyList()
            val check = "suspend fun check(scope: TestScope) { Thread.sleep(9)\n x shouldBe 1 }"
            rules("class S : FunSpec({ test(\"a\", ::check) })\n$check") shouldBe listOf(SLEEPY_TEST)
        }

        test("a data-driven block whose body in a variable declares blocks is a container") {
            val imports = "import io.kotest.core.spec.style.scopes.*\n"
            val body = "val t: suspend FunSpecContainerScope.(Int) -> Unit = { test(\"a\") { } }"
            outline("${imports}class S : FunSpec({ withData(listOf(1), t) })\n$body") shouldBe listOf("c:withData", "t:a")
        }

        test("a test whose body is not available counts, and is not called unknown") {
            listOf(
                "test(\"a\", body)",
                "test(\"a\", bodies.first)",
                "test(\"a\", makeBody(1))",
                "withData(listOf(1), body)",
                "test(\"a\", ::body)",
            ).forEach { call ->
                val result = analyze("class S : FunSpec({ $call })")
                result.blocks.map { it.kind } shouldBe listOf(BlockKind.TEST)
                result.diagnostics shouldBe emptyList()
                result.reasons() shouldBe listOf(ExclusionReason.BODY_NOT_ANALYSED)
            }
            // A variable may be given another value.
            analyze("class S : FunSpec({ var t = { }\n test(\"a\", t) })").reasons() shouldBe listOf(ExclusionReason.BODY_NOT_ANALYSED)
        }

        test("what can be seen of such a body still counts") {
            analyze("class S : FunSpec({ test(\"a\", timed { x shouldBe 1 }) })").excluded shouldBe emptyList()
            val helper = SourceFile("src/test/kotlin/C.kt", "package p\nfun check(scope: TestScope) { x shouldBe 1 }")
            val spec = SourceFile("src/test/kotlin/S.kt", "package p\nclass S : FunSpec({ test(\"a\", ::check) })")
            engine.analyzeProject(listOf(spec, helper)).first().reasons() shouldBe listOf(ASSERTION_IN_HELPER)
        }

        test("functions of the project with the same name, and unknown styles, need a lambda") {
            inStyle("FunSpec", "test(\"a\", body)", "fun test(name: String, size: Int) { }") shouldBe emptyList()
            inStyle("CompanySpec", "test(\"a\", body)") shouldBe emptyList()
            inStyle("CompanySpec", "test(\"a\", { })") shouldBe listOf("t:a")
        }
    })
