package corpus.base

import io.kotest.core.spec.style.StringSpec

abstract class IntegrationBase(body: StringSpec.() -> Unit) : StringSpec(body)
