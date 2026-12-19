package corpus.helper

import corpus.helper.support.checkStored
import io.kotest.core.spec.style.FunSpec

class OrderSpec : FunSpec({
    test("helper in another file, through another helper") {
        val order = createOrder()
        checkOrder(order)
    }
    test("helper in another package") {
        checkStored(createOrder())
    }
    test("a domain function with the name of a helper") {
        val order = createOrder()
        order.remove()
    }
    test("helper without assertion") {
        logOrder(createOrder())
    }
})
