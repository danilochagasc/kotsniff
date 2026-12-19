package br.com.kotsniff.analyzer.vocabulary

/** MockK vocabulary, confirmed in the sources of MockK 1.13.14 (`io.mockk.MockK.kt` and `API.kt`). */
object MockkDsl {
    const val ROOT_PACKAGE = "io.mockk"

    /** Verifications that receive the expected calls in a lambda. */
    val BLOCK_VERIFICATIONS =
        setOf("verify", "verifyAll", "verifyOrder", "verifySequence", "verifyCount") +
            setOf("coVerify", "coVerifyAll", "coVerifyOrder", "coVerifySequence", "coVerifyCount")

    /** Verifications that receive the mocks as arguments. */
    val MOCK_VERIFICATIONS = setOf("confirmVerified", "checkUnnecessaryStub")

    /** Functions whose lambda records a stubbed call; the call is not executed for its effect. */
    val STUBBING_FUNCTIONS = setOf("every", "coEvery", "justRun", "coJustRun", "coJustAwait")

    /** Functions that define, with a lambda, what a stubbed call does. */
    val ANSWER_FUNCTIONS = setOf("answers", "coAnswers", "andThenAnswer", "coAndThen")

    /** Parameters of `verify`/`coVerify` that state how many calls are expected. */
    val COUNT_PARAMETERS = setOf("exactly", "atLeast", "atMost")
}
