package br.com.kotsniff.analyzer.parser

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

class KotlinParserSyntaxTest :
    FunSpec({
        fun errorIn(code: String): SyntaxError? = KotlinParser.syntaxErrorOf(KotlinParser.parse(code))

        test("valid Kotlin code has no syntax errors") {
            val code =
                """
                class SampleSpec : io.kotest.core.spec.style.StringSpec({
                    "a test" {
                        val a = 1
                    }
                })
                """.trimIndent()
            errorIn(code) shouldBe null
        }

        test("unbalanced braces are reported as syntax errors") {
            val code =
                """
                package broken

                class BrokenSpec {
                    fun x() {
                        if (true) {
                            println("hi")
                """.trimIndent()
            errorIn(code) shouldNotBe null
        }

        test("context parameters are valid syntax, on functions and on properties") {
            val code =
                """
                package sample

                context(scope: CoroutineScope, logger: KLogger)
                fun <T> consume(value: T) { }

                context(_: CoroutineScope)
                private val size: Int get() = 1
                """.trimIndent()
            errorIn(code) shouldBe null
        }

        listOf(
            "context parameters after an annotation" to "@Suppress(\"x\")\ncontext(s: String)\nfun f() { }",
            "positional destructuring of a variable" to "fun f() { val [x, y] = pair }",
            "positional destructuring in a loop" to "fun f() { for ([a, b] in xs) { } }",
            "positional destructuring of a lambda parameter" to "fun f() { xs.map { [a, b] -> a } }",
            "name-based destructuring" to "fun f() { (val x = first, val y = second) = p }",
            "companion block" to "class A { companion { fun f() = 1 } }",
            "companion extension" to "companion fun String.f() = 1",
            "guard condition" to "fun f(x: Any) = when (x) { is String if x.isEmpty() -> 1\n else -> 2 }",
            "multi-dollar string" to "val s = \$\$\"a \$b \$\$c\"",
        ).forEach { (construct, code) -> test("is read: $construct") { errorIn(code) shouldBe null } }

        test("brackets in a documentation comment are not syntax errors") {
            errorIn("/** Range [start..end]. */\nfun f() { }") shouldBe null
            errorIn("/** Range [start..end]. */\nfun f( { }") shouldNotBe null
        }

        test("templates and several files in one are still invalid, with the line and the message of the parser") {
            errorIn("package \${PACKAGE_NAME}\n\nclass A")?.line shouldBe 1
            errorIn("// FILE: a.kt\npackage a\nclass A\n// FILE: b.kt\npackage b\nclass B")?.line shouldBe 5
            errorIn("class A {\n    fun f() = 1\n    what is this\n}") shouldBe SyntaxError(3, "Expecting member declaration")
        }
    })
