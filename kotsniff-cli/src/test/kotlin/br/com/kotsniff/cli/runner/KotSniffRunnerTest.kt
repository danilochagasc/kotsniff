package br.com.kotsniff.cli.runner

import br.com.kotsniff.analyzer.KotSniffEngine
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.SpecWithoutTests
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class KotSniffRunnerTest :
    FunSpec({
        fun newProject(vararg files: Pair<String, String>): File {
            val dir =
                File.createTempFile("kotsniff-runner", "").apply {
                    delete()
                    mkdirs()
                }
            files.forEach { (name, content) ->
                val file = File(dir, name)
                file.parentFile.mkdirs()
                file.writeText(content)
            }
            return dir
        }

        fun deleteRecursively(file: File) {
            file.listFiles()?.forEach { deleteRecursively(it) }
            file.delete()
        }

        val specWithSmell =
            """
            import io.kotest.core.spec.style.StringSpec

            class A : StringSpec({
                "no assertion" {
                    val x = 1
                }
            })
            """.trimIndent()

        test("produces deterministic diagnostics across repeated runs") {
            val dir = newProject("A.kt" to specWithSmell)
            try {
                val runner = KotSniffRunner(KotSniffEngine.createDefault())

                fun signature() =
                    runner
                        .scanDirectory(dir)
                        .diagnostics
                        .map { "${it.ruleId}:${it.location.filePath}:${it.location.line}" }

                signature() shouldBe signature()
            } finally {
                deleteRecursively(dir)
            }
        }

        test("isolates files with syntax errors and reports them") {
            val dir =
                newProject(
                    "Good.kt" to specWithSmell,
                    "Broken.kt" to "class Broken { fun x() { if (true) { println(1) ",
                )
            try {
                val runner = KotSniffRunner(KotSniffEngine.createDefault())
                val summary = runner.scanDirectory(dir)

                summary.failedFiles.map { it.filePath } shouldContain "Broken.kt"
                val failure = summary.failedFiles.single { it.filePath == "Broken.kt" }
                failure.reason shouldBe "syntax error"
                failure.line shouldBe 1
                failure.describe() shouldBe "syntax error at line 1: ${failure.message}"
                // Diagnostics only come from the valid file.
                summary.diagnostics.map { it.location.filePath }.toSet() shouldBe setOf("Good.kt")
            } finally {
                deleteRecursively(dir)
            }
        }

        test("a file too deeply nested to be read fails alone") {
            val dir = newProject("Good.kt" to specWithSmell, "Deep.kt" to "val x = " + List(50_000) { "1" }.joinToString(" + "))
            try {
                val summary = KotSniffRunner(KotSniffEngine.createDefault()).scanDirectory(dir)

                summary.failedFiles.single().filePath shouldBe "Deep.kt"
                summary.failedFiles.single().reason shouldBe "the code is nested too deeply"
                summary.diagnostics.map { it.location.filePath } shouldBe listOf("Good.kt")
            } finally {
                deleteRecursively(dir)
            }
        }

        test("invokes the progress callback once per analysed file") {
            val dir = newProject("A.kt" to specWithSmell, "B.kt" to specWithSmell)
            try {
                val runner = KotSniffRunner(KotSniffEngine.createDefault())
                val calls = AtomicInteger(0)
                val lastProcessed = AtomicInteger(0)
                runner.scanDirectory(dir) { processed, total ->
                    calls.incrementAndGet()
                    total shouldBe 2
                    lastProcessed.set(processed)
                }
                calls.get() shouldBe 2
                lastProcessed.get() shouldBe 2
            } finally {
                deleteRecursively(dir)
            }
        }

        test("keeps production code apart from test code in the totals") {
            val production = "package a\n\nfun x() = 1\n"
            val dir = newProject("src/main/kotlin/a/X.kt" to production, "src/test/kotlin/a/A.kt" to specWithSmell)
            try {
                val sources = KotSniffRunner(KotSniffEngine.createDefault()).scanDirectory(dir).sources
                sources.kotlinFiles shouldBe 2
                sources.testFiles shouldBe 1
                sources.testFileLines shouldBe specWithSmell.lines().size
                sources.kotlinLines shouldBe specWithSmell.lines().size + 4
                sources.tests shouldBe 1
                sources.containers shouldBe 0
            } finally {
                deleteRecursively(dir)
            }
        }

        test("ignores copies in build directories, but not packages called bin, out or build") {
            val spec = specWithSmell.substringAfter("\n\n")
            val dir =
                newProject(
                    "src/test/kotlin/com/acme/bin/A.kt" to "package com.acme.bin\n\n$spec",
                    "src/test/kotlin/com/acme/out/B.kt" to "package com.acme.out\n\n$spec",
                    "tests/build/C.kt" to "package tests.build\n\n$spec",
                    "bin/test/com/acme/A.kt" to "package com.acme\n\n$spec",
                    "app/out/test/com/acme/bin/A.kt" to "package com.acme.bin\n\n$spec",
                    "app/build/generated/src/test/kotlin/A.kt" to spec,
                    "node_modules/lib/A.kt" to spec,
                )
            try {
                val summary = KotSniffRunner(KotSniffEngine.createDefault()).scanDirectory(dir)
                summary.diagnostics.map { it.location.filePath } shouldBe
                    listOf("src/test/kotlin/com/acme/bin/A.kt", "src/test/kotlin/com/acme/out/B.kt", "tests/build/C.kt")
                summary.sources.ignoredBuildFiles shouldBe 4
            } finally {
                deleteRecursively(dir)
            }
        }

        test("resolves helpers and base classes between files, also when the root is a source set") {
            val files =
                arrayOf(
                    "src/test/kotlin/Base.kt" to "abstract class Base(body: FunSpec.() -> Unit) : FunSpec(body)",
                    "src/test/kotlin/Checks.kt" to "fun checkAll(x: Int) { x shouldBe 1 }",
                    "src/test/kotlin/Child.kt" to "class Child : Base({ test(\"a\") { checkAll(1) } })",
                )
            val dir = newProject(*files)
            try {
                val runner = KotSniffRunner(KotSniffEngine.createDefault())
                listOf(dir, File(dir, "src/test/kotlin")).forEach { root ->
                    val summary = runner.scanDirectory(root)
                    summary.sources.tests shouldBe 1
                    summary.diagnostics shouldBe emptyList()
                    summary.excluded.map { it.reason } shouldBe listOf(ExclusionReason.ASSERTION_IN_HELPER)
                }
            } finally {
                deleteRecursively(dir)
            }
        }

        test("the place where the project was cloned does not change the result") {
            val dir =
                newProject(
                    "src/test/project/src/main/kotlin/Checks.kt" to "fun check(x: Int) { x shouldBe 1 }",
                    "src/test/project/src/test/kotlin/S.kt" to "class S : FunSpec({ test(\"a\") { check(1) } })",
                )
            try {
                // `check` is production code, although the project is inside a directory called src/test.
                val summary = KotSniffRunner(KotSniffEngine.createDefault()).scanDirectory(File(dir, "src/test/project"))
                summary.excluded shouldBe emptyList()
                summary.diagnostics.map { it.ruleId } shouldBe listOf(TestSmell.UNKNOWN_TEST)
            } finally {
                deleteRecursively(dir)
            }
        }

        test("lists the specifications in which no test was recognised") {
            val style = "import io.kotest.core.spec.style.FunSpec\n"
            val dir =
                newProject(
                    "src/test/kotlin/Custom.kt" to "package p\n${style}\nclass Custom : FunSpec({ scenarioOf(\"a\") { } })",
                    "src/test/kotlin/Empty.kt" to "package p\n${style}class Empty : FunSpec({ context(\"c\") { } })",
                    "src/test/kotlin/Unknown.kt" to "class Unknown : CompanySpec({ run() })",
                    "src/test/kotlin/Found.kt" to
                        "package p\n${style}class Found : FunSpec({ test(\"a\") { } }) { companion object { val x = 1 } }",
                    "src/test/kotlin/Base.kt" to "package p\n${style}abstract class Base : FunSpec()",
                    "src/test/kotlin/Plain.kt" to "package p\nclass Plain { fun run() { } }",
                )
            try {
                val specs = KotSniffRunner(KotSniffEngine.createDefault()).scanDirectory(dir).specsWithoutTests
                specs shouldBe
                    listOf(
                        SpecWithoutTests("p.Custom", "src/test/kotlin/Custom.kt", 4, "FunSpec"),
                        SpecWithoutTests("p.Empty", "src/test/kotlin/Empty.kt", 3, "FunSpec"),
                        SpecWithoutTests("Unknown", "src/test/kotlin/Unknown.kt", 1, null),
                    )
            } finally {
                deleteRecursively(dir)
            }
        }

        test("tells where the tests of such a specification are, when they are in another declaration") {
            val imports = "package p\nimport io.kotest.core.spec.style.FunSpec\n"
            val dir =
                newProject(
                    "src/test/kotlin/A.kt" to "${imports}class A : FunSpec(body())",
                    "src/test/kotlin/B.kt" to "${imports}class B : FunSpec(Bodies.main)",
                    "src/test/kotlin/C.kt" to "${imports}class C : Contract()",
                    "src/test/kotlin/D.kt" to "${imports}class D : FunSpec({ shared() })",
                    "src/test/kotlin/E.kt" to "${imports}class E : FunSpec({ include(factory) })",
                    "src/test/kotlin/Shared.kt" to
                        "${imports}fun body(): FunSpec.() -> Unit = { test(\"a\") { } }\n" +
                        "object Bodies { val main: FunSpec.() -> Unit = { test(\"b\") { } } }\n" +
                        "abstract class Contract : FunSpec({ test(\"c\") { } })\nfun FunSpec.shared() { test(\"d\") { } }\n" +
                        "val factory = funSpec { test(\"e\") { } }",
                )
            try {
                val summary = KotSniffRunner(KotSniffEngine.createDefault()).scanDirectory(dir)
                summary.specsWithoutTests.map { it.spec to it.testsDeclaredIn } shouldBe
                    listOf(
                        "p.A" to listOf("p.body"),
                        "p.B" to listOf("p.Bodies.main"),
                        "p.C" to listOf("p.Contract"),
                        "p.D" to listOf("p.shared"),
                        "p.E" to listOf("p.factory"),
                    )
                summary.sources.tests shouldBe 5
            } finally {
                deleteRecursively(dir)
            }
        }

        test("respects exclusion globs and counts ignored files") {
            val dir = newProject("Keep.kt" to specWithSmell, "Generated.kt" to specWithSmell)
            try {
                val runner = KotSniffRunner(KotSniffEngine.createDefault())
                val summary = runner.scanDirectory(dir, excludePatterns = listOf("**/Generated.kt"))

                summary.sources.kotlinFiles shouldBe 1
                summary.sources.ignoredFiles shouldBe 1
                summary.sources.ignoredBuildFiles shouldBe 0
            } finally {
                deleteRecursively(dir)
            }
        }
    })
