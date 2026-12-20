package br.com.kotsniff.core.enums

import kotlinx.serialization.Serializable

/** Why a candidate was not reported as a smell. */
@Serializable
enum class ExclusionReason(
    val description: String,
) {
    RESOURCE_CLEANUP_ONLY("The try has no catch: it only releases resources and hides no failure."),
    SIMULATED_DURATION("The wait belongs to a function or double supplied to the code under test; the test itself does not wait."),
    STATE_MAY_CHANGE("Something between the repeated assertions may change the verified state."),
    DIFFERENT_SCOPE("The repeated assertions are in different blocks, so the same text may refer to different values."),
    DIFFERENT_EXECUTION_FLOW("The repeated assertions run in different coroutines or threads."),
    ASSERTION_IN_HELPER("The test calls a helper function of the project that makes the assertion."),
    BODY_NOT_ANALYSED("The body of the test is computed or declared in another file, so its assertions are not known."),
    VALUE_PRODUCING_CONDITIONAL("The conditional computes a value instead of choosing what the test does."),
    CONDITIONAL_EXECUTION("The test is enabled by a condition evaluated at run time; it is not permanently ignored."),
}
