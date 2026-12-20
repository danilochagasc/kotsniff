package br.com.kotsniff.analyzer.parser

import org.jetbrains.kotlin.CoreEnvironmentDeprecation
import org.jetbrains.kotlin.cli.extensionsStorage
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory

/**
 * Parses raw Kotlin source code into PSI trees.
 *
 * Uses a lightweight [KtPsiFactory] backed by a minimal compiler environment.
 * Only performs syntactic parsing — no type resolution or semantic analysis.
 *
 * Access is synchronized because the underlying PSI factory is shared and PSI
 * is not documented as thread-safe; the engine may parse files from several
 * coroutines. Parsing itself is cheap compared to creating the (lazy) compiler
 * environment, so serializing it has negligible cost while removing a data race.
 */
object KotlinParser {
    @OptIn(ExperimentalCompilerApi::class, CompilerConfiguration.Internals::class, CoreEnvironmentDeprecation::class)
    private val environment: KotlinCoreEnvironment by lazy {
        // Since Kotlin 2.4 the environment requires a storage for compiler plugins, even without any.
        val configuration = CompilerConfiguration().apply { extensionsStorage = CompilerPluginRegistrar.ExtensionStorage() }
        KotlinCoreEnvironment.createForProduction(Disposer.newDisposable(), configuration, EnvironmentConfigFiles.JVM_CONFIG_FILES)
    }

    private val psiFactory: KtPsiFactory by lazy {
        KtPsiFactory(environment.project)
    }

    /**
     * Parses the given Kotlin [code] string into a [KtFile] AST node.
     *
     * @param code The raw Kotlin source code to parse.
     * @param fileName An optional file name for the resulting [KtFile].
     * @return The parsed [KtFile].
     */
    @Synchronized
    fun parse(
        code: String,
        fileName: String = "Test.kt",
    ): KtFile = psiFactory.createFile(fileName, code)

    /**
     * The first syntax error of the parsed [file], or `null` when the code is valid.
     *
     * A malformed file is parsed leniently into a partial PSI tree marked with
     * [PsiErrorElement] nodes; detecting them lets the CLI report the file as
     * unanalyzable instead of silently producing unreliable diagnostics.
     *
     * Documentation comments are not code: the parser also marks a bracketed range inside
     * KDoc (start and end separated by two dots), which the compiler accepts, so those are ignored.
     */
    fun syntaxErrorOf(file: KtFile): SyntaxError? {
        val error = firstError(file) ?: return null
        val line = file.text.substring(0, error.textOffset).count { it == '\n' } + 1
        return SyntaxError(line, error.errorDescription)
    }

    private fun firstError(element: PsiElement): PsiErrorElement? =
        when (element) {
            is PsiErrorElement -> element
            is KDoc -> null
            else -> generateSequence(element.firstChild) { it.nextSibling }.firstNotNullOfOrNull(::firstError)
        }
}

/**
 * Why a file is not valid Kotlin.
 *
 * @property line Line of the error, 1-based.
 * @property message Message of the Kotlin parser.
 */
data class SyntaxError(
    val line: Int,
    val message: String,
)
