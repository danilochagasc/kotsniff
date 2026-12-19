package br.com.kotsniff.cli.utils

import java.util.Properties

/** Information recorded when the tool was built (see `kotsniff-cli/build.gradle.kts`). */
internal object BuildInfo {
    /** Commit the tool was built from, or `null` when the build was not made in a git checkout. */
    val commit: String? by lazy {
        BuildInfo::class.java.getResourceAsStream("/kotsniff-build.properties")?.use { stream ->
            Properties().apply { load(stream) }.getProperty("commit")?.ifBlank { null }
        }
    }
}
