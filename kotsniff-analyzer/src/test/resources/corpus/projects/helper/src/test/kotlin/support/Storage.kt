package corpus.helper.support

import io.kotest.matchers.nulls.shouldNotBeNull

fun checkStored(order: Any) {
    load(order).shouldNotBeNull()
}
