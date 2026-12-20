# KotSniff

KotSniff is a static analyser that detects **test smells** in Kotlin test suites
written with **Kotest** (also under its old name, **KotlinTest**) and **MockK**. It parses Kotlin source into PSI, without
resolving types, and reports every finding — and every candidate it decided *not*
to report — in several formats.

> Status: research/engineering tool. The detectors are evaluated against a
> hand-annotated reference corpus (see [Reference corpus](#reference-corpus)).
> It is **not** a compiler: names are resolved across files by comparing names,
> argument counts and imports, never types.

## Requirements

- JDK 17 (the build pins the toolchain to 17)
- No other runtime dependencies; Gradle is provided through the wrapper

## Build and test

```bash
./gradlew check          # compile + tests + lint (kotlinter)
./gradlew test           # tests only
./gradlew lintKotlin     # style checks
./gradlew formatKotlin   # auto-format
```

On Windows use `gradlew.bat` instead of `./gradlew`.

## Install

```bash
./gradlew :kotsniff-cli:installDist        # creates kotsniff-cli/build/install/kotsniff
./gradlew :kotsniff-cli:distZip            # creates kotsniff-cli/build/distributions/kotsniff-<version>.zip
./gradlew :kotsniff-cli:installCli         # copies installDist to ~/.kotsniff and updates PATH
```

## Usage

```bash
kotsniff -p <directory> [options]
```

| Option | Description | Default |
|---|---|---|
| `-p, --path <dir>` | Directory to analyse | `.` |
| `-f, --format <fmt>` | `markdown`, `json`, `text`, `html`, `sarif` | `markdown` |
| `-o, --output <file>` | Report path; missing directories are created | `<dir>/kotsniff-report.<ext>` |
| `--show-details` | Print each finding to the terminal | off |
| `--report-delay`, `--no-report-delay` | Analyse `delay(...)` as Sleepy Test | on |
| `-x, --exclude <glob>` | Skip files matching a glob (repeatable) | — |
| `--disable-rule <id>` | Disable a rule by id/name (repeatable) | — |
| `--severity <rule>=<level>` | Override a rule severity: `RULE=LEVEL` (repeatable) | rule default |
| `--configure-severity` | Interactive (arrow keys) severity editor; saves to `kotsniff.json` | — |
| `--list-rules` | List rules with their default severity and exit | — |
| `--allowed-number <n>` | Add a numeric literal to the magic-number allowlist (repeatable) | `-1,0,1,2` |
| `--no-default-allowed-numbers` | Drop the built-in allowlist; only numbers given explicitly are allowed | off |
| `--progress` | Show a live progress line during long analyses | off |
| `--report-source <mode>` | HTML source detail: `full` (whole file) or `snippet` | `full` |
| `--report-max-lines <n>` | Max lines embedded per file before context windowing (HTML; must be `>= 1`) | `2000` |
| `--config <file>` | Path to a JSON config file, which must exist | `<dir>/kotsniff.json` |
| `--no-fail` | Exit `0` even when smells are found | off |
| `--no-color` | Disable ANSI colours | off |
| `-q, --quiet` | Only print errors and the report path | off |
| `--version` | Print the version and exit | — |

Copies made by build tools are ignored by default and counted in the report:
`.gradle/`, `.git/` and `node_modules/` anywhere, and `build/`, `out/` and `bin/`
when they are outside a source root. A directory with one of these three names is
**not** ignored when it is inside `src/` or when the `package` of the file explains
it, because they are also legitimate package names.

### Exit codes

| Code | Meaning |
|---|---|
| `0` | Analysis succeeded; no smells found (or `--no-fail` was given). Exclusions do not count |
| `1` | Smells were found |
| `2` | The command could not run (unknown option, invalid target, missing or malformed config, report that cannot be written) |

### Configuration file

Optional `kotsniff.json` (or `--config`):

```json
{
  "exclude": ["**/generated/**"],
  "disabledRules": ["MAGIC_NUMBER_TEST"],
  "reportDelay": true,
  "allowedNumbers": ["404"],
  "defaultAllowedNumbers": true,
  "assertionFunctions": ["com.acme.testing.checkThat"],
  "reportMaxLines": 2000,
  "severities": {
    "MAGIC_NUMBER_TEST": "high",
    "Unknown Test": "info"
  }
}
```

- `reportDelay`: precedence is **CLI > file > default**.
- `allowedNumbers` are added to the defaults (`-1`, `0`, `1`, `2`), unless
  `defaultAllowedNumbers` is `false`.
- `assertionFunctions`: functions of libraries whose source is not analysed and that
  make assertions, by simple name (`checkThat`) or qualified name. Empty by default.
  Functions declared in the analysed project do not need to be listed.
- `reportMaxLines` must be `>= 1`; an invalid value is rejected before the scan with
  exit code `2`. It only limits the size of the HTML report.

A file written for version 0.2.0 still works: `maxAssertions` and references to the
removed Assertion Roulette rule are ignored with a warning.

Severity precedence: **`--severity` (CLI) > `severities` (file) > rule default**.
Rule ids/names are case-insensitive; levels are `info`, `low`, `medium`, `high`.
Run `kotsniff --list-rules` to see the defaults, or `kotsniff --configure-severity`
to edit them interactively (↑/↓ move, Enter edit, Esc finish).

Command-line values override the file where both are provided.

## Rules

| Id | Name | Severity | Description |
|---|---|---|---|
| `IGNORED_TEST` | Ignored Test | medium | Test, container or spec that never runs |
| `SLEEPY_TEST` | Sleepy Test | medium | Wait for a fixed time (`Thread.sleep`, `TimeUnit.X.sleep`, `delay`) |
| `CONDITIONAL_TEST_LOGIC` | Conditional Test Logic | medium | `if`/`when` as a statement of a leaf test |
| `EXCEPTION_HANDLING` | Exception Handling | medium | `try/catch` inside a leaf test |
| `UNKNOWN_TEST` | Unknown Test | high | Leaf test with no assertion or mock verification |
| `DUPLICATE_ASSERT` | Duplicate Assert | low | Same assertion repeated with nothing in between that may change the result |
| `MAGIC_NUMBER_TEST` | Magic Number Test | low | Numeric literal inside an assertion |

Three principles apply to every rule:

1. **No silent discard.** Code that looks like the smell but is discarded by a rule is
   listed in `excludedCandidates`, with a reason and the places that justify it.
2. **Doubt keeps the finding.** When the structure of the code is not enough to decide,
   the finding stays, with `requiresConfirmation: true` and `confirmationReason`.
3. **No thresholds.** Detection uses structure only. The single list of values is the
   allowlist of Magic Number Test.

### Unknown Test

Reported when no assertion is found in the test. If the test calls a function of the
project that asserts, directly or through other functions, it is excluded as
`ASSERTION_IN_HELPER`, with the name and place of the function. The call is resolved by:

- name, number of arguments (with defaults, `vararg` and trailing lambda) and argument names;
- the scoping order of Kotlin: local function, member of the class and its base classes,
  explicit import, same package, wildcard import;
- with a receiver: only members of an object or class written explicitly
  (`Checks.run()`), members of a variable whose type is evident in the file
  (`val robot = Robot()`), and extension functions;
- through a callable reference given to another function (`xs.forEach(::check)`), assumed to
  run like a lambda; its arguments are not visible, so overloads that disagree are a doubt;
- test code only: modules and source sets whose name contains the word *test*
  (`src/test`, `src/jvmTest`, `src/testFixtures`, `app-testing/src/main`), and files that
  declare Kotest tests.

When several functions match and not all of them assert, the finding is kept.
A test whose body is computed or declared in another file (`test("x", makeBody())`) counts as a test, but
nothing is known about its assertions: unless one is visible, it is excluded as `BODY_NOT_ANALYSED`.
`@Test(expected = X::class)` of AnnotationSpec counts as an assertion.

Metadata: `emptyBody`, `helperCandidates`; in exclusions, `helper`, `helperLocation` and
`assertionMayNotRun`. The last one marks tests in which every helper that asserts does it only
under a condition (`if (isRelease) x shouldBe y`, an early `return`, `?.let { }`, a `catch` that
swallows the failure, …): the test is still excluded, but it may finish without verifying
anything. A branch that ends with `throw` or `error()` does not count as a way to finish.

### Duplicate Assert

Two assertions are duplicates when they have the same tokens (layout and comments are
ignored, the content of strings is not), are in the same list of statements, and nothing
between them may change the verified state.

A **read** does not separate them: property and index accesses, operators, accessors
(`get…`, `is…`, `has…`, except `getAnd…` and `getOrPut`), constructors of `data`, `enum`
and `value` classes of the project, mock verifications, `println`, and the queries of the
standard library that modify neither their receiver nor their arguments (listed in
`CallCatalog`). Assignments, increments and **every other call** are assumed to change
something, also inside another assertion: `admin.delete(x).isSuccess shouldBe true`. So are
functions that wait (`eventually`, `continually`, `retry`), as `delay` is, and callable references
given to a function (`xs.map(::save)`). `User::name` is taken for a property, which is a read,
unless the project declares a function with that name.

| Exclusion | When |
|---|---|
| `STATE_MAY_CHANGE` | something between the two may change the state |
| `DIFFERENT_SCOPE` | different blocks, branches or receivers (`with`, `apply`, `withClue`, …) |
| `DIFFERENT_EXECUTION_FLOW` | one of them runs inside `launch`, `async`, `thread`, … |

Groups (`assertSoftly`, inspectors) are compared inside and as a whole. There is one
finding per sequence of repetitions, placed at the first repetition; `relatedLocations`
has all of them. If the repeated assertion itself calls something that may change state
(`it.next() shouldBe y`), it requires confirmation. Metadata: `repetitions`, `lines`.

### Exception Handling

`try` without `catch` is excluded (`RESOURCE_CLEANUP_ONLY`). The others are reported with
the metadata `pattern`:

| `pattern` | Meaning |
|---|---|
| `EXPECTS_EXCEPTION` | the `try` ends with `fail()`, `error()` or `throw`, not caught by its own handlers, or every handler only returns and one of these comes right after the `try`: the test fails if the exception does not occur. **The only one that `shouldThrow` can replace without changing what is verified** |
| `VERIFIES_IF_THROWN` | a handler makes assertions, but the `try` passes if nothing is thrown |
| `CAPTURES_OUTCOME` | the `try` is used as a value, or a handler assigns a variable read later; the effect depends on that use |
| `RETHROWS` | a handler ends with `throw` |
| `IGNORES_OR_LOGS` | none of the above |
| `IN_SUPPLIED_FUNCTION` | it is in a function given to the code under test, or in a double |

Other metadata: `caughtTypes`; `catchesOwnFailure`, when the `fail()` of the `try` is
swallowed by its own `catch`.

### Sleepy Test

`Thread.sleep`, `TimeUnit.X.sleep` and `delay` are recognised by syntax and imports,
qualified or not, also under an import alias. Methods of the domain with the same names
are not. Each wait is classified in the metadata `purpose`:

| `purpose` | When | Result |
|---|---|---|
| `SYNCHRONIZATION` | the test itself waits, also inside scope functions, loops, `runBlocking`, `withContext`, `repeat`, … | reported |
| `SIMULATION` | inside a stub answer, an object or class declared in the test, or a function given to **production code of the project** | excluded (`SIMULATED_DURATION`) |
| `UNDETERMINED` | anything else: another coroutine, a helper function, an unknown library | reported, with `runBy` |

A lambda kept in a variable and a local function are classified by where they are used.
`virtualTime` is `true` when `delay` runs in `runTest` or under `coroutineTestScope`; it
does not exclude the finding. Other metadata: `mechanism`.

### Ignored Test

Reported once, at the level that is disabled: `@Ignored`, `@Ignore` and `@Disabled`; names
that start with `!`; functions with the `x` prefix; and the literal `enabled = false` in
`config(...)` or in the default configuration of the spec. Execution that depends on a
condition (`enabledIf`, `enabledOrReasonIf`, `@EnabledIf`, `@DisabledIf`,
`enabled = <expression>`) is excluded as `CONDITIONAL_EXECUTION`. Metadata: `mechanism`,
`level`. Every finding of the other rules tells, in `testBlock.disabledBy`, whether its
block is disabled by itself, by a container or by the spec.

### Conditional Test Logic

Reported for `if` and `when` in statement position, including the body without braces of a
loop or branch, once per `else if` chain. `VALUE_PRODUCING_CONDITIONAL` excludes the
conditional that ends a lambda whose result is used (`xs.map { if (c) a else b }`) and the
ones in the answer of a stub. If it is not known whether the function uses the result, the
finding requires confirmation. Loops and `throw` are outside the adopted definition.

### Magic Number Test

Literals are compared with the allowlist **by value**: `1`, `1L`, `1.0`, `1u` and `0x1` are
equal, and literals larger than `Long` are read. The sign is part of the value: allowing `5`
does not allow `-5`, and `-5.toLong()` is negative. Metadata: `value` (with
sign), `sign` and `role`, which never excludes a finding:

| `role` | Example (`5`) |
|---|---|
| `EXPECTED_VALUE` | `x shouldBe 5`, `assertEquals(5, x)`, `verify { repo.save(5) }` |
| `VERIFICATION_COUNT` | `verify(exactly = 5) { … }` |
| `MATCHER_ARGUMENT` | `xs shouldHaveSize 5`, `y plusOrMinus 5`, `xs.forExactly(5) { … }` |
| `INPUT` | `sum(5) shouldBe x`, `xs[5] shouldBe x` |
| `OTHER` | `x + 5 shouldBe y` |

The default allowlist is `-1`, `0`, `1` and `2`: the values ignored by the default configurations of [Checkstyle](https://checkstyle.sourceforge.io/checks/coding/magicnumber.html)
and [detekt](https://detekt.dev/docs/rules/style/#magicnumber),
taken as a whole. `100`, allowed until 0.2.0, was removed for lack of a justification. Use `--no-default-allowed-numbers` to choose the list yourself.

## Detection model

### Two passes

The first pass reduces every file to a summary (functions, classes, imports, and which
functions assert), without keeping syntax trees. The second runs the rules with that index.
Whether a function asserts is computed to a fixed point, so recursion needs no depth limit.

### Test blocks

Rules inspect **leaf tests**; containers are never inspected directly, and nothing inside a
leaf is taken for another test. Blocks are found in:

- classes that extend a Kotest style, directly or through base classes in any analysed file;
- test factories (`funSpec { }`, `stringSpec { }`, …);
- extension functions of a style or of its scopes: `fun FunSpec.shared() { }`;
- lambdas whose declared type has a style or scope as receiver: `val body: FunSpec.() -> Unit = { }`, or
  the ones returned by `fun body(): FunSpec.() -> Unit`.

In the last two, tests count once, where they are written, whatever the number of specifications that use them.

- **Styles:** StringSpec, FunSpec, BehaviorSpec, DescribeSpec, ShouldSpec, ExpectSpec,
  FreeSpec, WordSpec, FeatureSpec and AnnotationSpec. The style decides which names declare
  a block: `expect("x") { }` is a test only in ExpectSpec.
- **Configuration:** `test("x").config(...) { }`, `"x".config(...) { }`, `"x".config(...) - { }` and, until
  KotlinTest 3.0, `test("x") { }.config(...)`.
- **Names:** any expression in the functions (`test(case.name) { }`) and in `name - { }` of FreeSpec. In
  `name { }` and `name should { }`, which have other meanings in Kotlin, the name must certainly be text: a
  literal, a concatenation that starts with text, `X::f.name`, or a variable or property declared as `String`
  in the analysed code. `case.description { }` counts if the type of `case` is evident, or if `case` is the
  element of an iteration and the file itself declares the property; otherwise it is not a test.
- **Bodies:** a lambda after the call or inside the parentheses, or a `val` or function of the same file
  (`test("x", body)`, `withData(rows, ::check)`). A body shared by several tests is analysed in each one.
- **Data-driven:** `withData` and the variants of Kotest 6 (`withTests`, `withContexts`, …) are
  containers when their lambda declares blocks, and one test otherwise.
- **KotlinTest** (`io.kotlintest`, 2.x and 3.x): the same ten styles and their abstract bases, with the blocks
  that Kotest dropped: `"name" { }` as a container of ShouldSpec, and `and` in DescribeSpec and FeatureSpec.
- **Sources of Kotest:** when they are part of the analysed code, its styles, scopes, data functions and
  matchers are recognised by their package. A class of the project called `FunSpec` in another package is not a style.
- **Unknown base class:** a class whose base is not in the analysed sources is a spec when
  the base name ends with `Spec`. Its style is unknown, so a block needs a name given as text.

### Assertions

- Matchers: `a shouldBe b`, `a.shouldBe(b)`, and calls on an implicit receiver if the matcher
  is imported from Kotest or declared by the project.
- Functions of Kotest, KotlinTest, kotlin.test, JUnit 4/5, AssertJ, Hamcrest, Truth, Strikt and MockK, called
  **without a receiver** or through an assertion class (`Assertions.assertThrows`). With any
  other receiver they are methods of the domain: `signature.verify(x)`, `logger.error(x)`.
- An import from another library, or a declaration of the project with the same name, changes
  the meaning; a declaration of the project counts if its body asserts.
- Fluent chains count as a whole, and only if some call verifies: `assertThat(x).isEqualTo(y)`.
- `forAll`/`forNone` of the property module, and `verifyAll`/`verifyNone` of KotlinTest, assert through their
  boolean result.
- `assertSoftly`, `withClue`, `assertAll`, `checkAll`, `eventually`, data tables and collection
  inspectors only run the assertions inside them.
- `throw AssertionError("…")` and `throw failure("…")` of Kotest count as `fail()` does; no other exception is an assertion.
- `every { }`/`coEvery { }` is stubbing, not an assertion.

The vocabulary was checked against the sources of Kotest 5.9.1 and 6.3.0, KotlinTest 2.0.7, 3.0.6,
3.1.11, 3.2.1, 3.3.3 and 3.4.2, MockK 1.13.14,
kotlin-test 2.0.0, JUnit 5.11.4 and 4.13.2, AssertJ 3.26.3, Hamcrest 2.2, Truth 1.4.4,
Strikt 0.34.1, Mockito 5.14.2 and kotlinx.coroutines 1.8.1.

## Reports

- **Console** – summary and, with `--show-details`, per-finding output.
- **JSON** – versioned schema consumed programmatically, with the complete data.
- **Markdown / text** – human-readable artefacts.
- **HTML** – a single, self-contained file (no network required) with three pages: an overview,
  the findings and the exclusions. The lists can be searched, filtered and grouped by file or
  smell, next to the source; every entry has its own address (`report.html#finding-12`). There
  are a light and a dark theme and keyboard shortcuts (press `?`).
- **SARIF 2.1.0** – interoperability with code-scanning tools and IDEs.

All formats are produced from the same model. Exclusions are listed one by one in JSON
and HTML, and summarised by rule and reason in the others meant for reading. Two runs on the
same input differ only in the elapsed time.

**Instance and occurrence.** An *instance* is a test block with a smell; it groups all the
*occurrences* of that smell in the block. They are always reported separately.

### JSON schema (version 3)

| Field | Content |
|---|---|
| `schemaVersion`, `toolVersion` | `3`, `0.4.0` |
| `toolCommit` | commit KotSniff was built from, with `-dirty` if there were uncommitted changes |
| `projectName`, `projectCommit` | analysed directory; its commit, when it is the root of a git checkout |
| `configuration` | effective settings: `reportDelay`, `allowedNumbers`, `disabledRules`, `severities`, `assertionFunctions`, `exclude` |
| `sources` | `kotlinFiles`/`kotlinLines` (**all** Kotlin code, production included), `testFiles`/`testFileLines` (files with at least one Kotest block), `tests`, `containers`, `ignoredFiles`, `ignoredBuildFiles` |
| `timeTakenMs` | the only field that varies between equal runs |
| `occurrences`, `instances`, `severityCounts` | totals |
| `rules[]` | `instances`, `occurrences` and `excluded` of each rule |
| `smellInstances[]` | `ruleId`, `blockId`, `occurrences`, `locations` |
| `smells[]` | one entry per occurrence: rule, severity, message, `location`, `codeSnippet`, `metadata`, `testBlock`, `relatedLocations` |
| `excludedCandidates[]` | `ruleId`, `reason`, `explanation`, `location`, `codeSnippet`, `testBlock`, `relatedLocations`, `metadata` |
| `failedFiles[]` | files that could not be analysed: `filePath`, `reason` and, for syntax errors, the `line` and the `message` of the parser |
| `specsWithoutTests[]` | specifications in which no test was recognised: `spec`, `filePath`, `line`, `style`, `testsDeclaredIn` |

A `testBlock` has `id`, `name`, `kind` (`TEST`, `CONTAINER`, `SPEC`), `containers`, `spec`,
`style`, `filePath`, `line`, `endLine` and `disabledBy`. The `id` is
`path::spec::container > name`, plus `#2`, `#3`, … for repeated names. It does not use line
numbers, so it survives edits elsewhere in the file.

`specsWithoutTests` shows what may have been missed. Abstract classes are left out, because they do not run.
`testsDeclaredIn` names the declarations used by the specification in which tests were recognised, such as
a base class or a function with its body; when it is empty, the specification has no tests or is written in a
way that KotSniff does not know.

Lines are counted as line breaks plus one: blank lines, comments and the empty line after a
final line break are included.

KotSniff 0.4.0 added `failedFiles[].line`, `failedFiles[].message`, `specsWithoutTests` and the exclusion reason
`BODY_NOT_ANALYSED`. Nothing was renamed or removed, so the version of the schema is the same.

Changes from version 2: `totalFilesScanned` and `totalLinesOfCode`, which were mistaken for
totals of test code, became `sources`; `smellsFound` became `occurrences`; `smellsByType`
became `rules`; blocks, instances, exclusions and configuration are new.

## Reference corpus

The analyser is validated against a hand-annotated corpus in
`kotsniff-analyzer/src/test/resources/corpus/` (see `manifest.csv`). Each fixture
declares its expected findings at **occurrence level** (`RULE@line:column`); the
`CorpusRegressionTest` compares the actual finding set against it, so a missing
finding, an unexpected finding, a wrong location, a wrong rule id or a duplicate
finding all fail the test. Expected exclusions are compared in the same way, and the
files under `projects/<name>/` are analysed together, as one project. Occurrences prefixed with `~` document knowingly
unsupported behaviour: they are asserted as regression guards but excluded from
the metrics.

Per-rule precision/recall/F1 are computed from occurrence-level matching and
written to `kotsniff-analyzer/build/corpus-metrics.csv`. The zero-denominator
convention is explicit: precision (resp. recall) is `1.0` when there is nothing
to predict (resp. observe).

These are **synthetic regression metrics** — conformance to hand-written
expectations on a small corpus — and **not** evidence of precision or recall on
real projects. Empirical validity requires a separate study against real
repositories and is out of scope here.

## Known limitations

- **No types.** Two functions with the same name and number of arguments cannot be told
  apart; the finding is kept with the doubt recorded. A member called on a receiver whose
  type is not evident in the file is not followed.
- Helpers that are not in the analysed sources (other repositories, generated code) are not
  visible: such tests are reported as `UNKNOWN_TEST` unless listed in `assertionFunctions`.
  A callable reference kept in a variable (`val f = ::check`) is not followed either.
- A lambda argument is assumed to **execute**, and so is a local function declared in the
  test; an assertion that never runs is still counted.
- Property getters, operators and accessors are assumed to be reads in Duplicate Assert.
- Functions of the project that wrap Kotest under another name (`scenarioOf("x") { }` that calls `test`) are
  not followed, and neither are specifications created as anonymous objects (`object : FunSpec({ })`).
  Specifications without any recognised test are listed in `specsWithoutTests`.
- A body in a variable declared without a type (`val body = { test("x") { } }`) opens no specification.
- Duplicate Assert does not follow a function kept in a variable and given to a query
  (`xs.map(save)`), nor a reference to a function of a library type (`files.map(File::delete)`).
- A helper called on the receiver of a lambda (`robot { seesTitle() }`) is not followed: the test is
  reported as `UNKNOWN_TEST`.
- A method of a library whose name looks like a matcher (`policy.shouldRetry(x)`) counts as an
  assertion. Methods declared by the project do not.
- Type aliases of base classes are not followed, and neither are configurations kept in
  variables (`config(slowTest)`) or set for the whole project.
- A `withData` test counts once, whatever the number of rows.
- Duplicate Assert does not detect equivalent assertions written differently.
- Files with syntax errors, or nested too deeply to be visited, are reported as failed and **not**
  analysed; the others are not affected. The parser is the one of Kotlin 2.5.0, which reads context
  parameters, both forms of destructuring (`val [a, b] = p`, `(val a = x) = p`) and companion blocks without
  enabling any feature. Errors inside documentation comments are ignored. Templates (`${PACKAGE_NAME}`) and
  test data with several files in one are not valid Kotlin.
- Ignored tests are also analysed by the other rules; `disabledBy` tells them apart.

## Reproducibility

```bash
./gradlew clean check
cat kotsniff-analyzer/build/corpus-metrics.csv
kotsniff -p <dir> -f json -o report.json
```

## Changes in 0.4.0

- KotlinTest is recognised with the same quality as Kotest: assertions, properties, tables, inspectors,
  styles, scopes and settings.
- The sources of Kotest may be part of the analysed code.
- New places and forms of tests: bodies of specifications in functions and properties, computed names, and
  bodies inside the parentheses, in variables or in functions.
- Parser of Kotlin 2.5.0; failed files tell the line and the message of the error.
- `specsWithoutTests` lists the specifications in which no test was recognised.
- `try { …; throw failure("…") } catch (e: Exception)` expects an exception, because `failure` of Kotest creates
  an `AssertionError`; a `try` that ends with `shouldFail { }` does not.
- `try { … } catch (e: X) { return }` followed by a failure also expects an exception, and `assertTrue(false)` and
  `assertFalse(true)` count as failures.
- Throwing an `AssertionError` is an assertion.

## Changes in 0.3.0

- **Assertion Roulette was removed.** It counted assertions against a limit without
  justification, which is not the smell (not knowing which assertion failed).
- Two-pass analysis with a project index; helper functions and base classes in other files.
- Auditable exclusions, test block identification, instances, JSON schema 3.
- The magic-number allowlist is `-1`, `0`, `1`, `2` (it was `0`, `1`, `100`), and the sign counts.
- `delay` is analysed by default; every wait and every `try/catch` is classified.
- Kotlin 2.1.20, for files that use context parameters.

## License

MIT — see [LICENSE](LICENSE).
