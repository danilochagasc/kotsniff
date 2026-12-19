package corpus.sleepy

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import kotlinx.coroutines.delay

class SlowStubSpec : FunSpec({
    test("tolerates a slow dependency") {
        coEvery { gateway.load() } coAnswers {
            delay(500)
            payload
        }
        service.load() shouldBe payload
    }
})
