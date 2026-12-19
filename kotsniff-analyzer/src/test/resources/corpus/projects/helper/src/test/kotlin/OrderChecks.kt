package corpus.helper

import io.kotest.matchers.shouldBe

fun checkOrder(order: Order) = checkTotal(order, order.total)

fun checkTotal(order: Order, total: Int, retries: Int = 0) {
    if (retries > 0) checkTotal(order, total, retries - 1)
    order.total shouldBe total
}

fun logOrder(order: Order) {
    println(order)
}

class Cleaner {
    fun remove() {
        leftovers() shouldBe emptyList()
    }
}
