package br.com.kotsniff.analyzer

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** EXPECTS_EXCEPTION is only for a `try` that fails the test when nothing is thrown. */
class ExpectedExceptionTest :
    FunSpec({
        fun pattern(
            body: String,
            import: String = "io.kotest.assertions.failure",
        ): String? {
            val code = "import $import\nclass S : FunSpec({ test(\"a\") { x shouldBe 1\n$body } })"
            return KotSniffEngine
                .createDefault()
                .analyze(code, "S.kt")
                .single()
                .metadata["pattern"]
        }

        test("failure() of Kotest creates an AssertionError, which a handler of Exception does not catch") {
            val handlers = "catch (e: Foo) { e.message shouldBe y } catch (e: Exception) { throw failure(\"y\") }"
            pattern("try { run()\nthrow failure(\"x\") } $handlers") shouldBe "EXPECTS_EXCEPTION"
            pattern("try { run()\nthrow failure(\"x\") } catch (e: Throwable) { }") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run()\nthrow failure(\"x\") } catch (e: AssertionError) { }") shouldBe "IGNORES_OR_LOGS"
            // A function of the project with this name may create any exception.
            pattern("try { run()\nthrow failure(\"x\") } catch (e: Exception) { }", "com.acme.failure") shouldBe "IGNORES_OR_LOGS"
        }

        test("shouldFail fails depending on its block, so it does not expect the exception of the try") {
            pattern("try { shouldFail { run() } } catch (e: Foo) { }") shouldBe "IGNORES_OR_LOGS"
        }

        test("an assertion that contradicts itself always fails") {
            pattern("try { run()\nassertTrue(false) } catch (e: Foo) { }") shouldBe "EXPECTS_EXCEPTION"
            pattern("try { run()\nassertFalse(true, \"x\") } catch (e: Foo) { }") shouldBe "EXPECTS_EXCEPTION"
            pattern("try { run()\nassertTrue(done) } catch (e: Foo) { }") shouldBe "IGNORES_OR_LOGS"
        }

        test("a handler that only returns skips the failure written right after the try") {
            listOf("fail(\"x\")", "error(\"x\")", "throw AssertionError(\"x\")", "assertFalse(true)").forEach { failure ->
                pattern("try { run() } catch (e: Foo) { return@test }\n$failure") shouldBe "EXPECTS_EXCEPTION"
            }
            pattern("try { run() } catch (e: Throwable) { return@test }\nfail(\"x\")") shouldBe "EXPECTS_EXCEPTION"
        }

        test("the exception is not expected when the failure may be skipped without it, or reached with it") {
            pattern("try { run() } catch (e: Foo) { return@test }") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run() } catch (e: Foo) { return@test }\nrun()\nfail(\"x\")") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run() } catch (e: Foo) { log(e) }\nfail(\"x\")") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run() } catch (e: Foo) { return@test } catch (e: Bar) { }\nfail(\"x\")") shouldBe "IGNORES_OR_LOGS"
        }

        test("a handler that rethrows does not make the exception expected") {
            pattern("try { run() } catch (e: Foo) { throw e }") shouldBe "RETHROWS"
            pattern("try { run()\nthrow Foo() } catch (e: Foo) { throw e }") shouldBe "RETHROWS"
        }
    })
