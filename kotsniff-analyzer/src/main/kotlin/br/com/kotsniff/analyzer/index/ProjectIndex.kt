package br.com.kotsniff.analyzer.index

import br.com.kotsniff.analyzer.vocabulary.AssertionVocabulary
import br.com.kotsniff.analyzer.vocabulary.KotestDsl
import br.com.kotsniff.analyzer.vocabulary.SpecStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * Names declared by the analysed project, used by the second pass to look beyond the current file.
 *
 * Resolution follows the scoping order of Kotlin (local, member, explicit import, package, wildcard
 * import) but compares names, argument counts and imports, not types. It is therefore conservative:
 * when the candidates disagree, the answer is [HelperVerdict.Ambiguous], never a guess.
 */
class ProjectIndex(
    files: List<FileSummary>,
) {
    private val filesByPath = files.associateBy { it.path }
    private val functions = files.sortedBy { it.path }.flatMap { it.functions }
    private val functionsByName = functions.groupBy { it.name }
    private val functionsByQualifiedName = functions.filter { it.visibleIn == null }.groupBy { it.qualifiedName }
    private val functionsByOwner =
        functions.filter { it.owner != null && it.visibleIn == null }.groupBy { qualify(it.packageName, it.owner.orEmpty()) }
    private val classesByQualifiedName = files.sortedBy { it.path }.flatMap { it.classes }.groupBy { it.qualifiedName }
    private val properties = files.flatMap { it.properties }
    private val propertiesByOwner = properties.filter { it.owner != null }.groupBy { qualify(it.packageName, it.owner.orEmpty()) }
    private val topLevelProperties = properties.filter { it.owner == null }.groupBy { qualify(it.packageName, it.name) }
    private val hierarchies = ConcurrentHashMap<ClassSummary, List<ClassSummary>>()

    /** Keys of the functions that make an assertion, directly or through other functions. */
    private val asserting: Set<String> = findAssertingFunctions()

    /** Keys of the functions that make an assertion whenever they run; a subset of [asserting]. */
    private val alwaysAsserting: Set<String> = findAlwaysAssertingFunctions()

    fun file(path: String): FileSummary? = filesByPath[path]

    // ---------------------------------------------------------------- functions

    /** Whether the function called by [call] makes an assertion. Only functions in test code count. */
    fun helperVerdict(
        call: CallSite,
        file: FileSummary,
    ): HelperVerdict {
        val candidates = resolve(call, file)
        val confirmed = candidates.filter { it.isTestCode && it.key in asserting }
        return when {
            confirmed.isEmpty() -> HelperVerdict.None
            confirmed.size == candidates.size -> HelperVerdict.Asserts(confirmed.first(), confirmed.all { it.key in alwaysAsserting })
            else -> HelperVerdict.Ambiguous(candidates)
        }
    }

    /**
     * Whether the project itself declares the function behind an assertion-like name. `null` means
     * that it does not, so the name keeps its library meaning; otherwise the result tells whether the
     * declared function asserts.
     */
    fun projectMeaning(
        call: CallSite,
        file: FileSummary,
    ): Boolean? {
        val declared = declarationsShadowing(call, file)
        return if (declared.isEmpty()) null else declared.all { it.key in asserting }
    }

    private fun declarationsShadowing(
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> {
        // The file imports the library function explicitly; a project overload with the same name may
        // coexist with it, and usually delegates to it.
        val origins = file.imports.originsOf(call.name)
        if (origins.isNotEmpty() && origins.none { it in functionsByQualifiedName }) return emptyList()
        val resolved = resolve(call, file)
        val membersMayApply = call.receiver == Receiver.Unknown && origins.isEmpty()
        // With an unknown receiver, a member with this name in any class may be the target.
        val candidates = if (resolved.isEmpty() && membersMayApply) membersNamed(call) else resolved
        // The sources of the library may be analysed too: its own declaration changes nothing.
        return candidates.filterNot { AssertionVocabulary.isLibraryDeclaration(it.name, it.packageName) }
    }

    private fun findAssertingFunctions(): Set<String> {
        val result = mutableSetOf<String>()
        val dependencies = mutableMapOf<String, List<List<String>>>()
        for (function in functions) {
            val file = filesByPath.getValue(function.filePath)
            val assertions = function.assertions.map { declaredBehind(it, function, file) }
            // An assertion that no project function redefines is the assertion of a library.
            if (assertions.any { it.isEmpty() }) result.add(function.key)
            val called = function.calls.map { resolve(it, file) }.filter { targets -> targets.all { it.isTestCode } }
            dependencies[function.key] = (assertions + called).filter { it.isNotEmpty() }.map { targets -> targets.map { it.key } }
        }
        // Least fixed point: facts are only added, so recursion ends without a depth limit.
        do {
            val added = dependencies.filterKeys { it !in result }.filterValues { groups -> groups.any { result.containsAll(it) } }.keys
        } while (result.addAll(added))
        return result
    }

    /** Project functions behind an assertion of [function]; empty when it is the assertion of a library. */
    private fun declaredBehind(
        fact: AssertionFact,
        function: FunctionSummary,
        file: FileSummary,
    ): List<FunctionSummary> {
        val declared = fact.call?.let { declarationsShadowing(it, file) }.orEmpty()
        // With a wildcard import of Kotest, a matcher that seems to call only itself calls the overload
        // of the library that it wraps.
        val mayWrapLibrary = file.imports.hasWildcardFrom(KotestDsl.ROOT_PACKAGES)
        return if (mayWrapLibrary && declared == listOf(function)) emptyList() else declared
    }

    private fun findAlwaysAssertingFunctions(): Set<String> {
        val conditions = functions.filter { it.key in asserting }.associate { it.key to conditionOf(it.path, it) }
        val result = mutableSetOf<String>()
        // Least fixed point, as in [findAssertingFunctions].
        do {
            val added = conditions.filter { (key, holds) -> key !in result && holds(result) }.keys
        } while (result.addAll(added))
        return result
    }

    /** Whether [path] asserts, given the functions already known to always assert. */
    private fun conditionOf(
        path: AssertionPath,
        function: FunctionSummary,
    ): (Set<String>) -> Boolean {
        val file = filesByPath.getValue(function.filePath)
        return when (path) {
            is AssertionPath.Assertion -> {
                allKnown(declaredBehind(path.fact, function, file))
            }

            is AssertionPath.Call -> {
                val targets = resolve(path.site, file)
                if (targets.isNotEmpty() && targets.all { it.isTestCode }) allKnown(targets) else NEVER
            }

            is AssertionPath.AnyOf -> {
                path.parts.map { conditionOf(it, function) }.let { parts -> { known -> parts.any { it(known) } } }
            }

            is AssertionPath.AllOf -> {
                path.branches.map { conditionOf(it, function) }.let { branches -> { known -> branches.all { it(known) } } }
            }
        }
    }

    private fun allKnown(targets: List<FunctionSummary>): (Set<String>) -> Boolean {
        val keys = targets.map { it.key }
        return { known -> known.containsAll(keys) }
    }

    /** Functions [call] may refer to: those of the innermost scope that has a compatible one. */
    fun resolve(
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> =
        when (val receiver = call.receiver) {
            Receiver.None -> {
                localFunction(call, file)?.let(::listOf)
                    ?: ownMembers(call, file).ifEmpty { visibleFunctions(call, file) }
            }

            Receiver.Self -> {
                ownMembers(call, file)
            }

            is Receiver.Named -> {
                resolveNamed(receiver.name, call, file)
            }

            is Receiver.Typed -> {
                resolveTyped(receiver.type, call, file)
            }

            Receiver.Unknown -> {
                val extensions = extensions(call, file)
                // A member would win over the extension, and the type is unknown: keep both in play.
                if (extensions.isEmpty()) extensions else (extensions + membersNamed(call)).distinct()
            }
        }

    private fun localFunction(
        call: CallSite,
        file: FileSummary,
    ): FunctionSummary? =
        functionsByName[call.name]
            .orEmpty()
            .filter { it.filePath == file.path && it.visibleIn?.contains(call.offset) == true && it.accepts(call) }
            .minByOrNull { function -> function.visibleIn?.let { it.last - it.first } ?: 0 }

    private fun ownMembers(
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> = membersOf(call.enclosingClasses.mapNotNull { findClass(it, file) }, call)

    /** Functions outside classes and blocks that the imports and the package of [file] make visible. */
    private fun visibleFunctions(
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> {
        fun lookUp(qualifiedName: String) = functionsByQualifiedName[qualifiedName].orEmpty().filter { it.accepts(call) }
        val origins = file.imports.originsOf(call.name)
        if (origins.isNotEmpty()) return origins.flatMap(::lookUp)
        return lookUp(qualify(file.imports.packageName, call.name)).ifEmpty {
            file.imports.wildcards.flatMap { lookUp("$it.${call.name}") }
        }
    }

    private fun extensions(
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> =
        (
            listOfNotNull(
                localFunction(call, file),
            ) + ownMembers(call, file) + visibleFunctions(call, file)
        ).filter { it.receiverType != null }

    private fun resolveNamed(
        name: String,
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> {
        val owner = findClass(name, file) ?: return emptyList()
        return membersOf(listOf(owner), call).filter { it.isStatic || owner.isObject }
    }

    private fun resolveTyped(
        type: String,
        call: CallSite,
        file: FileSummary,
    ): List<FunctionSummary> {
        val owner = findClass(type, file)
        val types =
            owner?.let { hierarchyOf(it).map { ancestor -> ancestor.path.substringAfterLast('.') } }.orEmpty() +
                type.substringAfterLast('.') +
                "Any"
        return membersOf(listOfNotNull(owner), call).ifEmpty { extensions(call, file).filter { it.receiverType in types } }
    }

    private fun membersNamed(call: CallSite): List<FunctionSummary> =
        functionsByName[call.name].orEmpty().filter {
            it.owner != null && it.visibleIn == null && it.receiverType == null && it.accepts(call)
        }

    /** Members called like [call] in the first class of each hierarchy that declares one. */
    private fun membersOf(
        owners: List<ClassSummary>,
        call: CallSite,
    ): List<FunctionSummary> =
        owners
            .asSequence()
            .flatMap { hierarchyOf(it) }
            .map { type -> functionsByOwner[type.qualifiedName].orEmpty().filter { it.name == call.name && it.accepts(call) } }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

    fun declaresFunction(name: String): Boolean = name in functionsByName

    // ---------------------------------------------------------------- properties

    /** Whether the property [name] of the class [type] is text; `null` when the project does not declare it. */
    fun isTextProperty(
        name: String,
        type: String,
        file: FileSummary,
    ): Boolean? =
        findClass(type, file)
            ?.let(::hierarchyOf)
            ?.firstNotNullOfOrNull { owner -> propertiesByOwner[owner.qualifiedName]?.firstOrNull { it.name == name } }
            ?.isText

    /** Whether [name], used without a receiver in [file], is a top-level property of the project declared as text. */
    fun isTextVariable(
        name: String,
        file: FileSummary,
    ): Boolean {
        val declared = visibleNames(name, file).firstNotNullOfOrNull { topLevelProperties[it] }
        return declared?.all { it.isText } == true
    }

    /** Qualified names that the top-level declaration called [name] in [file] may have, in the order of Kotlin. */
    private fun visibleNames(
        name: String,
        file: FileSummary,
    ): List<String> =
        file.imports.originsOf(name).ifEmpty {
            listOf(qualify(file.imports.packageName, name)) + file.imports.wildcards.map { "$it.$name" }
        }

    // ---------------------------------------------------------------- classes

    /** [type] and its project supertypes, nearest first. */
    private fun hierarchyOf(type: ClassSummary): List<ClassSummary> =
        hierarchies[type] ?: run {
            val result = linkedSetOf(type)
            val pending = ArrayDeque(listOf(type))
            while (pending.isNotEmpty()) {
                val current = pending.removeFirst()
                val file = filesByPath.getValue(current.filePath)
                current.supertypes
                    .mapNotNull { findClass(it, file, current.path) }
                    .filter(result::add)
                    .forEach(pending::add)
            }
            result.toList().also { hierarchies[type] = it }
        }

    /**
     * The project class called [name] in [file], or `null` when the project does not declare it.
     *
     * @param from Path of the class where the name is used, whose nested classes are also in scope.
     */
    fun findClass(
        name: String,
        file: FileSummary,
        from: String = "",
    ): ClassSummary? {
        val first = name.substringBefore('.')
        val origins = file.imports.originsOf(first)
        val packageName = file.imports.packageName
        val nested =
            generateSequence(from) {
                it.substringBeforeLast('.', "")
            }.takeWhile { it.isNotEmpty() }.map { qualify(packageName, "$it.$name") }
        val outer =
            if (origins.isNotEmpty()) {
                origins.map { it + name.removePrefix(first) }
            } else {
                listOf(qualify(packageName, name)) + file.imports.wildcards.map { "$it.$name" } + name
            }
        val matches = (nested + outer).map { classesByQualifiedName[it].orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        // The same class may exist in several source sets (expect/actual): prefer the one in this file.
        return matches.firstOrNull { it.filePath == file.path } ?: matches.firstOrNull()
    }

    /**
     * Whether a class is a Kotest specification, following its supertypes across files. The classes of
     * Kotest that define the styles may be among the analysed files; they are not specifications themselves.
     *
     * @return the style, [SpecResolution.UnknownStyle] when only the name suggests a specification,
     *   or `null` when it is not one.
     */
    fun specOf(type: ClassSummary): SpecResolution? = if (libraryStyle(type) != null) null else styleOf(type)

    private fun styleOf(type: ClassSummary): SpecResolution? =
        hierarchyOf(type).firstNotNullOfOrNull { ancestor -> libraryStyle(ancestor) ?: externalSpec(ancestor) }

    private fun libraryStyle(type: ClassSummary): SpecResolution? = SpecStyle.ofLibraryClass(type.qualifiedName)?.let(SpecResolution::Known)

    /**
     * Qualified names of the declarations of the project that may hold the tests of the specification [name]:
     * its base classes, the functions and lambdas in variables that it uses, and the names it uses as values,
     * which may be factories (`include(shared)`) and are not looked up.
     */
    fun declarationsUsedBy(
        name: String,
        calls: List<CallSite>,
        file: FileSummary,
    ): Set<String> {
        val bases = findClass(name, file)?.let(::hierarchyOf).orEmpty().map { it.qualifiedName }
        val values = calls.filter { it.receiver == Receiver.None && it.argumentCount == null }.flatMap { visibleNames(it.name, file) }
        return (bases + values + calls.flatMap { resolve(it, file) }.map { it.qualifiedName }).toSet()
    }

    /** Whether [call] runs a function of the project, other than the one of Kotest, whose sources may be analysed. */
    fun isDeclaredByProject(
        call: CallSite,
        file: FileSummary,
    ): Boolean = resolve(call, file).any { !KotestDsl.isInLibrary(it.packageName) }

    /**
     * Style in which a function or a lambda with the receiver [type] (`fun FunSpec.shared() { }`) declares
     * blocks, or `null` when the receiver is neither a specification nor one of the scopes that accept blocks.
     *
     * @param type Name as written, which may be qualified.
     */
    fun specOfReceiver(
        type: String,
        file: FileSummary,
    ): SpecResolution? {
        val declared = findClass(type, file)
        val ofProject = declared?.let(::styleOf)
        if (ofProject != null) return ofProject
        val qualifiedName = declared?.qualifiedName ?: file.imports.expand(type)
        // A class of the project that only looks like a scope of Kotest.
        if (declared != null && !KotestDsl.isInLibrary(qualifiedName)) return null
        val isImported = KotestDsl.isInLibrary(qualifiedName)
        if (!isImported && file.imports.originsOf(type.substringBefore('.')).isNotEmpty()) return null
        val style = SpecStyle.ofReceiver(qualifiedName.substringAfterLast('.')) ?: kotlinTestStyle(qualifiedName, file)
        return style?.let(SpecResolution::Known)
    }

    /** The names of KotlinTest that Kotest does not have are only trusted with an import of KotlinTest. */
    private fun kotlinTestStyle(
        qualifiedName: String,
        file: FileSummary,
    ): SpecStyle? {
        val isKotlinTest =
            qualifiedName.startsWith("${KotestDsl.KOTLINTEST_PACKAGE}.") ||
                file.imports.hasWildcardFrom(setOf(KotestDsl.KOTLINTEST_PACKAGE))
        return if (isKotlinTest) SpecStyle.ofKotlinTest(qualifiedName) else null
    }

    private fun externalSpec(type: ClassSummary): SpecResolution? {
        val file = filesByPath.getValue(type.filePath)
        return type.supertypes.filter { findClass(it, file, type.path) == null }.firstNotNullOfOrNull { supertype ->
            val qualifiedName = file.imports.originsOf(supertype).firstOrNull() ?: supertype
            val simpleName = qualifiedName.substringAfterLast('.')
            val style = SpecStyle.ofClass(simpleName) ?: kotlinTestStyle(qualifiedName, file)
            when {
                style != null -> SpecResolution.Known(style)
                KotestDsl.looksLikeSpec(simpleName, qualifiedName) -> SpecResolution.UnknownStyle
                else -> null
            }
        }
    }

    private companion object {
        val NEVER: (Set<String>) -> Boolean = { false }

        fun qualify(
            packageName: String,
            name: String,
        ): String = if (packageName.isEmpty()) name else "$packageName.$name"
    }
}

/** Outcome of [ProjectIndex.specOf]. */
sealed interface SpecResolution {
    data class Known(
        val style: SpecStyle,
    ) : SpecResolution

    /** The base class was not found; its name ends with `Spec`. */
    data object UnknownStyle : SpecResolution
}

/** Outcome of [ProjectIndex.helperVerdict]. */
sealed interface HelperVerdict {
    data object None : HelperVerdict

    /** @property isCertain Whether the helper asserts every time it runs, and not only under a condition. */
    data class Asserts(
        val helper: FunctionSummary,
        val isCertain: Boolean,
    ) : HelperVerdict

    /** Several functions match and not all of them assert. */
    data class Ambiguous(
        val candidates: List<FunctionSummary>,
    ) : HelperVerdict
}
