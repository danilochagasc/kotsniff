package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import br.com.kotsniff.core.models.BlockKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The body of a specification kept in a function or property, whose declared type is a style with receiver. */
class SpecBodyTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        fun blocks(code: String) = engine.analyzeDetailed("import io.kotest.core.spec.style.*\n$code", "S.kt").blocks

        fun outline(code: String) = blocks(code).map { (if (it.kind == BlockKind.CONTAINER) "c:" else "t:") + it.name }

        val describe = "{ describe(\"d\") { it(\"a\") { } } }"
        val found = listOf("c:d", "t:a")

        listOf(
            "a returned lambda" to "class A : DescribeSpec(body())\nprivate fun body(): DescribeSpec.() -> Unit { return $describe }",
            "an expression body" to "class A : DescribeSpec(body())\nprivate fun body(): DescribeSpec.() -> Unit = $describe",
            "a property" to "class A : DescribeSpec(body)\nval body: DescribeSpec.() -> Unit = $describe",
            "a getter" to "val body: DescribeSpec.() -> Unit get() = $describe",
            "parameters" to "fun body(n: Int, name: String = \"x\"): DescribeSpec.() -> Unit = $describe",
            "a suspend type" to "val body: suspend DescribeSpecContainerScope.() -> Unit = $describe",
            "a nullable type" to "val body: (DescribeSpec.() -> Unit)? = $describe",
            "a qualified type" to "val body: io.kotest.core.spec.style.DescribeSpec.() -> Unit = $describe",
            "a member of an object" to "object Bodies { val body: DescribeSpec.() -> Unit = $describe }",
            "a member of a class" to "class Bodies { fun body(): DescribeSpec.() -> Unit { return $describe } }",
            "a member of the specification" to
                "class A : DescribeSpec(body()) { companion object { fun body(): DescribeSpec.() -> Unit = $describe } }",
            "a lambda in parentheses with a label" to "val body: DescribeSpec.() -> Unit = (l@ $describe)",
            "an anonymous function" to "val body: DescribeSpec.() -> Unit = fun DescribeSpec.() $describe",
            "a local property" to "fun f() { val body: DescribeSpec.() -> Unit = $describe }",
        ).forEach { (form, code) -> test("is read from $form") { outline(code) shouldBe found } }

        test("every returned lambda is a body") {
            val code =
                "fun body(full: Boolean): FunSpec.() -> Unit {\n if (!full) return { test(\"a\") { } }\n" +
                    " return if (x) { { test(\"b\") { } } } else { { test(\"c\") { } } }\n}"
            outline(code) shouldBe listOf("t:a", "t:b", "t:c")
            outline("val body: FunSpec.() -> Unit = when (x) { 1 -> { { test(\"a\") { } } }\n else -> ({ test(\"b\") { } }) }") shouldBe
                listOf("t:a", "t:b")
        }

        test("the tests count once, where they are written") {
            val code = "package p\nclass A : FunSpec(body)\nclass B : FunSpec(body)\nval body: FunSpec.() -> Unit = { test(\"a\") { } }"
            val block =
                engine
                    .analyzeDetailed(
                        "package p\nimport io.kotest.core.spec.style.FunSpec\n" + code.substringAfter('\n'),
                        "S.kt",
                    ).blocks
                    .single()
            (block.spec to block.style) shouldBe ("p.body" to "FunSpec")
            val inObject = blocks("object Bodies { val body: FunSpec.() -> Unit = { test(\"a\") { } } }").single()
            inObject.spec shouldBe "Bodies.body"
        }

        test("the tests are analysed like any other") {
            val code = "import io.kotest.core.spec.style.FunSpec\nval body: FunSpec.() -> Unit = { test(\"a\") { run() } }"
            engine.analyze(code, "S.kt").map { it.ruleId } shouldBe listOf(UNKNOWN_TEST)
        }

        test("other function types, and lambdas that are not the value, declare no tests") {
            outline("val body: Client.() -> Unit = { test(\"a\") { } }") shouldBe emptyList()
            outline("val body: () -> Unit = { test(\"a\") { } }") shouldBe emptyList()
            outline("val body: (FunSpec) -> Unit = { test(\"a\") { } }") shouldBe emptyList()
            outline("val body = { test(\"a\") { } }") shouldBe emptyList()
            outline("fun body(): FunSpec.() -> Unit { register { test(\"a\") { } }\n return { } }") shouldBe emptyList()
            outline("fun body(): FunSpec.() -> Unit = build { test(\"a\") { } }") shouldBe emptyList()
            outline("fun body(): FunSpec.() -> Unit { val x = { test(\"a\") { } }\n return x }") shouldBe emptyList()
            outline("class FunSpec\nval body: FunSpec.() -> Unit = { test(\"a\") { } }") shouldBe emptyList()
            outline("val body: suspend TestScope.() -> Unit = { test(\"a\") { } }") shouldBe emptyList()
        }
    })
