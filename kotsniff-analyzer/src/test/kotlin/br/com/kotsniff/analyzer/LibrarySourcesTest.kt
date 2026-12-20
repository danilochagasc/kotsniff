package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import br.com.kotsniff.core.models.BlockKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The sources of Kotest itself may be part of the analysed project: its names keep their meaning. */
class LibrarySourcesTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        val style = "framework/src/commonMain/kotlin/io/kotest/core/spec/style/funSpec.kt"
        val funSpec =
            """
            package io.kotest.core.spec.style
            import io.kotest.core.spec.style.scopes.FunSpecRootScope
            abstract class FunSpec(body: FunSpec.() -> Unit = {}) : DslDrivenSpec(), FunSpecRootScope { init { body() } }
            fun funSpec(block: FunSpec.() -> Unit): TestFactory = createTestFactory(FunSpecTestFactoryConfiguration(), block)
            """.trimIndent()
        val scopes =
            """
            package io.kotest.core.spec.style.scopes
            interface FunSpecRootScope : RootScope { fun test(name: String, test: suspend TestScope.() -> Unit) { addTest(name, test) } }
            class FunSpecContainerScope(val testScope: TestScope) : AbstractContainerScope(testScope)
            """.trimIndent()
        val data = "package io.kotest.datatest\nfun <T> FunSpecRootScope.withData(first: T, second: T, test: suspend (T) -> Unit) { }"
        val matchers =
            """
            package io.kotest.matchers
            infix fun <T, U : T> T.shouldBe(expected: U?): T { invokeMatcher(this, expected)
             return this }
            """.trimIndent()
        val throwables =
            "package io.kotest.assertions.throwables\ninline fun <reified T : Throwable> shouldThrow(block: () -> Any?): T = expect(block)"
        val library =
            listOf(
                SourceFile(style, funSpec),
                SourceFile("framework/src/commonMain/kotlin/scopes.kt", scopes),
                SourceFile("framework/src/commonMain/kotlin/withData.kt", data),
                SourceFile("assertions/src/commonMain/kotlin/should.kt", matchers),
                SourceFile("assertions/src/commonMain/kotlin/throwables.kt", throwables),
            )

        fun analyze(
            code: String,
            sources: List<SourceFile> = library,
        ): FileAnalysisResult = engine.analyzeProject(listOf(SourceFile("app/src/test/kotlin/S.kt", code)) + sources).first()

        fun FileAnalysisResult.outline() = blocks.map { (if (it.kind == BlockKind.CONTAINER) "c:" else "t:") + it.name }

        val styleImport = "import io.kotest.core.spec.style.FunSpec\n"

        test("a style declared in the analysed code is still a style") {
            val result = analyze("${styleImport}class S : FunSpec({ test(\"a\") { } })")
            result.outline() shouldBe listOf("t:a")
            result.blocks.single().style shouldBe "FunSpec"
            analyze("import io.kotest.core.spec.style.*\nclass S : FunSpec({ test(\"a\") { } })").outline() shouldBe listOf("t:a")
            analyze("class S : io.kotest.core.spec.style.FunSpec({ test(\"a\") { } })").outline() shouldBe listOf("t:a")
            analyze("${styleImport}abstract class B : FunSpec()\nclass S : B() { init { test(\"a\") { } } }").outline() shouldBe
                listOf("t:a")
        }

        test("so is a style of KotlinTest") {
            val old = "package io.kotlintest.specs\nabstract class FunSpec(body: AbstractFunSpec.() -> Unit = {}) : AbstractFunSpec(body)"
            val base = "package io.kotlintest.specs\nabstract class AbstractFunSpec(body: AbstractFunSpec.() -> Unit = {}) : AbstractSpec()"
            val sources = listOf(SourceFile("core/src/main/kotlin/a.kt", old), SourceFile("core/src/main/kotlin/b.kt", base))
            analyze("import io.kotlintest.specs.FunSpec\nclass S : FunSpec({ test(\"a\") { } })", sources).outline() shouldBe listOf("t:a")
            analyze("import io.kotlintest.specs.*\nclass S : AbstractFunSpec({ test(\"a\") { } })", sources).outline() shouldBe
                listOf("t:a")
        }

        test("a class of the project with the name of a style is not one") {
            val own =
                listOf(SourceFile("app/src/main/kotlin/FunSpec.kt", "package com.acme\nabstract class FunSpec(body: FunSpec.() -> Unit)"))
            analyze("import com.acme.FunSpec\nclass S : FunSpec({ test(\"a\") { } })", own).outline() shouldBe emptyList()
            analyze("package com.acme\nclass S : FunSpec({ test(\"a\") { } })", own).outline() shouldBe emptyList()
            analyze("package com.acme\nfun FunSpec.shared() { test(\"a\") { } }", own).outline() shouldBe emptyList()
            // With both in the analysed code, the import decides.
            analyze("import com.acme.FunSpec\nclass S : FunSpec({ test(\"a\") { } })", own + library).outline() shouldBe emptyList()
            analyze("${styleImport}class S : FunSpec({ test(\"a\") { } })", own + library).outline() shouldBe listOf("t:a")
        }

        test("the declaration of a style is not a specification") {
            engine.analyzeProject(library).flatMap { it.blocks } shouldBe emptyList()
        }

        test("the scopes are receivers that accept blocks") {
            val scope = "import io.kotest.core.spec.style.scopes.*\n"
            analyze("${styleImport}fun FunSpec.shared() { test(\"a\") { } }").outline() shouldBe listOf("t:a")
            analyze("${scope}fun FunSpecRootScope.shared() { test(\"a\") { } }").outline() shouldBe listOf("t:a")
            analyze("${scope}suspend fun FunSpecContainerScope.shared() { test(\"a\") { } }").outline() shouldBe listOf("t:a")
            val own = listOf(SourceFile("app/src/main/kotlin/A.kt", "package com.acme\ninterface FunSpecRootScope"))
            analyze("package com.acme\nfun FunSpecRootScope.shared() { test(\"a\") { } }", own).outline() shouldBe emptyList()
        }

        test("data-driven blocks and factories are found, unless the project declares others") {
            val withData = "${styleImport}import io.kotest.datatest.withData\nclass S : FunSpec({ withData(1, 2) { it shouldBe 1 } })"
            analyze(withData).outline() shouldBe listOf("t:withData")
            analyze("import io.kotest.core.spec.style.funSpec\nval f = funSpec { test(\"a\") { } }").outline() shouldBe listOf("t:a")
            val own = SourceFile("app/src/test/kotlin/own.kt", "package app\nfun withData(a: Int, b: Int, block: (Int) -> Unit) { }")
            analyze("package app\n${styleImport}class S : FunSpec({ withData(1, 2) { } })", library + own).outline() shouldBe emptyList()
        }

        test("assertions keep the meaning of the library") {
            fun isUnknown(
                body: String,
                imports: String,
                sources: List<SourceFile> = library,
            ) = analyze("$imports\n${styleImport}class S : FunSpec({ test(\"a\") { $body } })", sources)
                .diagnostics
                .any { it.ruleId == UNKNOWN_TEST }
            isUnknown("x shouldBe 1", "import io.kotest.matchers.shouldBe") shouldBe false
            isUnknown("x shouldBe 1", "package io.kotest.matchers") shouldBe false
            isUnknown("x.shouldBe(1)", "import io.kotest.matchers.*") shouldBe false
            isUnknown("shouldThrow<Foo> { run() }", "import io.kotest.assertions.throwables.shouldThrow") shouldBe false
            val own = SourceFile("app/src/test/kotlin/own.kt", "package app\ninfix fun Int.shouldBe(other: Int) = println(other)")
            isUnknown("x shouldBe 1", "package app", library + own) shouldBe true
            isUnknown(
                "check(1)",
                "package app",
                library +
                    SourceFile(
                        "app/src/test/kotlin/c.kt",
                        "package app\nimport io.kotest.matchers.shouldBe\nfun check(x: Int) { x shouldBe 1 }",
                    ),
            ) shouldBe
                false
        }

        test("so do the functions of the other libraries") {
            val mockk = SourceFile("mockk/src/main/kotlin/MockK.kt", "package io.mockk\nfun verify(block: () -> Unit) { run(block) }")
            val code = "import io.mockk.verify\n${styleImport}class S : FunSpec({ test(\"a\") { verify { run() } } })"
            analyze(code, listOf(mockk)).diagnostics.map { it.ruleId } shouldBe emptyList()
        }
    })
