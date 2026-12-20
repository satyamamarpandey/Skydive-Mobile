package dev.updraft.core.workflow

// Workflows (docs/NATIVE-APPS-SPEC.md 4.11, phase A13). A workflow is **data, never a stored permission**: a name, up to five inputs and up to forty
// steps, each step an app and one command line. The file format is shared with iOS (ios/.../ControllerKit/Workflow, phase I15) and is the same
// byte for byte:
//
//   { id, v: 1, name <= 40, createdAt, imported: bool, platform: "android" | "ios",
//     inputs: [{ key: [a-z][a-z0-9_]{0,19}, label <= 40 }]            (at most 5)
//     steps:  [{ app, line }]                                          (at most 40, line <= 300) }
//
// `createdAt` is milliseconds since 1970 as an integer. Members are written in that order and the file is always re-serialised in this canonical
// form, so an imported file cannot carry anything the format does not name. `shared/fixtures/workflows/` holds the cases both platforms test.

object WorkflowLimits {
    const val MAX_STEPS = 40
    const val MAX_INPUTS = 5
    const val MAX_LINE = 300
    const val MAX_NAME = 40
    const val MAX_LABEL = 40
    const val MAX_APP = 64

    /** The most workflows the app keeps. */
    const val MAX_STORED = 30

    /** `waitfor "text" MS` waits at most this long (4.11). */
    const val MAX_WAITFOR_MS = 30_000
    const val DEFAULT_WAITFOR_MS = 3_000

    /** `wait MS` is the grammar's own limit. */
    const val MAX_WAIT_MS = 10_000

    /** The text of a `waitfor`, an `expect` or a visible name. */
    const val MAX_TEXT = 120

    /** What a person may give for one input. */
    const val MAX_INPUT_VALUE = 300

    /** The size of a file `import` will read, in UTF-8 bytes. */
    const val MAX_FILE_BYTES = 100_000
    const val FORMAT_VERSION = 1

    /** The key of an input: `[a-z][a-z0-9_]{0,19}`. */
    fun isValidKey(k: String): Boolean {
        if (k.length !in 1..20) return false
        if (k[0] !in 'a'..'z') return false
        return k.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }
    }
}

enum class WorkflowPlatform(val id: String) {
    ANDROID("android"), IOS("ios");

    companion object {
        fun of(id: String): WorkflowPlatform? = entries.firstOrNull { it.id == id }
    }
}

data class WorkflowInput(val key: String, val label: String)

/** [app] is the app the step was recorded in: a package name (Android), a declared app's id (iOS), or `home` for the Home Screen. */
data class WorkflowStep(val app: String, val line: String)

data class Workflow(
    val id: String,
    val name: String,
    val createdAt: Long,
    /** A workflow that came from a file: it shows its steps before the first run and its typed text is always shown (it was not written by the person). */
    val imported: Boolean = false,
    val platform: WorkflowPlatform = WorkflowPlatform.ANDROID,
    val inputs: List<WorkflowInput> = emptyList(),
    val steps: List<WorkflowStep>,
)

/** Why a workflow, a step or an input was refused. [message] is what the person reads (English, as on iOS). */
sealed class WorkflowError(val message: String) {
    data object NotJson : WorkflowError("That is not a workflow file.")
    data object TooBig : WorkflowError("That file is too big to be a workflow.")
    class BadFormat(why: String) : WorkflowError("This workflow file is not valid: $why.")
    data object BadName : WorkflowError("A workflow needs a name of 1 to ${WorkflowLimits.MAX_NAME} characters, with no control characters.")
    class BadInput(why: String) : WorkflowError("An input is not valid: $why.")
    data object TooManySteps : WorkflowError("A workflow has at most ${WorkflowLimits.MAX_STEPS} steps.")
    data object NoSteps : WorkflowError("A workflow needs at least one step.")
    class BadStep(val index: Int, why: String) : WorkflowError("Step ${index + 1} is not valid: $why.")
    data object LibraryFull : WorkflowError("You already have ${WorkflowLimits.MAX_STORED} workflows. Delete one first.")
    data object NotFound : WorkflowError("That workflow is not on this phone.")
    class MissingInput(val label: String) : WorkflowError("Fill in \"$label\" first.")
    class BadInputValue(val label: String, why: String) : WorkflowError("The value for \"$label\" is not valid: $why.")
    class UnknownInput(val key: String) : WorkflowError("{{$key}} is not an input of this workflow.")
    class UnnamedStep(val index: Int, what: String) :
        WorkflowError("Step ${index + 1} ($what) has no visible name, so it cannot be repeated safely. Do that step another way and save again.")
    class NotRecorded(why: String) : WorkflowError(why)

    /** Two errors are the same when they are the same kind with the same text (the tests compare them). */
    override fun equals(other: Any?): Boolean = other is WorkflowError && other::class == this::class && other.message == message
    override fun hashCode(): Int = message.hashCode()
    override fun toString(): String = "${this::class.simpleName}($message)"
}

/** What the library and the codec return: a value or the reason there is none. */
sealed interface WorkflowResult<out T> {
    data class Ok<T>(val value: T) : WorkflowResult<T>
    data class Failed(val error: WorkflowError) : WorkflowResult<Nothing>

    val okOrNull: T? get() = (this as? Ok)?.value
    val errorOrNull: WorkflowError? get() = (this as? Failed)?.error
}

internal fun <T> ok(v: T): WorkflowResult<T> = WorkflowResult.Ok(v)
internal fun fail(e: WorkflowError): WorkflowResult<Nothing> = WorkflowResult.Failed(e)

/**
 * Which text may appear in a workflow's names, labels, apps and lines: nothing a person cannot see or that changes how it is shown. The same
 * categories as iOS (`control`, `format`, `lineSeparator`, `paragraphSeparator`, `surrogate`, `privateUse`, `unassigned`). The trims are Foundation's
 * `whitespacesAndNewlines` and `whitespaces`, not JavaScript's, because the iOS code uses those and the two must agree on what is left.
 */
internal object WorkflowText {
    fun isClean(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            when (Character.getType(cp).toByte()) {
                Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                -> return false
            }
            i += Character.charCount(cp)
        }
        return true
    }

    fun isCleanLine(s: String, max: Int): Boolean = s.isNotEmpty() && s.length <= max && isClean(s) && trimSpaces(s).isNotEmpty()

    private fun isSeparator(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
        else -> false
    }

    /** Foundation `CharacterSet.whitespaces`: Zs and tab. */
    private fun isSpace(cp: Int): Boolean = cp == 0x09 || Character.getType(cp).toByte() == Character.SPACE_SEPARATOR

    /** Foundation `CharacterSet.whitespacesAndNewlines`: Z*, U+0009 to U+000D and U+0085. */
    private fun isSpaceOrNewline(cp: Int): Boolean = isSeparator(cp) || cp in 0x09..0x0D || cp == 0x85

    private fun trimBy(s: String, test: (Int) -> Boolean): String {
        var a = 0
        var b = s.length
        while (a < b) {
            val cp = s.codePointAt(a)
            if (!test(cp)) break
            a += Character.charCount(cp)
        }
        while (b > a) {
            val cp = s.codePointBefore(b)
            if (!test(cp)) break
            b -= Character.charCount(cp)
        }
        return s.substring(a, b)
    }

    fun trimSpaces(s: String): String = trimBy(s, ::isSpace)
    fun trimAll(s: String): String = trimBy(s, ::isSpaceOrNewline)
}
