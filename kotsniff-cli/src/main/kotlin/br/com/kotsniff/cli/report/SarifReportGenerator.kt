package br.com.kotsniff.cli.report

import br.com.kotsniff.cli.models.Report
import br.com.kotsniff.core.enums.Severity
import br.com.kotsniff.core.models.CodeLocation
import br.com.kotsniff.core.models.Diagnostic
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.net.URI

/**
 * Generates a SARIF 2.1.0 report for interoperability with code-scanning tools
 * (e.g. GitHub Code Scanning) and IDEs.
 *
 * See https://docs.oasis-open.org/sarif/sarif/v2.1.0/sarif-v2.1.0.html
 */
class SarifReportGenerator : ReportGenerator {
    private val json = Json { prettyPrint = true }

    override fun generate(
        report: Report,
        outputFile: File,
        targetDir: File,
    ) {
        val usedRules = report.smells.map { it.ruleId }.distinct()

        val driver =
            buildJsonObject {
                put("name", "KotSniff")
                put("version", report.toolVersion)
                put("informationUri", "https://github.com/danilochagasc/kotsniff")
                putJsonArray("rules") {
                    usedRules.forEach { rule ->
                        add(
                            buildJsonObject {
                                put("id", rule.name)
                                put("name", rule.ruleName)
                                putJsonObject("shortDescription") { put("text", rule.description) }
                                putJsonObject("defaultConfiguration") { put("level", sarifLevel(rule.defaultSeverity)) }
                            },
                        )
                    }
                }
            }

        val results =
            buildJsonArray {
                report.smells.forEach { smell ->
                    add(
                        buildJsonObject {
                            put("ruleId", smell.ruleId.name)
                            put("level", sarifLevel(smell.severity))
                            putJsonObject("message") { put("text", smell.message) }
                            putJsonArray("locations") {
                                add(location(smell.location))
                            }
                            if (smell.relatedLocations.isNotEmpty()) {
                                putJsonArray("relatedLocations") { smell.relatedLocations.forEach { add(location(it)) } }
                            }
                            put("properties", properties(smell))
                        },
                    )
                }
            }

        val sarif =
            buildJsonObject {
                put("\$schema", "https://json.schemastore.org/sarif-2.1.0.json")
                put("version", "2.1.0")
                putJsonArray("runs") {
                    add(
                        buildJsonObject {
                            putJsonObject("tool") { put("driver", driver) }
                            put("results", results)
                            putJsonObject("properties") {
                                put("instances", report.instances)
                                put("occurrences", report.occurrences)
                                put("specsWithoutTests", report.specsWithoutTests.size)
                                report.toolCommit?.let { put("toolCommit", it) }
                                putJsonArray("failedFiles") {
                                    report.failedFiles.forEach { failed ->
                                        add(
                                            buildJsonObject {
                                                put("file", failed.filePath)
                                                put("reason", failed.reason)
                                                failed.line?.let { put("line", it) }
                                                failed.message?.let { put("message", it) }
                                            },
                                        )
                                    }
                                }
                                putJsonArray("excludedCandidates") {
                                    ReportSummary.exclusions(report).forEach { (rule, reason, count) ->
                                        add(
                                            buildJsonObject {
                                                put("ruleId", rule.name)
                                                put("reason", reason.name)
                                                put("count", count)
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }

        outputFile.writeText(json.encodeToString(sarif))
    }

    /** SARIF requires a URI: spaces, accents and reserved characters of the path are percent-encoded. */
    private fun uriReference(path: String): String = URI(null, null, path.replace('\\', '/'), null).toASCIIString()

    private fun location(location: CodeLocation): JsonObject =
        buildJsonObject {
            putJsonObject("physicalLocation") {
                putJsonObject("artifactLocation") { put("uri", uriReference(location.filePath)) }
                putJsonObject("region") {
                    put("startLine", location.line)
                    put("startColumn", location.column)
                    put("endLine", location.endLine)
                    put("endColumn", location.endColumn)
                }
            }
        }

    /** The block of the finding and its metadata, in the property bag SARIF reserves for tools. */
    private fun properties(smell: Diagnostic): JsonObject =
        buildJsonObject {
            smell.testBlock?.let { block ->
                put("testBlock", block.id)
                block.disabledBy?.let { put("disabledBy", it.name) }
            }
            smell.metadata.forEach { (key, value) -> put(key, value) }
        }

    private fun sarifLevel(severity: Severity): String =
        when (severity) {
            Severity.HIGH -> "error"
            Severity.MEDIUM -> "warning"
            Severity.LOW, Severity.INFO -> "note"
        }
}
