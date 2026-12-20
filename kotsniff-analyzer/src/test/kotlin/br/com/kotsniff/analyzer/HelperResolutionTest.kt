package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.ExclusionReason.ASSERTION_IN_HELPER
import br.com.kotsniff.core.enums.TestSmell.UNKNOWN_TEST
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Unknown Test looks for assertions in helper functions, and only when the function is certain. */
class HelperResolutionTest :
    FunSpec({
        val engine = KotSniffEngine.createDefault()

        /** Analyses a spec whose only test is [call], together with [others]; returns the result of the spec. */
        fun analyze(
            call: String,
            vararg others: Pair<String, String>,
            header: String = "package app",
            members: String = "",
        ): FileAnalysisResult {
            val spec = "$header\n\nclass S : FunSpec() {\n$members\n init { test(\"a\") { $call } }\n}"
            val files = listOf(SourceFile("src/test/kotlin/S.kt", spec)) + others.map { SourceFile(it.first, it.second) }
            return engine.analyzeProject(files).first()
        }

        fun FileAnalysisResult.isHelper() = diagnostics.isEmpty() && excluded.map { it.reason } == listOf(ASSERTION_IN_HELPER)

        fun FileAnalysisResult.isUnknown() = diagnostics.map { it.ruleId } == listOf(UNKNOWN_TEST) && excluded.isEmpty()

        val checks = "src/test/kotlin/Checks.kt"

        test("a helper in the same package is followed, with its name and place") {
            val result = analyze("check(1)", checks to "package app\n\nfun check(x: Int) { x shouldBe 1 }")
            result.isHelper() shouldBe true
            result.excluded.single().metadata shouldBe mapOf("helper" to "app.check", "helperLocation" to "$checks:3")
        }

        test("a function of a companion block is called through the class") {
            val source = "package app\nclass Checks { companion { fun check(x: Int) { x shouldBe 1 } } }"
            analyze("Checks.check(1)", checks to source).isHelper() shouldBe true
        }

        test("a helper that only calls others is followed, and recursion ends") {
            val source =
                """
                package app
                fun a(n: Int) = b(n)
                fun b(n: Int) { if (n > 0) a(n - 1) else c(n) }
                fun c(n: Int) { n shouldBe 0 }
                """.trimIndent()
            analyze("a(3)", checks to source).isHelper() shouldBe true
            analyze("a(3)", checks to "package app\nfun a(n: Int) { b(n) }\nfun b(n: Int) { a(n) }").isUnknown() shouldBe true
        }

        test("the number of arguments, with defaults, vararg and trailing lambda, tells overloads apart") {
            val source =
                """
                package app
                fun check(x: Int) = println(x)
                fun check(x: Int, y: Int, tolerance: Int = 0) { x shouldBe y }
                fun checkEach(vararg xs: Int, block: (Int) -> Unit) { xs.size shouldBe 1 }
                """.trimIndent()
            analyze("check(1)", checks to source).isUnknown() shouldBe true
            analyze("check(1, 2)", checks to source).isHelper() shouldBe true
            analyze("check(1, 2, 3)", checks to source).isHelper() shouldBe true
            analyze("check(1, 2, 3, 4)", checks to source).isUnknown() shouldBe true
            analyze("check(x = 1, other = 2)", checks to source).isUnknown() shouldBe true
            analyze("checkEach(1, 2, 3) { }", checks to source).isHelper() shouldBe true
        }

        test("imports decide between packages") {
            val asserts = "src/test/kotlin/one/A.kt" to "package one\nfun check() { x shouldBe 1 }"
            val silent = "src/test/kotlin/two/B.kt" to "package two\nfun check() { println() }"
            analyze("check()", asserts, silent).isUnknown() shouldBe true
            analyze("check()", asserts, silent, header = "package app\nimport one.check").isHelper() shouldBe true
            analyze("check()", asserts, silent, header = "package app\nimport two.check").isUnknown() shouldBe true
            analyze("check()", asserts, silent, header = "package app\nimport one.*").isHelper() shouldBe true
            analyze("verifyIt()", asserts, header = "package app\nimport one.check as verifyIt").isHelper() shouldBe true
            analyze("check()", asserts, header = "package one\nimport com.library.check").isUnknown() shouldBe true
        }

        test("members are found in the class, its base classes and its companion") {
            val base = "src/test/kotlin/Base.kt" to "package app\nabstract class Base : FunSpec() { fun checkBase() { x shouldBe 1 } }"
            analyze("check()", members = "private fun check() { x shouldBe 1 }").isHelper() shouldBe true
            analyze("this.check()", members = "private fun check() { x shouldBe 1 }").isHelper() shouldBe true
            analyze("check()", members = "companion object { fun check() { x shouldBe 1 } }").isHelper() shouldBe true
            val derived = SourceFile("src/test/kotlin/D.kt", "package app\nclass D : Base() { init { test(\"a\") { checkBase() } } }")
            val (result) = engine.analyzeProject(listOf(derived, SourceFile(base.first, base.second)))
            result.isHelper() shouldBe true
        }

        test("local functions and lambdas kept in variables are helpers") {
            analyze("fun check(n: Int) { n shouldBe 1 }\n check(1)").diagnostics shouldBe emptyList()
            val lambda = "class S : StringSpec({\n val check = { n: Int -> n shouldBe 1 }\n \"a\" { check(1) }\n})"
            engine.analyzeDetailed(lambda, "S.kt").isHelper() shouldBe true
        }

        test("with a receiver, only explicit names, evident types and extensions are resolved") {
            val source =
                """
                package app
                object Checks { fun run() { x shouldBe 1 } }
                class Robot { fun run() { x shouldBe 1 } }
                fun String.verifyText() { this shouldBe "a" }
                """.trimIndent()
            analyze("Checks.run()", checks to source).isHelper() shouldBe true
            analyze("Robot().run()", checks to source).isHelper() shouldBe true
            analyze("val robot = Robot()\n robot.run()", checks to source).isHelper() shouldBe true
            analyze("robot.run()", checks to source, members = "lateinit var robot: Robot").isHelper() shouldBe true
            analyze("text.verifyText()", checks to source).isHelper() shouldBe true
            // The type of these receivers is not evident.
            analyze("robot.run()", checks to source).isUnknown() shouldBe true
            analyze("createRobot().run()", checks to source).isUnknown() shouldBe true
        }

        test("a domain method that shares the name of an asserting function does not exclude the finding") {
            val cleaner = checks to "package app\nclass Cleaner { fun remove() { x shouldBe 1 }\n fun close() { y shouldBe 1 } }"
            analyze("order.remove()\n connection.close()", cleaner).isUnknown() shouldBe true
        }

        test("only test code counts as a helper") {
            val source = "package app\nfun check() { x shouldBe 1 }"
            listOf(
                "src/test/kotlin/C.kt",
                "src/testFixtures/kotlin/C.kt",
                "src/jvmTest/kotlin/C.kt",
                "app-testing/src/main/kotlin/C.kt",
            ).forEach { analyze("check()", it to source).isHelper() shouldBe true }
            analyze("check()", "src/main/kotlin/C.kt" to source).isUnknown() shouldBe true
            // A package called `test` does not make production code a helper.
            analyze("check()", "src/main/kotlin/app/test/C.kt" to source).isUnknown() shouldBe true
        }

        test("when the candidates disagree the finding is kept and the doubt is recorded") {
            val source = "package app\nfun check(x: Int) { x shouldBe 1 }\nfun check(x: String) { println(x) }"
            val finding = analyze("check(y)", checks to source).diagnostics.single()
            finding.metadata["requiresConfirmation"] shouldBe "true"
            finding.metadata["helperCandidates"] shouldBe "$checks:2, $checks:3"
            finding.relatedLocations.map { it.line } shouldContainExactly listOf(2, 3)
        }

        test("a helper called only to record a stub is not executed") {
            analyze("every { check() } returns Unit", checks to "package app\nfun check() { x shouldBe 1 }").isUnknown() shouldBe true
        }

        test("a matcher declared by the project is an assertion if its body asserts, also on an implicit receiver") {
            val source =
                """
                package app
                fun Molecule.shouldHaveAtom(name: String) { atoms shouldContain name }
                fun Policy.shouldRefund() = days < 30
                """.trimIndent()
            val matcher = analyze("molecule.apply { shouldHaveAtom(\"H\") }", checks to source)
            matcher.diagnostics shouldBe emptyList()
            matcher.excluded shouldBe emptyList()
            analyze("molecule.shouldHaveAtom(\"H\")", checks to source).diagnostics shouldBe emptyList()
            analyze("policy.shouldRefund()", checks to source).isUnknown() shouldBe true
            analyze("with(policy) { shouldRefund() }", checks to source).isUnknown() shouldBe true
            analyze("policy.shouldRefund()", "src/main/kotlin/P.kt" to "class Policy { fun shouldRefund() = true }").isUnknown() shouldBe
                true
        }

        test("a project overload that delegates to the imported matcher of the same name still asserts") {
            val member = "private infix fun Set<Key>?.shouldBe(expected: Set<Key>) { names(this) shouldBe names(expected) }"
            val explicit = analyze("load() shouldBe keys", header = "package app\nimport io.kotest.matchers.shouldBe", members = member)
            explicit.diagnostics shouldBe emptyList()
            val wildcard = analyze("load() shouldBe keys", header = "package app\nimport io.kotest.matchers.*", members = member)
            wildcard.diagnostics shouldBe emptyList()
        }

        test("functions configured by the user assert, by simple and by qualified name") {
            fun diagnose(
                functions: Set<String>,
                header: String,
            ) = KotSniffEngine
                .createDefault(AnalysisSettings(assertionFunctions = functions))
                .analyze("$header\nclass S : FunSpec({ test(\"a\") { checkThat(x) } })", "S.kt")
                .size
            diagnose(emptySet(), "") shouldBe 1
            diagnose(setOf("checkThat"), "") shouldBe 0
            diagnose(setOf("com.acme.checkThat"), "import com.acme.checkThat") shouldBe 0
            diagnose(setOf("com.acme.checkThat"), "import com.acme.*") shouldBe 0
            diagnose(setOf("com.acme.checkThat"), "import com.other.checkThat") shouldBe 1
        }

        test("a callable reference given to a function is followed like a lambda") {
            val source =
                """
                package app
                object Checks { fun run(x: Int) { x shouldBe 1 } }
                fun check(x: Int) { x shouldBe 1 }
                fun log(x: Int) { println(x) }
                fun User.verifyName() { name shouldBe "a" }
                fun Map.Entry<String, Int>.verifyEntry() { value shouldBe 1 }
                fun checkAllOf(xs: List<Int>) = xs.forEach(::check)
                """.trimIndent()
            analyze("xs.forEach(::check)", checks to source).isHelper() shouldBe true
            analyze("xs.forEach(action = ::check)", checks to source).isHelper() shouldBe true
            analyze("xs.forEach(Checks::run)", checks to source).isHelper() shouldBe true
            analyze("users.forEach(User::verifyName)", checks to source).isHelper() shouldBe true
            analyze("map.forEach(Map.Entry::verifyEntry)", checks to source).isHelper() shouldBe true
            analyze("xs.forEach(this::own)", members = "private fun own(x: Int) { x shouldBe 1 }").isHelper() shouldBe true
            analyze("checkAllOf(xs)", checks to source).isHelper() shouldBe true
            analyze("xs.forEach(::log)", checks to source).isUnknown() shouldBe true
            // Nothing shows that a reference that is only stored is called.
            analyze("val f = ::check", checks to source).isUnknown() shouldBe true
            analyze("xs.forEach(robot::check)", checks to source).isUnknown() shouldBe true
        }

        test("a reference to overloads that disagree keeps the finding with the doubt") {
            val source = "package app\nfun check(x: Int) { x shouldBe 1 }\nfun check(x: String, y: Int) { println(x) }"
            analyze("xs.forEach(::check)", checks to source).diagnostics.single().metadata["requiresConfirmation"] shouldBe "true"
        }

        test("a helper that may finish without asserting is excluded and marked") {
            fun mark(
                body: String,
                more: String = "",
            ): String? {
                val result = analyze("check(x)", checks to "package app\nfun check(x: Int) { $body }\n$more")
                result.isHelper() shouldBe true
                return result.excluded.single().metadata["assertionMayNotRun"]
            }
            listOf(
                "if (release) x shouldBe 1",
                "if (release) { x shouldBe 1 } else { println() }",
                "when (x) { 1 -> x shouldBe 1 }",
                "if (!release) return\n x shouldBe 1",
                "val y = find(x) ?: return\n y shouldBe 1",
                "find(x)?.let { it shouldBe 1 }",
                "release && verifyAll { m.f() }",
                "try { run() } catch (e: Exception) { e.message shouldBe x }",
                "try { run()\n x shouldBe 1 } catch (e: Exception) { println(e) }",
                "try { run()\n fail(\"x\") } catch (e: Throwable) { println(e) }",
                "x?.shouldBe(1)",
                "xs.forEach { if (it == x) return@check }\n x shouldBe 1",
                "xs.forEach outer@{ ys -> ys.forEach { if (it == x) return@outer }\n x shouldBe 1 }",
                "for (y in xs) { if (y == x) continue\n y shouldBe 1 }",
                "if (release) { println()\n return }\n x shouldBe 1",
                "if (release) { if (x > 1) return\n throw Foo() } else x shouldBe 1",
                "every { m.f() } answers { throw Foo() }\n if (release) x shouldBe 1",
            ).forEach { mark(it) shouldBe "true" }
            mark("other(x)", "fun other(x: Int) { if (release) x shouldBe 1 }") shouldBe "true"
            mark("if (x > 0) check(x - 1) else if (release) x shouldBe 1") shouldBe "true"
            listOf(
                "x shouldBe 1",
                "if (release) println()\n x shouldBe 1",
                "if (release) x shouldBe 1 else x shouldBe 2",
                "when (x) { 1 -> x shouldBe 1\n else -> x shouldBe 2 }",
                "if (isValid(x)) return\n else x shouldBe 2\n".replace("return", "x shouldBe 3"),
                "xs.forEach { if (it == x) return@forEach }\n x shouldBe 1",
                "xs.forEach { it shouldBe x }",
                "try { x shouldBe 1 } finally { close() }",
                "x?.name shouldBe y",
                "try { x shouldBe 1 } catch (e: Throwable) { println(e)\n throw e }",
                "try { run()\n fail(\"x\") } catch (e: Foo) { println(e) }",
                "try { run() } catch (e: Foo) { println(e) } finally { x shouldBe 1 }",
                "when (x) { 1 -> x shouldBe 1\n else -> throw Foo() }",
                "if (release) x shouldBe 1 else error(\"x\")",
                "if (release) { x shouldBe 1\n return }\n x shouldBe 2",
                "for (y in xs) { if (y == x) break }\n x shouldBe 1",
                "for (y in xs) { y shouldBe 1 }",
            ).forEach { mark(it) shouldBe null }
            mark("other(x)", "fun other(x: Int) { x shouldBe 1 }") shouldBe null
        }

        test("the mark is not used when another helper of the test always asserts") {
            val source = "package app\nfun maybe() { if (release) x shouldBe 1 }\nfun always() { x shouldBe 1 }"
            val excluded = analyze("maybe()\n always()", checks to source).excluded.single()
            excluded.metadata["helper"] shouldBe "app.always"
            excluded.metadata["assertionMayNotRun"] shouldBe null
        }

        test("a test with an empty body is marked") {
            analyze("").diagnostics.single().metadata["emptyBody"] shouldBe "true"
            analyze("/* todo */").diagnostics.single().metadata["emptyBody"] shouldBe "true"
            analyze("run()").diagnostics.single().metadata["emptyBody"] shouldBe null
        }

        test("the explanation names the helper") {
            val result = analyze("check()", checks to "package app\nfun check() { x shouldBe 1 }")
            result.excluded.single().explanation shouldContain "app.check"
        }
    })
