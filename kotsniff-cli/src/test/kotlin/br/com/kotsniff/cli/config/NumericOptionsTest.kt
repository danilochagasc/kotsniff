package br.com.kotsniff.cli.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class NumericOptionsTest :
    FunSpec({
        test("precedence is CLI > file > default") {
            NumericOptions.resolveReportMaxLines(cliValue = 50, configValue = 100) shouldBe 50
            NumericOptions.resolveReportMaxLines(cliValue = null, configValue = 100) shouldBe 100
            NumericOptions.resolveReportMaxLines(cliValue = null, configValue = null) shouldBe NumericOptions.DEFAULT_REPORT_MAX_LINES
        }

        test("valid boundary value (1) is accepted") {
            NumericOptions.resolveReportMaxLines(cliValue = 1, configValue = null) shouldBe 1
        }

        test("values below the minimum are rejected with an actionable message") {
            listOf(-5, 0).forEach { value ->
                val message =
                    shouldThrow<IllegalArgumentException> {
                        NumericOptions.resolveReportMaxLines(
                            value,
                            configValue = null,
                        )
                    }.message
                message shouldContain "reportMaxLines"
                message shouldContain "must be >= 1"
            }
        }

        test("an invalid value from the file is rejected even when the CLI omits it") {
            shouldThrow<IllegalArgumentException> {
                NumericOptions.resolveReportMaxLines(cliValue = null, configValue = 0)
            }.message shouldContain "reportMaxLines"
        }
    })
