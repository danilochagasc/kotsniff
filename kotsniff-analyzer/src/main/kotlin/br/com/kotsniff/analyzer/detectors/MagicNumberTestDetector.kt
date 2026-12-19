package br.com.kotsniff.analyzer.detectors

import br.com.kotsniff.analyzer.assertions.LiteralRoles
import br.com.kotsniff.analyzer.utils.NumericLiterals
import br.com.kotsniff.analyzer.utils.toCodeLocation
import br.com.kotsniff.analyzer.visitors.KotestBlock
import br.com.kotsniff.core.enums.TestSmell.MAGIC_NUMBER_TEST
import br.com.kotsniff.core.models.Diagnostic
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import java.math.BigDecimal

/**
 * Detects arbitrary numeric literals used inside assertions.
 *
 * A literal is ignored when its value is in [allowedNumbers]. Values are compared, not texts, so `1`
 * also allows `1L`, `1.0` and `0x1`. The sign is part of the value, although Kotlin writes `-5` as the
 * literal `5` negated: allowing `2` does not allow `-2`.
 *
 * The role of the literal in the assertion ([br.com.kotsniff.analyzer.assertions.LiteralRole]) is
 * recorded but never excludes a finding.
 */
class MagicNumberTestDetector(
    allowedNumbers: Set<String> = NumericLiterals.DEFAULT_ALLOWED,
) : TestSmellDetector {
    override val id = MAGIC_NUMBER_TEST

    private val allowed: Set<BigDecimal> = allowedNumbers.mapNotNull(NumericLiterals::signedValueOf).toSet()

    override fun detect(
        testBlock: KotestBlock,
        context: DetectionContext,
    ): Detection {
        if (!testBlock.isTerminal) return Detection.NONE
        val roles = LiteralRoles(context.assertions)
        return Detection(
            diagnostics =
                context.assertions
                    .literalScopesIn(testBlock.body)
                    .flatMap { it.collectDescendantsOfType<KtConstantExpression>() }
                    .mapNotNull { diagnostic(it, roles, context) },
        )
    }

    private fun diagnostic(
        constant: KtConstantExpression,
        roles: LiteralRoles,
        context: DetectionContext,
    ): Diagnostic? {
        val magnitude = NumericLiterals.valueOf(constant.text) ?: return null
        val isNegative = isNegated(constant)
        val value = if (isNegative) magnitude.negate() else magnitude
        if (value in allowed) return null
        return Diagnostic.of(
            MAGIC_NUMBER_TEST,
            constant.toCodeLocation(context.filePath),
            constant.text,
            message = "Magic number '${if (isNegative) "-" else ""}${constant.text}' used in an assertion.",
            suggestion = "Extract the value into a well-named constant.",
            metadata =
                mapOf(
                    "value" to value.toPlainString(),
                    "sign" to if (isNegative) "negative" else "positive",
                    "role" to roles.of(constant).name,
                ),
        )
    }

    /** `-5`, `-(5)` and `-5.toLong()`, where the minus sign applies to the whole `5.toLong()`. */
    private fun isNegated(constant: KtConstantExpression): Boolean {
        var operand: PsiElement = constant
        while (true) {
            val parent = operand.parent
            val isWrapped =
                parent is KtParenthesizedExpression || (parent is KtQualifiedExpression && parent.receiverExpression === operand)
            if (!isWrapped) return (parent as? KtPrefixExpression)?.operationToken == KtTokens.MINUS
            operand = parent
        }
    }
}
