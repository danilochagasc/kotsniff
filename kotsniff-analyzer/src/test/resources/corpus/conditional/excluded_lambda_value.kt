package corpus.conditional

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class LambdaValueSpec : FunSpec({
    test("builds the expected list") {
        val expected = names.map {
            if (it.isBlank()) "unknown" else it
        }
        normalize(names) shouldBe expected
    }
})
