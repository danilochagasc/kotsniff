package br.com.kotsniff.analyzer.index

/**
 * What the index keeps about one file. Summaries hold only names, numbers and offsets: no PSI
 * element survives the first pass, so the memory used does not grow with the syntax trees.
 *
 * @property isTestCode Whether the file belongs to test code (see [TestCode]).
 */
data class FileSummary(
    val path: String,
    val imports: ImportTable,
    val functions: List<FunctionSummary>,
    val classes: List<ClassSummary>,
    val isTestCode: Boolean,
    val properties: List<PropertySummary> = emptyList(),
)

/**
 * A property of a file, class or object, including the ones declared in a primary constructor.
 *
 * @property owner Path of the declaring class; companion members belong to the outer class.
 * @property isText Whether it is declared as `String` (not `String?`), or initialised with a string literal.
 */
data class PropertySummary(
    val name: String,
    val packageName: String,
    val owner: String?,
    val isText: Boolean,
)

/**
 * A class or object.
 *
 * @property path Name inside the package, with the enclosing classes: `Outer.Inner`.
 * @property supertypes Names of the supertypes as written, without type arguments.
 * @property isValueHolder Whether it is a `data`, `enum` or `value` class.
 */
data class ClassSummary(
    val packageName: String,
    val path: String,
    val supertypes: List<String>,
    val isObject: Boolean,
    val isValueHolder: Boolean,
    val filePath: String,
    val isTestCode: Boolean,
) {
    val qualifiedName: String = if (packageName.isEmpty()) path else "$packageName.$path"
}

/**
 * A function, or a property initialised with a lambda (`val check = { x: Int -> x shouldBe 1 }`).
 *
 * @property owner Path of the declaring class; companion members belong to the outer class.
 * @property isStatic Whether it is called through the class or object name.
 * @property receiverType Simple name of the extension receiver.
 * @property maxArguments `null` when there is a `vararg` parameter.
 * @property acceptsTrailingLambda Whether the last parameter has a function type.
 * @property visibleIn Offsets of the enclosing block, for local functions.
 * @property assertions Assertions written in the body, each with the call that makes it.
 * @property calls Calls made in the body, with the callable references it passes to other functions.
 * @property path What must hold for the function to assert every time it runs.
 */
data class FunctionSummary(
    val name: String,
    val packageName: String,
    val owner: String?,
    val isStatic: Boolean,
    val receiverType: String?,
    val parameterNames: List<String>,
    val minArguments: Int,
    val maxArguments: Int?,
    val acceptsTrailingLambda: Boolean,
    val filePath: String,
    val line: Int,
    val offset: Int,
    val visibleIn: IntRange?,
    val assertions: List<AssertionFact>,
    val calls: List<CallSite>,
    val path: AssertionPath,
    val isTestCode: Boolean,
) {
    val key: String = "$filePath:$offset"

    val qualifiedName: String = listOf(packageName, owner.orEmpty(), name).filter { it.isNotEmpty() }.joinToString(".")

    /** Whether the arguments of [call] fit the parameters. Types are not compared. */
    fun accepts(call: CallSite): Boolean {
        if (call.argumentCount == null) return true
        val provided = call.argumentCount + if (call.hasTrailingLambda) 1 else 0
        return provided >= minArguments &&
            (maxArguments == null || provided <= maxArguments) &&
            (!call.hasTrailingLambda || acceptsTrailingLambda) &&
            (call.argumentNames.isEmpty() || parameterNames.containsAll(call.argumentNames))
    }
}

/** An assertion found in a function body; [call] is `null` when no project function can be behind it. */
data class AssertionFact(
    val call: CallSite?,
)

/**
 * A call, with what can be known about its target without resolving types.
 *
 * @property name Name as written at the call (the index resolves import aliases).
 * @property argumentCount `null` for a callable reference (`xs.forEach(::check)`), which does not show
 *   the arguments it will receive.
 * @property enclosingClasses Paths of the classes around the call, innermost first.
 */
data class CallSite(
    val name: String,
    val argumentCount: Int?,
    val argumentNames: List<String>,
    val hasTrailingLambda: Boolean,
    val receiver: Receiver,
    val enclosingClasses: List<String>,
    val offset: Int,
)

/** What is known about the receiver of a call. */
sealed interface Receiver {
    /** `call()`. */
    data object None : Receiver

    /** `this.call()` or `super.call()`. */
    data object Self : Receiver

    /** `Name.call()`, where `Name` is not a variable declared in the file. */
    data class Named(
        val name: String,
    ) : Receiver

    /** The type is evident in the file: `val x: Type`, `val x = Type(...)` or `Type(...).call()`. */
    data class Typed(
        val type: String,
    ) : Receiver

    data object Unknown : Receiver
}
