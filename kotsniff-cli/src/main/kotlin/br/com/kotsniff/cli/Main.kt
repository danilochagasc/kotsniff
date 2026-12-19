package br.com.kotsniff.cli

import br.com.kotsniff.cli.commands.AnalyzeCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.UsageError
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    exitProcess(execute(args))
}

/** Runs the command and returns its exit code. */
internal fun execute(args: Array<String>): Int {
    val command = AnalyzeCommand()
    return try {
        command.parse(args)
        AnalyzeCommand.ExitCodes.OK
    } catch (e: CliktError) {
        command.echoFormattedHelp(e)
        // Clikt uses 1 for a wrong option, which here means that smells were found.
        if (e is UsageError) AnalyzeCommand.ExitCodes.ERROR else e.statusCode
    }
}
