package corpus.duplicate

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class StateChangeSpec : FunSpec({
    test("the same question before and after a change") {
        repository.isEmpty() shouldBe true
        repository.clear().isSuccess shouldBe true
        repository.isEmpty() shouldBe true
    }
})
