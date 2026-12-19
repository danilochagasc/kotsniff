package corpus.base

class PaymentTests : IntegrationBase({
    "pays" {
        Thread.sleep(200)
    }
})

class PaymentReport(val tests: PaymentTests) {
    fun test(name: String, body: () -> Unit) = body()

    fun run() {
        test("not a test") { println("report") }
    }
}
