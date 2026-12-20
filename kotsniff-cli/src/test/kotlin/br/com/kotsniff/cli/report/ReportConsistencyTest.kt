package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.TestReports
import br.com.kotsniff.cli.models.FailedFile
import br.com.kotsniff.core.enums.ExclusionReason
import br.com.kotsniff.core.enums.Severity
import br.com.kotsniff.core.enums.TestSmell
import br.com.kotsniff.core.models.ExcludedCandidate
import br.com.kotsniff.core.models.SpecWithoutTests
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Cross-format consistency: every report is produced from the same normalised
 * `Diagnostic` model, so counts and identifiers must agree, and SARIF URIs must
 * use forward slashes even for Windows paths.
 */
class ReportConsistencyTest :
    FunSpec({
        fun tempFile(suffix: String): File = File.createTempFile("kotsniff-report", suffix).apply { deleteOnExit() }

        // A Windows path with backslashes, plus a high-severity override.
        val diagnostic =
            TestReports
                .diagnostic(path = "src\\main\\kotlin\\Windows.kt", snippet = "if (x) y()", line = 4)
                .copy(severity = Severity.HIGH)
        val report = TestReports.single(diagnostic)

        test("counts and rule identifiers agree across formats") {
            val jsonFile = tempFile(".json")
            JsonReportGenerator().generate(report, jsonFile, jsonFile.parentFile)
            val json = Json.parseToJsonElement(jsonFile.readText()).jsonObject
            val jsonSmells = json["smells"]!!.jsonArray
            jsonSmells.size shouldBe 1
            jsonSmells[0].jsonObject["ruleId"]!!.jsonPrimitive.content shouldBe "CONDITIONAL_TEST_LOGIC"
            jsonSmells[0].jsonObject["severity"]!!.jsonPrimitive.content shouldBe "HIGH"

            val sarifFile = tempFile(".sarif")
            SarifReportGenerator().generate(report, sarifFile, sarifFile.parentFile)
            val sarif = Json.parseToJsonElement(sarifFile.readText()).jsonObject
            sarif["version"]!!.jsonPrimitive.content shouldBe "2.1.0"
            val results = sarif["runs"]!!.jsonArray[0].jsonObject["results"]!!.jsonArray
            results.size shouldBe 1
            results[0].jsonObject["ruleId"]!!.jsonPrimitive.content shouldBe "CONDITIONAL_TEST_LOGIC"

            val mdFile = tempFile(".md")
            MarkdownReportGenerator().generate(report, mdFile, mdFile.parentFile)
            mdFile.readText() shouldContain "Conditional Test Logic"

            val txtFile = tempFile(".txt")
            TextReportGenerator().generate(report, txtFile, txtFile.parentFile)
            txtFile.readText() shouldContain "Conditional Test Logic"

            val htmlFile = tempFile(".html")
            HtmlReportGenerator().generate(report, htmlFile, htmlFile.parentFile)
            htmlFile.readText() shouldContain "Conditional Test Logic"
        }

        test("instances group the occurrences of a smell in a block; every format states the same totals") {
            val inFirst = listOf(3, 4).map { TestReports.diagnostic(line = it).copy(testBlock = TestReports.block("first")) }
            val inSecond = TestReports.diagnostic(line = 9).copy(testBlock = TestReports.block("second", line = 8))
            val excluded =
                ExcludedCandidate(
                    ruleId = TestSmell.SLEEPY_TEST,
                    reason = ExclusionReason.SIMULATED_DURATION,
                    explanation = "run by a stub",
                    location = inSecond.location,
                    codeSnippet = "delay(1)",
                )
            val grouped = TestReports.of(inFirst + inSecond, listOf(excluded))
            grouped.instances shouldBe 2
            grouped.occurrences shouldBe 3
            grouped.smellInstances.map { it.occurrences } shouldBe listOf(2, 1)
            grouped.rules.single { it.ruleId == TestSmell.SLEEPY_TEST }.excluded shouldBe 1

            listOf(MarkdownReportGenerator(), TextReportGenerator(), HtmlReportGenerator()).forEach { generator ->
                val file = tempFile(".out")
                generator.generate(grouped, file, file.parentFile)
                val text = file.readText()
                text shouldContain "2 instance(s) (one per test block and smell), 3 occurrence(s)"
                text shouldContain "Candidates excluded by a rule: 1"
                text shouldContain "SIMULATED_DURATION"
                text shouldContain "first"
            }
            val sarif = tempFile(".sarif")
            SarifReportGenerator().generate(grouped, sarif, sarif.parentFile)
            val run =
                Json
                    .parseToJsonElement(sarif.readText())
                    .jsonObject["runs"]!!
                    .jsonArray[0]
                    .jsonObject
            run["properties"]!!.jsonObject["instances"]!!.jsonPrimitive.content shouldBe "2"
            run["results"]!!
                .jsonArray[0]
                .jsonObject["properties"]!!
                .jsonObject["testBlock"]!!
                .jsonPrimitive.content shouldBe "src/Test.kt::Sample::first"
        }

        test("SARIF URIs use forward slashes for Windows paths") {
            val sarifFile = tempFile(".sarif")
            SarifReportGenerator().generate(report, sarifFile, sarifFile.parentFile)
            val sarif = Json.parseToJsonElement(sarifFile.readText()).jsonObject
            val uri =
                sarif["runs"]!!
                    .jsonArray[0]
                    .jsonObject["results"]!!
                    .jsonArray[0]
                    .jsonObject["locations"]!!
                    .jsonArray[0]
                    .jsonObject["physicalLocation"]!!
                    .jsonObject["artifactLocation"]!!
                    .jsonObject["uri"]!!
                    .jsonPrimitive.content
            uri shouldBe "src/main/kotlin/Windows.kt"
            uri shouldNotContain "\\"
        }

        test("Markdown keeps names with markup and snippets with backticks intact") {
            val diagnostic =
                TestReports
                    .diagnostic(snippet = "val md = \"\"\"\n```kotlin\n\"\"\"")
                    .copy(message = "Test '<b>x</b>' waits", testBlock = TestReports.block("<b>x</b>\n  y"))
            val file = tempFile(".md")
            MarkdownReportGenerator().generate(TestReports.single(diagnostic), file, file.parentFile)
            val text = file.readText()
            text shouldContain "Test '&lt;b>x&lt;/b>' waits"
            text shouldContain "Block: &lt;b>x&lt;/b> y\n"
            text.lines().count { it.startsWith("````") } shouldBe 2
        }

        test("every format states how many specifications have no recognised tests; JSON lists them") {
            val specs = listOf("a.A", "a.B").map { SpecWithoutTests(it, "src/${it.last()}.kt", 3, "FunSpec") }
            val lost = report.copy(specsWithoutTests = specs)
            listOf(MarkdownReportGenerator(), TextReportGenerator(), HtmlReportGenerator()).forEach { generator ->
                val file = tempFile(".out")
                generator.generate(lost, file, file.parentFile)
                file.readText() shouldContain "Specifications without recognised tests: 2"
            }
            val sarif = tempFile(".sarif")
            SarifReportGenerator().generate(lost, sarif, sarif.parentFile)
            sarif.readText() shouldContain "\"specsWithoutTests\": 2"
            val json = tempFile(".json")
            JsonReportGenerator().generate(lost, json, json.parentFile)
            val listed = Json.parseToJsonElement(json.readText()).jsonObject["specsWithoutTests"]!!.jsonArray
            listed.map { it.jsonObject["spec"]!!.jsonPrimitive.content } shouldBe listOf("a.A", "a.B")
            listed.first().jsonObject.keys shouldBe setOf("spec", "filePath", "line", "style", "testsDeclaredIn")
        }

        test("every format tells which files could not be analysed, where and why") {
            val failed = report.copy(failedFiles = listOf(FailedFile("src/Broken.kt", "syntax error", 7, "Expecting '}'")))
            val generators =
                listOf(
                    JsonReportGenerator(),
                    SarifReportGenerator(),
                    MarkdownReportGenerator(),
                    TextReportGenerator(),
                    HtmlReportGenerator(),
                )
            generators.forEach { generator ->
                val file = tempFile(".out")
                generator.generate(failed, file, file.parentFile)
                val text = file.readText().replace("&#39;", "'")
                text shouldContain "src/Broken.kt"
                text shouldContain "Expecting '}'"
                text.contains("at line 7") || text.contains("\"line\": 7") shouldBe true
            }
        }

        test("HTML escapes the source, message and path for hostile content") {
            val hostile =
                TestReports.diagnostic(
                    path = "src/</script><img src=x>.kt",
                    snippet = "\"</script><b>alert</b>\"",
                )
            val htmlFile = tempFile(".html")
            HtmlReportGenerator().generate(TestReports.single(hostile), htmlFile, htmlFile.parentFile)
            val html = htmlFile.readText()
            html shouldNotContain "</script><img"
            html shouldNotContain "</script><b>alert"
            html shouldContain "&lt;/script&gt;"
        }
    })
