package br.com.kotsniff.cli.utils

import java.io.File
import java.io.IOException

/** Reads the current commit of a git checkout from its files, without running git. */
internal object GitCheckout {
    private const val REFERENCE = "ref: "

    /** Commit checked out in [directory], or `null` when it is not the root of a checkout. */
    fun commitOf(directory: File): String? =
        try {
            val git = File(directory, ".git").takeIf { it.isDirectory }
            val head = git?.resolve("HEAD")?.readText()?.trim()
            if (git != null && head != null && head.startsWith(REFERENCE)) resolve(git, head.removePrefix(REFERENCE)) else head
        } catch (_: IOException) {
            null
        }

    private fun resolve(
        git: File,
        reference: String,
    ): String? {
        val loose = git.resolve(reference)
        if (loose.isFile) return loose.readText().trim()
        val packed = git.resolve("packed-refs").takeIf { it.isFile } ?: return null
        return packed.readLines().firstOrNull { it.endsWith(" $reference") }?.substringBefore(' ')
    }
}
