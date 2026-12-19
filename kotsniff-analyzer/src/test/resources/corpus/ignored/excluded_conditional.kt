package corpus.ignored

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ConditionalExecutionSpec : FunSpec({
    test("only on linux").config(enabledIf = { isLinux }) {
        actual shouldBe expected
    }
    test("never").config(enabled = false) {
        actual shouldBe expected
    }
})
