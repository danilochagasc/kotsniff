package br.com.kotsniff.analyzer.utils

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class NumericLiteralsTest :
    FunSpec({
        fun value(text: String) = NumericLiterals.valueOf(text)?.toPlainString()

        test("underscores and type suffixes do not change the value") {
            value("1_000") shouldBe "1000"
            value("5000L") shouldBe "5000"
            value("10.5f") shouldBe "10.5"
            value("10F") shouldBe "10"
            value("7u") shouldBe "7"
            value("7uL") shouldBe "7"
            value("7UL") shouldBe "7"
        }

        test("F and B are digits in hexadecimal literals") {
            value("0xF") shouldBe "15"
            value("0xFF") shouldBe "255"
            value("0XfFL") shouldBe "255"
            value("0xFFu") shouldBe "255"
            value("0xB") shouldBe "11"
            value("0b1010") shouldBe "10"
            value("0b11UL") shouldBe "3"
        }

        test("equal values have one representation") {
            listOf("1", "1L", "1.0", "1.00f", "0x1", "0b1", "1e0", "1UL").map { NumericLiterals.valueOf(it) }.toSet().size shouldBe 1
            listOf("0", "0.0", "0x0", "0e5").map { NumericLiterals.valueOf(it) }.toSet().size shouldBe 1
            value("1e2") shouldBe "100"
        }

        test("literals larger than Long are read") {
            value("0xFFFFFFFFFFFFFFFFu") shouldBe "18446744073709551615"
            value("18446744073709551615UL") shouldBe "18446744073709551615"
        }

        test("rejects text that is not a numeric literal") {
            listOf(
                "hello",
                "\"text\"",
                "",
                "true",
                "null",
                "'1'",
                "NaN",
                "0x",
                "0xG",
                "1.5L",
                "Infinity",
            ).forEach { value(it) shouldBe null }
        }

        test("an exponent that no Kotlin type can hold is not a literal") {
            listOf("1e99999999999", "1e999999999", "1e-999999999").forEach { NumericLiterals.valueOf(it) shouldBe null }
            value("1e308")?.length shouldBe 309
        }

        test("configured numbers may have a sign") {
            NumericLiterals.signedValueOf(" -5 ")?.toPlainString() shouldBe "-5"
            NumericLiterals.signedValueOf("5")?.toPlainString() shouldBe "5"
            NumericLiterals.signedValueOf("abc") shouldBe null
        }
    })
