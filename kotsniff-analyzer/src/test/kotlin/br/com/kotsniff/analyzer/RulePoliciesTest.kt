package br.com.kotsniff.analyzer

import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.ExclusionReason.DIFFERENT_EXECUTION_FLOW
import br.com.kotsniff.core.enums.ExclusionReason.DIFFERENT_SCOPE
import br.com.kotsniff.core.enums.ExclusionReason.SIMULATED_DURATION
import br.com.kotsniff.core.enums.ExclusionReason.STATE_MAY_CHANGE
import br.com.kotsniff.core.enums.ExclusionReason.VALUE_PRODUCING_CONDITIONAL
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.enums.TestSmell.CONDITIONAL_TEST_LOGIC
import br.com.kotsniff.core.enums.TestSmell.DUPLICATE_ASSERT
import br.com.kotsniff.core.enums.TestSmell.EXCEPTION_HANDLING
import br.com.kotsniff.core.enums.TestSmell.MAGIC_NUMBER_TEST
import br.com.kotsniff.core.enums.TestSmell.SLEEPY_TEST
import br.com.kotsniff.core.models.Diagnostic
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Positive, negative and borderline cases of each rule, one policy per test. */
class RulePoliciesTest :
    FunSpec({
        /** What one rule concluded: the findings and the reasons of the exclusions. */
        class Outcome(
            val findings: List<Diagnostic>,
            val excluded: List<ExclusionReason>,
        )

        fun inspect(
            rule: TestSmell,
            body: String,
            vararg others: SourceFile,
            header: String = "",
            settings: AnalysisSettings = AnalysisSettings(),
        ): Outcome {
            val spec = SourceFile("src/test/kotlin/S.kt", "$header\nclass S : FunSpec({\n test(\"a\") {\n$body\n}\n})")
            val result = KotSniffEngine.createDefault(settings).analyzeProject(listOf(spec) + others).first()
            result.hasSyntaxErrors shouldBe false
            return Outcome(result.diagnostics.filter { it.ruleId == rule }, result.excluded.filter { it.ruleId == rule }.map { it.reason })
        }

        // -------------------------------------------------------- Duplicate Assert

        fun duplicate(
            body: String,
            vararg others: SourceFile,
        ) = inspect(DUPLICATE_ASSERT, body, *others)

        test("duplicates separated only by reads are reported once, with every place") {
            val found =
                duplicate(
                    "x shouldBe y\nval n = xs.size\nx.shouldBe(y)\nx  shouldBe  y // again\nitems.getFirst() shouldBe z\nx shouldBe y",
                )
            val finding = found.findings.single()
            finding.metadata["repetitions"] shouldBe "3"
            finding.relatedLocations.map { it.line } shouldBe listOf(4, 7, 9)
            finding.location.line shouldBe 7
            finding.metadata["requiresConfirmation"] shouldBe null
        }

        test("anything that may change the state separates two equal assertions") {
            listOf(
                "service.run()",
                "x = 2",
                "x += 2",
                "n++",
                "admin.deleteTopic(topic).isSuccess shouldBe true",
                "shouldThrow<Foo> { service.run() }",
                "counter.getAndIncrement() shouldBe 1",
                "cache.getOrPut(k) { v }",
                "delay(10)",
                "repeat(2) { service.run() }",
                "a connectTo b",
                "ids.map(::save)",
                "ids.map(repo::save)",
                "ids.map(this::save) shouldBe z",
                "eventually(limit) { z shouldBe 1 }",
                "continually(limit) { z shouldBe 1 }",
            ).forEach { between ->
                val result = duplicate("x shouldBe y\n$between\nx shouldBe y")
                result.findings shouldBe emptyList()
                result.excluded shouldBe listOf(STATE_MAY_CHANGE)
            }
        }

        test("reads do not separate two equal assertions") {
            listOf(
                "val z = order.total",
                "order.isPaid shouldBe true",
                "order.getTotal() shouldBe 1",
                "xs.map { it.name }.filter { it.isNotEmpty() } shouldBe names",
                "println(x)",
                "verify { repo.save(any()) }",
                "withClue(\"z\") { z shouldBe 1 }",
                "val later = { service.run() }",
                "val m = a to listOf(b, c)",
                "val first = xs[0]",
                "val names = users.map(User::name)",
                "val sizes = xs.map(::listOf)",
                "val f = ::save",
            ).forEach { between -> duplicate("x shouldBe y\n$between\nx shouldBe y").findings.size shouldBe 1 }
        }

        test("constructors are reads only for classes that just hold values") {
            val types = SourceFile("src/main/kotlin/T.kt", "data class Money(val v: Int)\nclass Server(val port: Int)")
            duplicate("x shouldBe y\nval m = Money(1)\nx shouldBe y", types).findings.size shouldBe 1
            duplicate("x shouldBe y\nval s = Server(1)\nx shouldBe y", types).excluded shouldBe listOf(STATE_MAY_CHANGE)
        }

        test("a reference to a function of the project is told from a reference to a property") {
            val type = SourceFile("src/main/kotlin/U.kt", "class User(var name: String) { fun rename() { name = \"\" } }")
            duplicate("x shouldBe y\nusers.map(User::rename)\nx shouldBe y", type).excluded shouldBe listOf(STATE_MAY_CHANGE)
            duplicate("x shouldBe y\nusers.map(User::name)\nx shouldBe y", type).findings.size shouldBe 1
        }

        test("a call around the first assertion runs between the two") {
            duplicate("use(x.shouldNotBeNull())\nx.shouldNotBeNull()").excluded shouldBe listOf(STATE_MAY_CHANGE)
            duplicate("x.shouldNotBeNull()\nuse(x.shouldNotBeNull())").findings.size shouldBe 1
        }

        test("branches, receivers and coroutines are different scopes") {
            duplicate("a.apply { n shouldBe y }\nb.run { n shouldBe y }").excluded shouldBe listOf(DIFFERENT_SCOPE)
            duplicate("if (c) { x shouldBe y } else { x shouldBe y }").excluded shouldBe listOf(DIFFERENT_SCOPE)
            duplicate("if (c) x shouldBe y else x shouldBe y").excluded shouldBe listOf(DIFFERENT_SCOPE)
            duplicate("launch { x shouldBe y }\nlaunch { x shouldBe y }").excluded shouldBe listOf(DIFFERENT_EXECUTION_FLOW)
            duplicate("x shouldBe y\nval j = async { x shouldBe y }").excluded shouldBe listOf(DIFFERENT_EXECUTION_FLOW)
        }

        test("groups are compared inside and as a whole") {
            duplicate("withClue(\"a\") { x shouldBe y\n x shouldBe y }").findings.size shouldBe 1
            duplicate("withClue(\"a\") { x shouldBe y }\nwithClue(\"b\") { x shouldBe y }").excluded shouldBe listOf(DIFFERENT_SCOPE)
            val whole = duplicate("assertSoftly { x shouldBe y }\nassertSoftly { x shouldBe y }")
            whole.findings.single().codeSnippet shouldBe "assertSoftly { x shouldBe y }"
            whole.excluded shouldBe emptyList()
        }

        test("layout is ignored but the content of strings is not") {
            duplicate("x shouldBe \"a b\"\nx shouldBe \"a  b\"").findings shouldBe emptyList()
            duplicate("x shouldBe foo(a,b)\nx shouldBe foo( a, b )").findings.size shouldBe 1
        }

        // ------------------------------------------------------ Exception Handling

        fun pattern(body: String) =
            inspect(EXCEPTION_HANDLING, body)
                .findings
                .single()
                .metadata
                .getValue("pattern")

        test("exception handling is classified by what the test verifies") {
            pattern("try { run()\n fail(\"x\") } catch (e: Foo) { e.message shouldBe \"m\" }") shouldBe "EXPECTS_EXCEPTION"
            pattern("try { run()\n throw AssertionError(\"x\") } catch (e: Foo) { }") shouldBe "EXPECTS_EXCEPTION"
            pattern("try { run() } catch (e: Foo) { e.message shouldBe \"m\" }") shouldBe "VERIFIES_IF_THROWN"
            pattern("try { run() } catch (e: Foo) { println(e) }") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run() } catch (e: Foo) { }") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run() } catch (e: Foo) { log(e)\n throw e }") shouldBe "RETHROWS"
            pattern("var thrown = false\ntry { run() } catch (e: Foo) { thrown = true }\nthrown shouldBe true") shouldBe "CAPTURES_OUTCOME"
            pattern("val r = try { run() } catch (e: Foo) { null }\nr shouldBe null") shouldBe "CAPTURES_OUTCOME"
            pattern("try { run()\n Assertions.fail(\"x\") } catch (e: Foo) { }") shouldBe "EXPECTS_EXCEPTION"
            pattern("for (x in xs) try { run() } catch (e: Foo) { }") shouldBe "IGNORES_OR_LOGS"
            pattern("if (c) try { run() } catch (e: Foo) { }") shouldBe "IGNORES_OR_LOGS"
            pattern("val r = if (c) try { run() } catch (e: Foo) { null } else z") shouldBe "CAPTURES_OUTCOME"
            pattern("every { m.f() } answers { try { run() } catch (e: Foo) { null } }") shouldBe "IN_SUPPLIED_FUNCTION"
        }

        test("a failure caught by the same try does not count as expecting the exception") {
            val finding = inspect(EXCEPTION_HANDLING, "try { run()\n fail(\"x\") } catch (e: Throwable) { println(e) }").findings.single()
            finding.metadata["pattern"] shouldBe "IGNORES_OR_LOGS"
            finding.metadata["catchesOwnFailure"] shouldBe "true"
            pattern("try { run()\n error(\"x\") } catch (e: Exception) { }") shouldBe "IGNORES_OR_LOGS"
            pattern("try { run()\n fail(\"x\") } catch (e: Exception) { }") shouldBe "EXPECTS_EXCEPTION"
        }

        test("a try with catch and finally is still reported") {
            inspect(EXCEPTION_HANDLING, "try { run() } catch (e: Foo) { } finally { close() }").findings.size shouldBe 1
        }

        // ------------------------------------------------------------- Sleepy Test

        fun sleepy(
            body: String,
            vararg others: SourceFile,
            header: String = "",
        ) = inspect(SLEEPY_TEST, body, *others, header = header)

        fun purpose(body: String) = sleepy(body).findings.single().metadata["purpose"]

        test("every way to call the known waits is recognised") {
            listOf("Thread.sleep(1)", "java.lang.Thread.sleep(1)", "TimeUnit.DAYS.sleep(1)", "delay(1)", "kotlinx.coroutines.delay(1)")
                .forEach { sleepy(it).findings.single().codeSnippet shouldBe it }
            sleepy("sleep(1)", header = "import java.lang.Thread.sleep").findings.size shouldBe 1
            sleepy("SECONDS.sleep(1)", header = "import java.util.concurrent.TimeUnit.SECONDS").findings.size shouldBe 1
            sleepy("pause(1)", header = "import kotlinx.coroutines.delay as pause").findings.size shouldBe 1
        }

        test("domain methods called delay or sleep are not waits") {
            listOf("shipment.delay(3)", "bear.sleep(3)", "sleep(3)", "SECONDS.sleep(3)", "delay").forEach {
                sleepy(it).findings shouldBe
                    emptyList()
            }
            sleepy("delay(3)", header = "import com.acme.delay").findings shouldBe emptyList()
            sleepy("delay(3)", SourceFile("src/test/kotlin/D.kt", "fun delay(days: Int) = days")).findings shouldBe emptyList()
            sleepy("Thread.sleep(3)", header = "import com.acme.Thread").findings shouldBe emptyList()
        }

        test("the test waits when the call is in its own flow") {
            listOf(
                "delay(1)",
                "runBlocking { delay(1) }",
                "withContext(ctx) { repeat(3) { delay(1) } }",
                "for (i in 1..3) { delay(1) }",
                "x.apply { let { delay(1) } }",
                "shouldThrow<Foo> { delay(1) }",
                "fun pause() { delay(1) }\npause()",
            ).forEach { purpose(it) shouldBe "SYNCHRONIZATION" }
        }

        test("a wait inside a double or an implementation is simulated") {
            listOf(
                "coEvery { m.f() } coAnswers { delay(1)\n x }",
                "every { m.f() } answers { Thread.sleep(1)\n x }",
                "val slow = object : Source { override fun read() { Thread.sleep(1) } }",
                "class Slow : Source { override fun read() { Thread.sleep(1) } }",
                "coEvery { m.f() } coAnswers { launch { delay(1) } }",
            ).forEach {
                val result = sleepy(it)
                result.findings shouldBe emptyList()
                result.excluded shouldBe listOf(SIMULATED_DURATION)
            }
        }

        test("a function given to production code is simulated; given to a helper, it is undetermined") {
            val production =
                SourceFile(
                    "src/main/kotlin/P.kt",
                    "class Runner { fun run(limit: Int, task: () -> Unit) = task() }\nfun process(task: () -> Unit) = task()",
                )
            val helper = SourceFile("src/test/kotlin/H.kt", "fun later(task: () -> Unit) = task()")
            listOf(
                "process { Thread.sleep(1) }",
                "val runner = Runner()\nrunner.run(5) { Thread.sleep(1) }",
                "val task = { Thread.sleep(1) }\nRunner().run(5, task)",
                "fun task() { Thread.sleep(1) }\nprocess(::task)",
            ).forEach { sleepy(it, production).excluded shouldBe listOf(SIMULATED_DURATION) }
            sleepy("later { Thread.sleep(1) }", helper).findings.single().metadata["purpose"] shouldBe "UNDETERMINED"
        }

        test("what cannot be decided is reported as undetermined") {
            listOf("launch { delay(1) }", "client.handle { delay(1) }", "val f = { Thread.sleep(1) }", "thread { Thread.sleep(1) }")
                .forEach { purpose(it) shouldBe "UNDETERMINED" }
            sleepy("launch { delay(1) }").findings.single().metadata["runBy"] shouldBe "launch"
        }

        test("virtual time is recorded and does not exclude") {
            fun isVirtual(body: String) = sleepy(body).findings.single().metadata["virtualTime"]
            isVirtual("delay(1)") shouldBe "false"
            isVirtual("runTest { launch { delay(1) } }") shouldBe "true"
            isVirtual("runTest { withContext(Dispatchers.IO) { delay(1) } }") shouldBe "false"
            sleepy("runTest { Thread.sleep(1) }").findings.single().metadata["virtualTime"] shouldBe null

            fun inSpec(code: String) =
                KotSniffEngine
                    .createDefault()
                    .analyze(code, "S.kt")
                    .single { it.ruleId == SLEEPY_TEST }
                    .metadata["virtualTime"]
            inSpec("class S : FunSpec({ test(\"a\").config(coroutineTestScope = true) { delay(1) } })") shouldBe "true"
            inSpec("class S : FunSpec({ context(\"c\").config(coroutineTestScope = true) { test(\"a\") { delay(1) } } })") shouldBe "true"
            inSpec("class S : FunSpec({ coroutineTestScope = true\n test(\"a\") { delay(1) } })") shouldBe "true"
        }

        // -------------------------------------------------- Conditional Test Logic

        fun conditional(body: String) = inspect(CONDITIONAL_TEST_LOGIC, body)

        test("conditionals that choose what the test does are reported once per chain") {
            listOf(
                "if (a) run()",
                "if (a) run() else if (b) stop() else wait()",
                "when (a) { 1 -> run()\n else -> stop() }",
                "xs.forEach { if (it) run() else stop() }",
                "repeat(3) { if (a) run() else stop() }",
                "for (x in xs) if (x) run()",
                "x.also { if (a) run() else stop() }",
                "runBlocking { if (a) run() else stop() }",
                "xs.map { if (a) run()\n it }",
            ).forEach { conditional(it).findings.size shouldBe 1 }
        }

        test("a conditional whose value is used is excluded") {
            listOf(
                "val r = xs.map { when (it) { 1 -> a\n else -> b } }",
                "val r = xs.filter { if (a) it else !it }",
                "val r = run { if (a) b else c }",
                "use(x.let { if (a) b else c })",
                "every { m.f() } answers { if (a) throw Foo()\n b }",
                "coEvery { m.f() } coAnswers { if (a) b else c }",
                "forAll<Int> { if (it > 0) it == it else true }",
            ).forEach {
                val result = conditional(it)
                result.findings shouldBe emptyList()
                result.excluded shouldBe listOf(VALUE_PRODUCING_CONDITIONAL)
            }
        }

        test("a conditional used directly as an expression was never a candidate") {
            val result = conditional("val n = if (a) 1 else 2\nuse(when (a) { else -> 1 })")
            result.findings shouldBe emptyList()
            result.excluded shouldBe emptyList()
        }

        test("when the use of the value is unknown the finding is kept with the doubt") {
            conditional("client.handle { if (a) b else c }").findings.single().metadata["requiresConfirmation"] shouldBe "true"
            // Without an else there is no value to use.
            conditional("client.handle { if (a) b }").findings.single().metadata["requiresConfirmation"] shouldBe null
        }

        test("loops and throw are not conditional logic") {
            conditional("for (x in xs) { run(x) }\nwhile (a) { run() }\nthrow Foo()").findings shouldBe emptyList()
        }

        // ------------------------------------------------------- Magic Number Test

        fun numbers(
            body: String,
            allowed: Set<String>? = null,
        ): List<Diagnostic> {
            val settings = if (allowed == null) AnalysisSettings() else AnalysisSettings(allowedNumbers = allowed)
            return inspect(MAGIC_NUMBER_TEST, body, settings = settings).findings
        }

        test("allowed numbers are compared by value") {
            listOf("1", "1L", "1.0", "0x1", "1u", "0.0f", "-0.0", "2", "2.0", "0b10", "-1", "-1.0").forEach {
                numbers("x shouldBe $it") shouldBe
                    emptyList()
            }
            listOf("0xF", "0x100", "100", "1_00", "1e2", "-2", "3", "1.5", "18446744073709551615UL").forEach {
                numbers("x shouldBe $it").size shouldBe
                    1
            }
            numbers("x shouldBe 404.0", allowed = setOf("404")) shouldBe emptyList()
        }

        test("the sign is recorded and is part of the allowed value") {
            numbers("x shouldBe -5").single().metadata.let { it["value"] to it["sign"] } shouldBe ("-5" to "negative")
            numbers("x shouldBe -5", allowed = setOf("5")).size shouldBe 1
            numbers("x shouldBe -5", allowed = setOf("-5")) shouldBe emptyList()
            numbers("x shouldBe 5", allowed = setOf("-5")).size shouldBe 1
            // The minus sign applies to the whole `2.toLong()`.
            listOf("-2.toLong()", "-(2)", "-2.seconds").forEach { numbers("x shouldBe $it").single().metadata["value"] shouldBe "-2" }
            numbers("x shouldBe -1.toLong()") shouldBe emptyList()
            numbers("x shouldBe y - 5").single().metadata["sign"] shouldBe "positive"
        }

        test("the role of the literal is recorded and never excludes") {
            fun role(body: String) = numbers(body).single().metadata["role"]
            listOf(
                "x shouldBe 5",
                "x.shouldBe(5)",
                "x shouldBe Money(5)",
                "assertEquals(5, x)",
                "assert(x == 5)",
                "assertThat(x).isEqualTo(5)",
            ).forEach { role(it) shouldBe "EXPECTED_VALUE" }
            listOf("verify(exactly = 5) { m.f() }", "coVerify(atLeast = 5) { m.f() }", "verifyCount { 5 * { m.f() } }")
                .forEach { role(it) shouldBe "VERIFICATION_COUNT" }
            listOf("xs shouldHaveSize 5", "xs.shouldHaveSize(5)", "x shouldBe (y plusOrMinus 5)", "xs.forExactly(5) { it shouldBe y }")
                .forEach { role(it) shouldBe "MATCHER_ARGUMENT" }
            listOf("sum(5) shouldBe x", "xs[5] shouldBe x", "shouldThrow<Foo> { run(5) }", "assertEquals(x, sum(5))", "assert(isValid(5))")
                .forEach { role(it) shouldBe "INPUT" }
            role("x + 5 shouldBe y") shouldBe "OTHER"
            role("verify { m.f(5) }") shouldBe "EXPECTED_VALUE"
        }

        test("numbers outside assertions are not reported") {
            numbers("val x = sum(2, 3)\nx shouldBe y") shouldBe emptyList()
            numbers("val xs = listOf(7)\nxs.forAll { it shouldBe y }") shouldBe emptyList()
        }
    })
