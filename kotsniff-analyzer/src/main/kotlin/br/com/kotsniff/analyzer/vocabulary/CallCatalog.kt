package br.com.kotsniff.analyzer.vocabulary

/**
 * What KotSniff knows about the *behaviour* of library functions, without resolving types.
 *
 * Each set has an objective membership criterion. A name that is in none of them has unknown
 * behaviour, and every rule treats the unknown conservatively.
 */
object CallCatalog {
    /**
     * Functions that call their lambda **in the flow of the caller and finish before returning**:
     * the scope functions (`callsInPlace` contract in the standard library), eager iteration, and the
     * coroutine functions documented to suspend until their block completes.
     */
    private val SCOPE_FUNCTIONS = setOf("run", "let", "also", "apply", "with", "use", "runCatching", "synchronized", "withLock", "repeat")
    private val ITERATION =
        setOf("forEach", "forEachIndexed", "onEach", "onEachIndexed", "map", "mapIndexed", "mapNotNull", "flatMap") +
            setOf("filter", "filterNot", "any", "all", "none", "count", "first", "firstOrNull", "associate", "associateWith") +
            setOf("associateBy", "fold", "sumOf")
    private val SUSPENDING =
        setOf("runBlocking", "withContext", "coroutineScope", "supervisorScope", "withTimeout", "withTimeoutOrNull") +
            setOf("runTest", "runBlockingTest")
    private val MEASURING = setOf("measureTimeMillis", "measureNanoTime", "measureTime", "measureTimedValue")
    private val KOTEST_IN_PLACE =
        setOf("assertSoftly", "withClue", "asClue", "eventually", "continually", "retry", "until", "checkAll", "assertAll") +
            setOf("assertThrows", "assertThrowsExactly", "assertDoesNotThrow", "assertFails", "assertFailsWith", "expect") +
            setOf("forAll", "forNone", "forOne", "forSingle", "forSome", "forAny", "forExactly", "forAtLeast", "forAtLeastOne") +
            setOf("forAtMost", "forAtMostOne", "forall", "inspecting", "extracting", "whenReady") +
            setOf("assertNone", "verifyAll", "verifyNone")

    val IN_PLACE: Set<String> = SCOPE_FUNCTIONS + ITERATION + SUSPENDING + MEASURING + KOTEST_IN_PLACE

    /** Functions that start another coroutine or thread and return before it ends. */
    val CONCURRENT: Set<String> =
        setOf("launch", "async", "produce", "actor", "future", "thread", "runAsync", "supplyAsync", "launchIn")

    /** `kotlinx-coroutines-test` functions in which `delay` advances a virtual clock. */
    val VIRTUAL_TIME: Set<String> = setOf("runTest", "runBlockingTest")

    /** Functions that move their block to a dispatcher; with a real one, `delay` takes real time. */
    val DISPATCHER_CHANGING: Set<String> = setOf("withContext", "launch", "async", "runBlocking")

    /** Standard-library functions that *use* the value their lambda returns. */
    val USES_LAMBDA_RESULT: Set<String> =
        setOf("map", "mapIndexed", "mapNotNull", "mapIndexedNotNull", "mapKeys", "mapValues", "flatMap", "flatMapIndexed") +
            setOf("filter", "filterIndexed", "filterNot", "filterKeys", "filterValues", "partition", "takeIf", "takeUnless") +
            setOf("any", "all", "none", "count", "first", "firstOrNull", "last", "lastOrNull", "single", "singleOrNull") +
            setOf("find", "findLast", "indexOfFirst", "indexOfLast", "takeWhile", "dropWhile", "takeLastWhile", "dropLastWhile") +
            setOf("associate", "associateBy", "associateWith", "groupBy", "distinctBy", "fold", "foldIndexed", "reduce") +
            setOf("sumOf", "maxOf", "minOf", "maxByOrNull", "minByOrNull", "maxBy", "minBy", "sortedBy", "sortedByDescending") +
            setOf("sortedWith", "compareBy", "joinToString", "replace", "getOrElse", "getOrPut", "ifEmpty", "ifBlank", "zip") +
            setOf("generateSequence", "lazy", "List", "MutableList", "Array", "recover", "mapCatching", "extracting")

    /** Functions that return the value of their lambda: it is used only if the call itself is. */
    val RETURNS_LAMBDA_RESULT: Set<String> =
        setOf("run", "let", "with", "use", "runCatching", "synchronized", "withLock", "runBlocking", "withContext") +
            setOf("coroutineScope", "supervisorScope", "withTimeout", "withTimeoutOrNull", "measureTimedValue") +
            setOf("async", "eventually", "continually", "retry", "withClue", "asClue", "shouldNotThrowAny", "shouldNotThrow") +
            setOf("assertDoesNotThrow")

    /** Functions that discard the value of their lambda. */
    val DISCARDS_LAMBDA_RESULT: Set<String> =
        setOf("forEach", "forEachIndexed", "onEach", "onEachIndexed", "also", "apply", "repeat", "launch", "thread") +
            setOf("measureTimeMillis", "measureNanoTime", "measureTime", "runTest", "assertSoftly", "checkAll") +
            setOf("forOne", "forSingle", "forSome", "forAny", "forExactly", "forAtLeast", "forAtLeastOne", "forAtMost", "forAtMostOne") +
            setOf("forall", "inspecting", "whenReady", "assertNone")

    /**
     * Queries of the Kotlin standard library: they return a value computed from their receiver and
     * arguments and modify neither (the criterion used by Duplicate Assert to call something a *read*).
     */
    private val STDLIB_QUERIES =
        USES_LAMBDA_RESULT - setOf("getOrPut", "lazy", "generateSequence") +
            setOf("contains", "containsAll", "containsKey", "containsValue", "elementAt", "elementAtOrNull", "indexOf", "lastIndexOf") +
            setOf("startsWith", "endsWith", "substring", "substringBefore", "substringAfter", "substringBeforeLast") +
            setOf("substringAfterLast", "trim", "trimIndent", "trimMargin", "lowercase", "uppercase", "split", "lines", "matches") +
            setOf("toList", "toSet", "toMap", "toMutableList", "toMutableSet", "toMutableMap", "toTypedArray", "toByteArray") +
            setOf("toString", "toInt", "toLong", "toDouble", "toFloat", "toShort", "toByte", "toBoolean", "toIntOrNull", "toLongOrNull") +
            setOf("toDoubleOrNull", "toRegex", "encodeToByteArray", "decodeToString", "equals", "hashCode", "compareTo") +
            setOf("sum", "average", "max", "min", "maxOrNull", "minOrNull", "sorted", "sortedDescending", "reversed", "distinct") +
            setOf("take", "drop", "takeLast", "dropLast", "slice", "subList", "chunked", "windowed", "flatten", "plus", "minus") +
            setOf("union", "intersect", "subtract", "withIndex", "asSequence", "asIterable", "filterNotNull", "filterIsInstance") +
            setOf("orEmpty", "coerceIn", "coerceAtLeast", "coerceAtMost", "abs", "round", "to", "Pair", "Triple") +
            setOf("listOf", "setOf", "mapOf", "emptyList", "emptySet", "emptyMap", "listOfNotNull", "mutableListOf", "mutableSetOf") +
            setOf("mutableMapOf", "arrayListOf", "arrayOf", "intArrayOf", "longArrayOf", "doubleArrayOf", "byteArrayOf", "charArrayOf") +
            setOf("until", "downTo", "step", "rangeTo", "and", "or", "xor", "inv", "shl", "shr", "ushr", "not", "getValue") +
            // They write to the console, which no assertion on program state observes.
            setOf("println", "print")

    /** Accessor prefixes of the Java/Kotlin naming convention, followed by a capitalised word. */
    private val ACCESSOR = Regex("(get|is|has)\\p{Lu}.*")

    /** `getAndIncrement`, `getAndSet`, … read *and* write (`java.util.concurrent.atomic`). */
    private val READ_WRITE = Regex("getAnd\\p{Lu}.*|getOr(Put|Create|Compute).*")

    /** Whether a call named [name] only reads state. */
    fun isRead(name: String): Boolean = !READ_WRITE.matches(name) && (name == "get" || ACCESSOR.matches(name) || name in STDLIB_QUERIES)

    /** Functions that wait for, or during, a change made by other code, as `delay` does. */
    private val WAITING = setOf("eventually", "continually", "retry", "until", "whenReady")

    /** In-place functions that add no effect of their own, so only their lambda has to be inspected (`use` closes its receiver). */
    val TRANSPARENT: Set<String> =
        SCOPE_FUNCTIONS - "use" + ITERATION + setOf("runBlocking", "withContext", "coroutineScope") + KOTEST_IN_PLACE - WAITING
}
