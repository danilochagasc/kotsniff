package br.com.kotsniff.cli.commands

import br.com.kotsniff.cli.execute
import com.github.ajalt.clikt.testing.CliktCommandTestResult
import com.github.ajalt.clikt.testing.test
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** End-to-end checks of the command: options, configuration file, exit code and JSON report. */
class AnalyzeCommandTest :
    FunSpec({
        val spec =
            """
            class S : FunSpec({
                test("waits") {
                    delay(10)
                    x shouldBe y
                }
                test("cleans up") {
                    try { x shouldBe y } finally { close() }
                }
            })
            """.trimIndent()

        fun project(config: String? = null): File {
            val dir =
                File.createTempFile("kotsniff-command", "").apply {
                    delete()
                    mkdirs()
                }
            File(dir, "S.kt").writeText(spec)
            config?.let { File(dir, "kotsniff.json").writeText(it) }
            return dir
        }

        fun run(
            dir: File,
            vararg options: String,
        ): Pair<CliktCommandTestResult, JsonObject?> {
            val output = File(dir, "report.json")
            val arguments = listOf("-p", dir.path, "-f", "json", "-o", output.path, "--no-color") + options
            val result = AnalyzeCommand().test(arguments)
            return result to output.takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
        }

        fun JsonObject.occurrences() = getValue("occurrences").jsonPrimitive.int

        test("delay is analysed by default; the command line wins over the file") {
            run(project()).second!!.occurrences() shouldBe 1
            run(project(), "--no-report-delay").second!!.occurrences() shouldBe 0
            run(project("""{ "reportDelay": false }""")).second!!.occurrences() shouldBe 0
            run(project("""{ "reportDelay": false }"""), "--report-delay").second!!.occurrences() shouldBe 1
            run(project("""{ "reportDelay": true }"""), "--no-report-delay").second!!.occurrences() shouldBe 0
        }

        test("a configuration of version 0.2.0 that cites the removed rule warns and still works") {
            val old =
                """{ "maxAssertions": 5, "disabledRules": ["ASSERTION_ROULETTE"], "severities": { "Assertion Roulette": "low" } }"""
            val (result, report) = run(project(old))
            result.statusCode shouldBe 1
            result.stdout shouldContain "'maxAssertions' was removed"
            result.stdout shouldContain "'ASSERTION_ROULETTE' (disabled rules) was removed"
            result.stdout shouldContain "'Assertion Roulette' (config) was removed"
            report!!.occurrences() shouldBe 1
        }

        test("exclusions are reported but do not affect the exit code") {
            val (result, report) = run(project(), "--no-report-delay")
            result.statusCode shouldBe 0
            val excluded =
                report!!
                    .getValue("excludedCandidates")
                    .jsonArray
                    .single()
                    .jsonObject
            excluded.getValue("reason").jsonPrimitive.content shouldBe "RESOURCE_CLEANUP_ONLY"
            excluded
                .getValue("testBlock")
                .jsonObject
                .getValue("name")
                .jsonPrimitive.content shouldBe "cleans up"
        }

        test("the report records the effective configuration") {
            val dir = project("""{ "allowedNumbers": ["404", "abc"], "assertionFunctions": ["checkThat"] }""")
            val (result, report) = run(dir, "--no-report-delay", "--disable-rule", "sleepy_test")
            val configuration = report!!.getValue("configuration").jsonObject
            configuration.getValue("reportDelay").jsonPrimitive.boolean shouldBe false
            configuration.getValue("allowedNumbers").jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("-1", "0", "1", "2", "404")
            configuration.getValue("disabledRules").jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("SLEEPY_TEST")
            configuration.getValue("assertionFunctions").jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("checkThat")
            report.getValue("schemaVersion").jsonPrimitive.int shouldBe 3
            result.stdout shouldContain "'abc' is not a number"
        }

        test("the default allowed numbers can be dropped, by option or by file") {
            fun allowed(report: JsonObject?) =
                report!!
                    .getValue("configuration")
                    .jsonObject
                    .getValue("allowedNumbers")
                    .jsonArray
                    .map { it.jsonPrimitive.content }
            allowed(run(project(), "--no-default-allowed-numbers", "--allowed-number", "0").second) shouldBe listOf("0")
            allowed(run(project("""{ "defaultAllowedNumbers": false, "allowedNumbers": ["1", "0"] }""")).second) shouldBe listOf("0", "1")
        }

        test("two runs differ only in the elapsed time, in every format") {
            val dir = project()
            listOf("json", "markdown", "text", "html", "sarif").forEach { format ->
                fun output(name: String): String {
                    val file = File(dir.parentFile, "${dir.name}-$name.$format")
                    AnalyzeCommand().test(listOf("-p", dir.path, "-f", format, "-o", file.path, "-q"))
                    return file.readText().also { file.delete() }.replace(Regex("\\d+ms|\"timeTakenMs\": \\d+"), "TIME")
                }
                output("first") shouldBe output("second")
            }
        }

        test("a configuration file given explicitly must exist") {
            val dir = project()
            val (result, report) = run(dir, "--config", File(dir, "missing.json").path)
            result.statusCode shouldBe 2
            result.stderr shouldContain "missing.json"
            report shouldBe null
        }

        test("the directory of the report is created; a report that cannot be written is an error") {
            val dir = project()
            val nested = File(dir, "new/place/report.md")
            AnalyzeCommand().test(listOf("-p", dir.path, "-o", nested.path, "--no-fail")).statusCode shouldBe 0
            nested.exists() shouldBe true
            val result = AnalyzeCommand().test(listOf("-p", dir.path, "-o", dir.path, "--no-fail"))
            result.statusCode shouldBe 2
            result.stderr shouldContain "Could not write the report"
        }

        test("an option that cannot be understood is an error, not a finding") {
            execute(arrayOf("-f", "xml")) shouldBe 2
            execute(arrayOf("--no-such-option")) shouldBe 2
            execute(arrayOf("--help")) shouldBe 0
            execute(arrayOf("-p", project().path, "-q")) shouldBe 1
        }

        test("quiet prints only the path of the report") {
            val dir = project()
            val (result, _) = run(dir, "-q")
            result.stdout.trim() shouldBe File(dir, "report.json").absolutePath
        }

        test("a number too large to exist in Kotlin is refused, not a crash") {
            val (result, _) = run(project(), "--allowed-number", "1e99999999999")
            result.statusCode shouldBe 1
            result.stdout shouldContain "is not a number"
        }

        test("the summary separates production code, tests, instances and occurrences") {
            val (result, _) = run(project())
            result.stdout shouldContain "Files with Kotest tests: 1"
            result.stdout shouldContain "1 instance(s)"
            result.stdout shouldNotContain "Found"
        }
    })
