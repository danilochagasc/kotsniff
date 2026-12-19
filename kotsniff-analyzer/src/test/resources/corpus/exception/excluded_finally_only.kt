package corpus.exception

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FinallyOnlySpec : FunSpec({
    test("releases a resource") {
        try {
            compute() shouldBe expected
        } finally {
            close()
        }
    }
})
