package com.vagujhelyigergely.calculatorm3.ai

import androidx.annotation.StringRes

data class RecognitionResult(val raw: String, val answer: String)

/**
 * [messageRes], when non-zero, is a localized string resource the UI resolves (the solver has no
 * Context). [message] is the English fallback for callers that don't carry a resource id.
 */
class RecognitionException(
    message: String,
    val rawResponse: String,
    @StringRes val messageRes: Int = 0,
) : Exception(message)

/**
 * Common interface for AI backends that solve handwritten math from images.
 */
interface MathSolver {
    val isModelLoaded: Boolean

    /** Which compute backend the loaded model is running on ("GPU", "CPU", or "—"). */
    val activeBackend: String

    suspend fun loadModel(modelPath: String)

    /**
     * Solve the photo at [imagePath], calling [onToken] with the full output so far as it
     * streams. An empty string means the output restarts from scratch (e.g. a GPU→CPU retry).
     */
    /**
     * The original photo solve: one number on the last line ([SolverPrompts.SYSTEM_PROMPT]).
     * The app now solves photos step by step ([solveFromImageStepsStreaming]); this stays for
     * comparing the two prompts ([RealModelExtractionTest] with steps=false).
     */
    suspend fun solveFromImageStreaming(
        imagePath: String,
        onToken: suspend (partialRaw: String) -> Unit
    ): Result<RecognitionResult> = Result.failure(UnsupportedOperationException("No single-number solve"))

    /**
     * Solve a typed [problem] step by step ([SolverPrompts.STEPS_SYSTEM_PROMPT]). Succeeds with
     * the raw response and an empty answer: the caller parses it ([SolverPrompts.parseSteps]),
     * since an answer such as `x = 5` is a fine result here, not a failure.
     */
    suspend fun solveFromTextStreaming(
        problem: String,
        onToken: suspend (partialRaw: String) -> Unit
    ): Result<RecognitionResult> = Result.failure(UnsupportedOperationException("No text solving"))

    /**
     * Solve the problem in a picture step by step, like [solveFromTextStreaming] (same prompt and
     * result shape). Used for the handwriting pad, whose clean black-on-white ink is the problem
     * itself; photo scans keep [solveFromImageStreaming].
     */
    suspend fun solveFromImageStepsStreaming(
        imagePath: String,
        onToken: suspend (partialRaw: String) -> Unit
    ): Result<RecognitionResult> = Result.failure(UnsupportedOperationException("No image steps"))

    /**
     * Answer a question about an earlier answer. [message] carries everything the model needs
     * ([SolverPrompts.followUpMessage]): each follow-up is a fresh conversation built from saved
     * text, so it works the same whether or not the engine still holds the earlier one.
     */
    suspend fun followUpStreaming(
        message: String,
        onToken: suspend (partialRaw: String) -> Unit
    ): Result<RecognitionResult> = Result.failure(UnsupportedOperationException("No follow-ups"))

    /**
     * Interrupt an in-flight [solveFromImageStreaming] so native generation stops promptly.
     * Must be safe to call WITHOUT holding the backend's internal lock — the running inference
     * already holds it, and this is only a signal to the native side, not a state change.
     * No-op by default for backends without a hard stop.
     */
    fun cancel() {}

    /**
     * Image-token budget for the next [loadModel] (null = the engine default). It's fixed when
     * the model loads, so a change takes effect on the next load. No-op for solvers without it.
     */
    fun setVisualTokenBudget(budget: Int?) {}

    suspend fun release()
}

/**
 * A typed problem's parsed step-by-step answer ([SolverPrompts.parseSteps]).
 * [problem]: how the model restated it. [steps]: the working, as Markdown. [answer]: the final
 * answer as written (may be `x = 5` or a fraction). [usableAnswer]: the number for "Use", or ""
 * when the answer isn't a single number that agrees with the working. [calculated]: the
 * calculator's own result, set only when the model's [answer] was a different number
 * ([SolverPrompts.checkedByCalculator]); it's then what is shown and offered.
 */
data class SolvedSteps(
    val problem: String,
    val steps: String,
    val answer: String,
    val usableAnswer: String,
    val calculated: String? = null,
) {
    /** The answer to show: the calculator's where the model's was wrong. */
    val shownAnswer: String get() = calculated ?: answer
}

/** Shared prompts used by all backends. */
object SolverPrompts {
    const val SYSTEM_PROMPT =
        "You are a math solver. When shown an image of a handwritten mathematical " +
        "expression, identify the expression and calculate the answer. " +
        "Show your work briefly: state the expression you see, then calculate " +
        "step by step, and give the final numerical answer on the last line. " +
        "The final line must contain only the number."

    const val USER_PROMPT =
        "Calculate the result of the mathematical expression in this image."

    /**
     * For typed problems: a fixed shape that [parseSteps] reads back. Always in English, where the
     * model writes best: without saying so, a problem typed in another language got its working
     * in that language (often broken), and answers in the app's language are translated from
     * English afterwards.
     */
    const val STEPS_SYSTEM_PROMPT =
        "You are a math tutor. Solve the user's math problem step by step.\n" +
        "Write the problem and the steps in English, even if the problem is in another language.\n" +
        "Reply in exactly this format and nothing else:\n" +
        "Problem: <the problem, restated in one line>\n" +
        "1. <first step>\n" +
        "2. <next step>\n" +
        "(at most 4 steps, one short line each)\n" +
        "Answer: <only the final answer, e.g. 42 or x = 5; a number without units where possible>"

    /**
     * For a question about an answer the user already has ([followUpMessage]). Replies are in
     * English, where the model writes best; with answers in the app's language, the app
     * translates them (AnswerTranslator).
     */
    const val FOLLOW_UP_SYSTEM_PROMPT =
        "You are a math tutor. The user has a math problem, its answer and the working, and asks " +
        "a question about it. Answer only that question, briefly and clearly, in English: a " +
        "few short sentences or steps."

    /**
     * The single message for a follow-up: the problem as read, the answer, the working (steps,
     * or a photo scan's whole output), up to [MAX_EARLIER] earlier questions with their replies,
     * then the new [question]. Built fresh each time from saved text.
     */
    fun followUpMessage(
        problem: String,
        answer: String,
        working: String,
        earlier: List<Pair<String, String>>,
        question: String,
    ): String = buildString {
        if (problem.isNotBlank()) append("Problem: ").append(problem.trim()).append("\n")
        if (answer.isNotBlank()) append("Answer: ").append(answer.trim()).append("\n")
        if (working.isNotBlank()) append("Working:\n").append(working.trim()).append("\n")
        earlier.takeLast(MAX_EARLIER).forEach { (q, a) ->
            append("\nEarlier question: ").append(q.trim()).append("\n")
            append("Your reply: ").append(a.trim()).append("\n")
        }
        append("\nQuestion: ").append(question.trim())
    }

    /** Earlier exchanges a follow-up may carry (2 questions per answer → at most 1 earlier). */
    private const val MAX_EARLIER = 1

    /** The user turn that goes with a handwritten picture under [STEPS_SYSTEM_PROMPT]. */
    const val STEPS_IMAGE_USER_PROMPT = "Solve the handwritten math problem in this image."

    /**
     * Said again with the problem itself: in the system prompt alone, a problem typed in another
     * language still got its working in that language (measured on a Note 9: mostly so for
     * Hungarian and Turkish).
     */
    const val IN_ENGLISH = "(Write the problem and the steps in English.)"

    /** The user turn for a typed [problem] under [STEPS_SYSTEM_PROMPT]. */
    fun stepsMessage(problem: String): String = "${problem.trim()}\n\n$IN_ENGLISH"

    // A label with optional Markdown emphasis or heading marks around it ("**Answer:**",
    // "## Problem:"). Only the label's own decoration is removed: a '*' in the maths after it
    // ("5*4+3") must stay.
    // A list bullet may come first: "- **Answer:** 42" ("*" bullets are covered by [#*_\\s]).
    // The answer line may also be numbered like the steps: "4. Answer: 2".
    private val problemLabel = Regex("^\\s*(?:[-•]\\s+)?[#*_\\s]*problem[*_]*\\s*:[*_]*\\s*", RegexOption.IGNORE_CASE)
    private val answerLabel = Regex("^\\s*(?:[-•]\\s+|\\d+[.)]\\s+)?[#*_\\s]*(final\\s+)?answer[*_]*\\s*:[*_]*\\s*", RegexOption.IGNORE_CASE)
    // The model sometimes restates the picture prompt itself: "Solve the handwritten math problem 7+5".
    private val promptEcho = Regex(
        "^solve the (handwritten )?math problem( in this image)?\\s*[:.]?\\s*", RegexOption.IGNORE_CASE
    )

    /**
     * Read a [STEPS_SYSTEM_PROMPT] response, or null if it has no `Answer:` line (the caller then
     * shows the raw output to check). Labels may carry Markdown emphasis (`**Answer:**`). With
     * no `Problem:` line the problem is [typed]. The answer is offered for "Use" only if it's a
     * plain number (also as an equation's one solution, "x = 5") that [extractAnswer] accepts against the working.
     */
    fun parseSteps(raw: String, typed: String): SolvedSteps? {
        val lines = raw.trim().lines()
        val answerIndex = lines.indexOfLast { answerLabel.containsMatchIn(it) }
        if (answerIndex < 0) return null
        // A bold answer ("**Answer: 42**", "Answer: **42**", "__Answer: 42__") keeps no
        // dangling marks. Only marks at the very ends are touched: one inside is bold the
        // Markdown shows ("**1/4** or **0.25**") or a power ("2**10"), and stays.
        val line = lines[answerIndex]
        val label = answerLabel.find(line)?.value.orEmpty()
        var answer = line.substring(label.length).trim()
        // A list bullet before the label ("* Answer: …") isn't emphasis.
        val emphasis = label.replace(listBullet, "")
        for (mark in listOf("**", "__")) {
            val opened = emphasis.split(mark).size % 2 == 0
            val closer = if (opened) labelClosers.getValue(mark).find(answer) else null
            val inner = answer.removeSurrounding(mark)
            val odd = answer.split(mark).size % 2 == 0
            answer = when {
                // Bold around the whole value ("Answer: **42**"), also after a bold label that
                // didn't close before it ("**Answer: **42**").
                inner.length < answer.length && inner.isNotBlank() && mark !in inner -> inner.trim()
                // The label opened bold ("**Answer: 42**", "**Answer: 42**."): its closer is the
                // first mark that ends a word (not a power: "**Answer: 2**10"; in "**Answer: 1/4**
                // or **0.25**" the one after 1/4).
                closer != null -> answer.removeRange(closer.range).trim()
                // Glued to a bracket ("**Answer: 17**(12 + 5)", #157), the label's closer would
                // read as a power, but with the bold left open. Markdown closes its bold, so it's
                // the closer, before an aside: "17 (12 + 5)". Only when it's the one mark left;
                // before a digit or a sign ("2**10", "2**-1") it stays, as 210 or 2-1 would mislead.
                opened && answer.split(mark).size == 2 && bracketCloser.getValue(mark).containsMatchIn(answer) ->
                    answer.replace(bracketCloser.getValue(mark), " ").trim()
                odd && answer.endsWith(mark) -> answer.removeSuffix(mark).trim()
                odd && answer.startsWith(mark) -> answer.removePrefix(mark).trim()
                else -> answer
            }
        }
        // A bold-italic label ("***Answer: 42***", "***Answer: 42***.") leaves one more mark,
        // where its closer was.
        for (mark in listOf("*", "_")) {
            if (emphasis.count { it == mark[0] } % 2 == 1) {
                // The last one: an earlier "_" may be a subscript ("_Answer: x_{1} = 5_").
                labelClosers.getValue(mark).findAll(answer).lastOrNull()?.let { answer = answer.removeRange(it.range).trim() }
            } else {
                // Italics around the whole value ("Answer: *42*"), with no mark inside ("*2*3*").
                val inner = answer.removeSurrounding(mark)
                if (inner.length < answer.length && inner.isNotBlank() && mark !in inner) answer = inner.trim()
            }
        }
        if (answer.isEmpty()) return null
        val problemIndex = lines.indexOfFirst { problemLabel.containsMatchIn(it) }
            .takeIf { it in 0 until answerIndex }
        val problem = problemIndex?.let {
            lines[it].replace(problemLabel, "").replace(promptEcho, "").replace(IN_ENGLISH, "").trim()
        }
            ?.takeIf { it.isNotEmpty() } ?: typed.trim()
        val stepLines = lines.subList((problemIndex ?: -1) + 1, answerIndex)
        val steps = stepLines.joinToString("\n").trim()
        // A reply that corrects itself ("Wait, let's re-read the problem…") is shown, but its
        // answer isn't offered (#133, point 8): on a Note 9 the answer after such a turn was
        // still wrong (360 for 400), and the working before it no longer checks it.
        // The problem line is the user's text, not the model's ("Ann re-read the book…").
        val selfCorrected = lines.filterIndexed { i, _ -> i != problemIndex }.any { selfCorrection.containsMatchIn(it) }
        val usable = if (selfCorrected) "" else usableAnswer(stepLines, answer)
        return SolvedSteps(problem, steps, answer, usable)
    }

    // A "**" glued on both sides to a number or a bracket that opens one ("2**10", "2**(3)"). It's
    // a bold closer instead when bold was opened earlier on its line ("**17**(12 + 5)", see
    // powersToCarets), and never a power with a space beside it ("**17** (12 + 5)").
    private val starPower = Regex("(?<=[\\d)])\\*\\*(?=\\d|\\([\\d.(+\\-−])")

    /**
     * Each [starPower] "**" as "^", unless an odd number of "**" before it on its line make it a
     * bold closer before an aside ("**17**(12 + 5)"). Followed by a digit it's a power even then:
     * "**Answer: 2**10" isn't 210.
     */
    private fun powersToCarets(text: String): String = starPower.replace(text) { match ->
        val lineStart = text.lastIndexOf('\n', match.range.first) + 1
        val opened = text.substring(lineStart, match.range.first).split("**").size - 1
        if (opened % 2 == 1 && text.getOrNull(match.range.last + 1) == '(') match.value else "^"
    }

    // The model second-guessing itself: a line that starts "Wait," or "Hold on…" (with the
    // punctuation, so a step about "Wait time" isn't one), or that goes back to the problem or a
    // mistake ("let's re-read", "I made a mistake", "let me recalculate"). Not "let me check":
    // that's usually a verification of a right answer.
    private val selfCorrection = Regex(
        "^[\\s#*_>\\-•\\d.)]*(?:wait(?:\\s+a\\s+(?:moment|minute|second))?|hold on)\\s*[,.!:…—–-]|" +
            "\\bre-?read\\b|\\bmade (?:a|an) (?:mistake|error)\\b|" +
            "\\b(?:let me|let's|let us) (?:re-?calculate|reconsider|redo|start over)\\b",
        RegexOption.IGNORE_CASE
    )

    private val listBullet = Regex("^\\s*[*_•-]\\s+")

    /**
     * A bold closer: glued to the word before it, then the end or anything but a word, another
     * mark or what would make it a power ("2**10", "2**(3)", "2**-1").
     */
    private val labelClosers = listOf("**", "__", "*", "_").associateWith { mark ->
        Regex("(?<=\\S)" + Regex.escape(mark) + "(?=\$|[^\\w*_(+\\-−{]|\\((?![\\d.(+\\-−]))")
    }

    /** A bold closer glued to the word before it and to an opening bracket after it ("17**("). */
    private val bracketCloser = listOf("**", "__").associateWith { mark ->
        Regex("(?<=\\S)" + Regex.escape(mark) + "(?=\\()")
    }

    private val answerWrappers = Regex("\\\\boxed\\{([^{}]*)\\}")
    private val answerDelimiters = Regex("\\\\[()\\[\\]]|\\$")

    private val eulerOrExponent = Regex("\\de[−‐‑﹣－–—]\\d")

    private val alternatives = Regex("\\s+or\\s+", RegexOption.IGNORE_CASE)
    // Any minus normalizeNumbers reads may sign the exponent ("1.5e−3").
    private val exponentE = Regex("(?<=\\d)[eE](?=[+\\-−‐‑﹣－–—]?\\d)")

    private fun usableAnswer(working: List<String>, answer: String): String {
        val candidate = answerNumber(answer) ?: return ""
        return extractAnswer((working + candidate).joinToString("\n"))
    }

    // An equation's one solution ("x = 5"): the number is what goes into the calculator. Not
    // "e = 5", which isn't an unknown here.
    private val solvedVariable = Regex("^[a-df-zA-DF-Z]\\s*=\\s*(?=\\S)")

    /** The one number [answer] states, as written, or null (a fraction, two solutions, a unit…). */
    private fun answerNumber(answer: String): String? {
        val bare = answer.replace(answerWrappers, "$1").replace(answerDelimiters, "").trim()
        // The same value written two ways ("\frac{1}{4} or 0.25", "5/4 or 1.25"): the one option
        // that is a number on its own is the answer. Two such ("4 or 5") are a doubt, not an answer.
        // Italics before a sentence period ("*42*.") are left for Markdown like bold ("**42**."),
        // but the number inside is still the answer.
        // A percentage ("20%", "20\\%") is offered as its number (#133, point 5): for "by what
        // percent" that's what goes into the calculator. It must still agree with the working,
        // which reads "= 20%" as 20. Next to its own value ("50% or 0.5") the value is offered;
        // next to another number ("20% or 0.5") it's a doubt.
        val options = bare.split(alternatives).map { withoutItalics(it.trim().removeSuffix(".").trim()) }
            // Only a lone solution: "x = 1/2 or x = 3" are two, though just one is a plain number.
            .let { all -> all.singleOrNull()?.let { listOf(it.replace(solvedVariable, "")) } ?: all }
        val numbers = options.filter(::isWholeNumber)
        val percentages = options.filter(percentAnswer::matches).map { it.replace(percentAnswer, "$1") }
            .filter(::isWholeNumber)
        return when {
            numbers.isEmpty() -> percentages.singleOrNull()
            percentages.all { isPercentageOf(it, numbers.first()) } -> numbers.singleOrNull()
            else -> null
        }
    }

    /**
     * [solved] checked by the calculator, when the problem is plain arithmetic: the model reads
     * "96 - 48" correctly but can still slip in the working and answer 4. [calculate] is the
     * calculator (null = not plain arithmetic). [typed]: the user's own text, which then decides
     * what the problem is; blank for a picture, where it's what the model read.
     *
     * The same number is offered even if the working seemed to disagree with it; a different one is
     * replaced by the calculator's ([SolvedSteps.calculated]). Anything else (a word problem, an
     * equation, a fraction or percentage as the answer) stays as it was.
     */
    fun checkedByCalculator(solved: SolvedSteps, typed: String, calculate: (String) -> String?): SolvedSteps {
        val number = answerNumber(solved.answer)?.takeIf { '%' !in solved.answer }?.let(::extractAnswer)
            ?.takeIf { it.isNotEmpty() } ?: return solved
        val expression = plainArithmetic(typed.ifBlank { solved.problem }) ?: return solved
        val result = calculate(expression) ?: return solved
        val (ours, models) = (result.toBigDecimalOrNull() ?: return solved) to
            (number.toBigDecimalOrNull() ?: return solved)
        return when {
            sameValue(result, number) -> solved.copy(usableAnswer = number)
            // Rounded by the model ("3.3" for 10 ÷ 3): not a slip, so it's left alone.
            models.signum() != 0 && ours.round(java.math.MathContext(models.precision(), java.math.RoundingMode.HALF_UP))
                .compareTo(models) == 0 -> solved
            else -> solved.copy(usableAnswer = result, calculated = result)
        }
    }

    // What the model writes before the sum ("Solve the subtraction problem 96 - 48."). Only these
    // words: "Double 3 + 4" isn't 3 + 4.
    private val arithmeticLeadIn = Regex(
        "^(?:(?:solve|calculate|evaluate|compute|find|simplify|perform|work|out|what|is|the|following|handwritten|" +
            "math|mathematical|arithmetic|addition|subtraction|multiplication|division|problem|expression|" +
            "sum|result|value|answer|of|to)\\b[\\s:]*)+", RegexOption.IGNORE_CASE
    )
    private val latexRoot = Regex("\\\\sqrt\\{([^{}]*)\\}")
    private val latexQuotient = Regex("\\\\[dt]?frac\\{([^{}]*)\\}\\{([^{}]*)\\}")
    private val latexPower = Regex("\\^\\{([^{}]*)\\}")
    private val latexTimes = Regex("\\\\times|\\\\cdot|·|(?<=[\\d)!])\\s*[xX]\\s*(?=[\\d(√])")
    private val questionTail = Regex("[\\s=?.]+$")
    // Read differently by different people, or by the calculator: "1 1/4" (a mixed number),
    // "6÷2(3)", "-3^2", "2^3^2", and a power written "2**3".
    private val ambiguousArithmetic = Regex(
        "\\d\\s+[\\d.]|[\\d)!π]\\s*[(√π]|[)!π]\\s*\\d|(?:^|[+\\-*/×÷(])\\s*-\\s*[\\d.]+\\s*\\^|\\^\\s*[\\d.]+\\s*\\^|\\*\\*|%"
    )

    /** The sum in [problem], written for the calculator, or null if it's not clearly just that. */
    internal fun plainArithmetic(problem: String): String? {
        val text = problem.replace(answerDelimiters, "").trim().replace(arithmeticLeadIn, "")
            .replace(minusVariants, "-").replace(dashAsPunctuation, "-")
            .replace(latexRoot, "√($1)").replace(latexQuotient, "(($1)÷($2))").replace(latexPower, "^($1)")
            .replace(latexTimes, "×").replace("\\div", "÷")
            .replace(thousandsSeparator, "")
            .replace(questionTail, "").trim()
        return text.takeUnless { it.isEmpty() || ambiguousArithmetic.containsMatchIn(it) }
    }

    // A whole answer that is a number and a percent sign, also LaTeX's "\\%" or with a space.
    private val percentAnswer = Regex("^(-?(?:\\d[\\d,]*\\.?\\d*|\\.\\d+))\\s*\\\\?%$")

    /** [percentage]% is [number], written as its value (50% and 0.5) or as its number (50% and 50). */
    private fun isPercentageOf(percentage: String, number: String): Boolean {
        val p = extractAnswer(percentage).toBigDecimalOrNull() ?: return false
        val n = extractAnswer(number).toBigDecimalOrNull() ?: return false
        return p.compareTo(n) == 0 || p.movePointLeft(2).compareTo(n) == 0
    }

    /** [text] without single "*" or "_" around all of it ("*42*" → "42"; "**42**" and "*2*3*" stay). */
    private fun withoutItalics(text: String): String {
        for (mark in listOf("*", "_")) {
            val inner = text.removeSurrounding(mark)
            if (inner.length < text.length && inner.isNotBlank() && mark !in inner) return inner.trim()
        }
        return text
    }

    /**
     * The whole text is one number ("0.25", "-7", "1.5E+3"), not a number inside something else:
     * "1 1/4" would otherwise read as 1, "60 km/h" as 60.
     */
    private fun isWholeNumber(text: String): Boolean =
        // Compared with the text as extractAnswer reads it, so "−5", "1,234,567" and "0,5" count.
        // Bold around the number is fine, but "**" inside it is a power: "2**10" isn't 210. A
        // single comma group ("1,500") is read as English, like the camera path does: the model
        // answers in English, and the button shows the value ("Use 1500") before it's inserted.
        // A point before a comma ("1.234,5") is the European style, which extractAnswer doesn't
        // read, so it isn't offered.
        isPlainNumber(text) && "**" !in text.removeSurrounding("**") &&
            extractAnswer(text) == normalizeNumbers(text)

    /**
     * No variable, '=' or unit: "x = 5", "5/4" passes here but extractAnswer then rejects the
     * fraction; "60 km/h" and "\frac{1}{2}" don't. An 'e'/'E' is allowed only as exponent notation.
     */
    private fun isPlainNumber(text: String): Boolean =
        '=' !in text && text.replace(exponentE, "").none { it.isLetter() }

    // Sampler params for the LiteRT-LM conversation (match AI Edge Gallery defaults).
    const val TOP_K = 64
    const val TOP_P = 0.95f
    const val TEMPERATURE = 1.0f

    private val numberPattern = Regex("-?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")
    // English thousands separators ("1,234" -> "1234"): a comma between a digit and exactly
    // three digits that aren't themselves followed by another digit. Not after a decimal point:
    // "1.234,567" is European (1234.567), and kept as two numbers it isn't offered at all.
    private val thousandsSeparator = Regex("(?<=\\d)(?<!\\.\\d{1,30}),(?=\\d{3}(?:\\D|\$))")
    // A comma right after a lone 0 ("0,125", "-0,5") can only be a decimal comma: no number
    // written with thousands separators starts with a 0 group. Read it as a decimal point
    // before thousands separators are stripped, which would otherwise turn 0,125 into 125.
    private val decimalCommaAfterZero = Regex("(?<![\\d.,])0,(?=\\d)")

    // Characters that are always a minus sign: U+2212 minus, hyphens, small/fullwidth hyphen-minus.
    private val minusVariants = Regex("[−‐‑﹣－]")
    // En/em dashes are prose punctuation ("42 — computed above") unless glued to a number ("–7").
    private val dashAsSign = Regex("[–—](?=\\.?\\d)")
    private val dashAsPunctuation = Regex("[–—]")
    // Wrappers around an otherwise plain number: **42**, \boxed{42}, $42$, \(42\), \[42\].
    private val boxed = Regex("\\\\boxed\\{([^{}]*)\\}")
    private val latexDelimiters = Regex("\\\\[()\\[\\]]|\\*\\*|\\$")
    // "a × 10^b" (also \times, \cdot, ·, *, x, and 10^{b}) → "aEb", within one line: a working
    // line ending in "× 10^8" mustn't join the answer line below it.
    private val timesTenPower =
        Regex("(-?(?:\\d+\\.?\\d*|\\.\\d+))[ \\t]*(?:×|\\\\times|\\\\cdot|·|\\*|x)[ \\t]*10\\^\\{?[ \\t]*([+-]?\\d+)[ \\t]*\\}?")
    // A number touching one of these is an operand of unfinished math or LaTeX (1/2, 2^10,
    // 12+5, 50%, √2, 2π, 5!, \frac{1}{2}), not a complete answer.
    private const val OPERAND_NEIGHBORS = "+-*/^×÷·%√π!{}\\_"

    /**
     * Extract the final numerical answer from the LLM response, or "" if there isn't exactly one
     * complete number to use. The model is prompted to end with a number-only line, but rather
     * than grab whatever digits are nearby, this only accepts a number that stands on its own:
     * a fragment of `1/2`, `2^10`, `12 + 5` or `\frac{1}{2}` is rejected instead of silently
     * becoming a different value. Rejection surfaces the raw response to the user, which is
     * safer than a wrong "Use answer".
     *
     * Supported: plain and E-notation numbers, Unicode minus signs, `a × 10^b`, English thousands
     * separators, a decimal comma after a lone 0 (`0,125`), markdown/LaTeX wrappers, a trailing sentence period, a `= 42` tail and asides
     * like `17 (that is 12 + 5)`.
     *
     * The answer must also agree with the result the model already wrote in its working (see
     * [agreesWithWorking]): a final line of `25` after `1 ÷ 4 = 0.25` is rejected.
     */
    fun extractAnswer(raw: String): String {
        if (mayBeEulersE(raw)) return ""
        val normalized = normalizeNumbers(raw)

        // The answer line is the last line with a digit, so a trailing sign-off ("Hope this
        // helps!") is skipped. Earlier lines (the working) are never mined for a fallback.
        val lines = normalized.lines()
        val answerIndex = lines.indexOfLast { line -> line.any { it.isDigit() } }
        if (answerIndex < 0) return ""
        val answerLine = lines[answerIndex].trim()

        // With an '=', the answer is what follows the last one ("2 + 3 = 5", "x = 17 (12 + 5)").
        val candidateText = withoutItalicCloser(answerLine, answerLine.substringAfterLast('='))

        val standalone = numberPattern.findAll(candidateText)
            .filter { isStandalone(candidateText, it.range, lineHasEquals = '=' in answerLine) }
            .toList()
        // Exactly one complete number, or nothing: "4 or 5" and "1,5" are ambiguous.
        val match = standalone.singleOrNull() ?: return ""
        // "5." is the end of a sentence, not part of the number.
        val answer = match.value.removeSuffix(".")
        // An answer line with its own '=' ("12 + 21 = 33") states the result itself; a bare
        // final line is checked against the working above it.
        if ('=' in answerLine) return answer
        return if (agreesWithWorking(lines.subList(0, answerIndex), answer)) answer else ""
    }

    // Italics opened at the start of a line: a "*" glued to a letter or digit. A line can't start
    // with a multiplication, and "* 2x" is a list bullet.
    private val italicOpener = Regex("^\\*[^\\s*]")
    // The one "*" after the "=" that can close it: glued to what's before it, then a space, the end
    // or punctuation ("1/4* (0.25)", "1/4*.").
    private val italicCloserAfterEquals = Regex("(?<=\\S)\\*(?=\$|[\\s.,;:!?)])")

    /**
     * [candidate], the part of [answerLine] after its last '=', without the "*" that closes
     * italics opened before the '=' (#157): "*x = 1/4* (0.25)" reads like "x = 1/4 (0.25)".
     * Only when the opener is the line's first character and the only "*" before the '=', and
     * the closer the only "*" after it: "*x* = 3* (4)", "2 *x = 3* (4)" and "*x = 2*3* (4)"
     * keep their marks and stay unread, as a multiplication may be among them.
     */
    private fun withoutItalicCloser(answerLine: String, candidate: String): String {
        if ('=' !in answerLine || !italicOpener.containsMatchIn(answerLine)) return candidate
        if (answerLine.substringBeforeLast('=').count { it == '*' } != 1) return candidate
        if (candidate.count { it == '*' } != 1) return candidate
        val closer = italicCloserAfterEquals.find(candidate) ?: return candidate
        return candidate.replaceRange(closer.range, " ")
    }

    /**
     * The answer line of [raw] (its last line with a digit) has a lowercase e before a Unicode
     * minus or dash ("2e−1"): Euler's e (2e − 1 ≈ 4.44) as much as an exponent (0.2), so Use
     * mustn't guess. "2e-1" and "2E−1" are exponents.
     */
    fun mayBeEulersE(raw: String): Boolean {
        val answerLine = raw.lines().lastOrNull { line -> line.any { it.isDigit() } }.orEmpty()
        return eulerOrExponent.containsMatchIn(answerLine)
    }

    /** Minus signs, wrappers, `a × 10^b` and separators rewritten the way [extractAnswer] reads numbers. */
    private fun normalizeNumbers(raw: String): String = raw
        // A "**" between two operands is a power ("2**10"), not bold to strip: 2^10 then isn't
        // a standalone number, instead of becoming 210.
        .let(::powersToCarets)
        .replace(minusVariants, "-")
        .replace(dashAsSign, "-")
        // After the minus signs, so "1.5e−3" is caught too: the calculator reads only a capital E
        // as an exponent.
        .replace(exponentE, "E")
        .replace(dashAsPunctuation, " ")
        .replace(boxed, "$1")
        .replace(latexDelimiters, "")
        .replace(timesTenPower, "$1E$2")
        .replace(decimalCommaAfterZero, "0.")
        .replace(thousandsSeparator, "")

    /**
     * True unless the working before a bare answer line contradicts [answer]. The model's own
     * result is what follows the last '=' in the working ("1 ÷ 4 = 1/4 or 0.25" gives 0.25;
     * fraction pieces are skipped as above), plus any number stated after that line ("then add
     * 12 to get 33"). If there is such a result and none of them equals [answer], the final line
     * is a slip — measured on a Note 9: the working said `= 0.25`, the final line `25` — and
     * offering it would put a wrong number into "Use answer".
     *
     * Working without such a result (no '=', or only fractions/percentages after it) can't be
     * checked, so it's accepted as before.
     */
    private fun agreesWithWorking(working: List<String>, answer: String): Boolean {
        // A step's number ("4. The price increased by 20%.") is a list marker, not a result:
        // counted, it would let a wrong final answer of 4 "agree".
        val steps = working.map { it.replace(stepNumber, "") }
        val resultIndex = steps.indexOfLast { line ->
            '=' in line && line.substringAfterLast('=').any { it.isDigit() }
        }
        if (resultIndex < 0) return true
        val rhs = steps[resultIndex].substringAfterLast('=')
        // A result that is a percentage ("= 20%", LaTeX "= 20\%") stands for its number (20, for
        // a "by what percent" question) and for its value (0.2, for "1/5 as a decimal").
        val percent = percentResult.matchEntire(rhs.trim())?.groupValues?.get(1)
        val percentValues = percent?.toBigDecimalOrNull()
            ?.let { listOf(percent, it.movePointLeft(2).toPlainString()) }.orEmpty()
        // A result that is one fraction ("= 1/5", "= \frac{1}{5}") is its value: without this,
        // working that ends in a fraction can't be checked, and any answer would pass.
        val fraction = fractionValue(rhs.trim())
        val results = percentValues + listOfNotNull(fraction) + standaloneNumbers(rhs, lineHasEquals = true) +
            steps.drop(resultIndex + 1).flatMap { standaloneNumbers(it, lineHasEquals = '=' in it) }
        if (results.isEmpty()) return true
        return results.any { sameValue(it, answer) }
    }

    // A numbered step's marker: "4. ", "4) ", optionally after a bullet or bold ("**4.** ").
    private val stepNumber = Regex("^\\s*(?:[-•]\\s+)?[*_]*\\d+[.)][*_]*\\s+")
    // A whole right-hand side that is one percentage, with an optional sentence period.
    private val percentResult = Regex("(-?(?:\\d+\\.?\\d*|\\.\\d+))\\s*\\\\?%\\.?")

    private val plainFraction = Regex("(-?\\d+(?:\\.\\d+)?)\\s*/\\s*(\\d+(?:\\.\\d+)?)\\.?")
    private val latexFraction = Regex("(-?)\\\\[dt]?frac\\{(-?\\d+(?:\\.\\d+)?)\\}\\{(\\d+(?:\\.\\d+)?)\\}\\.?")

    /** The value of [text] if it's one fraction ("1/5", "\frac{1}{5}"), to 34 digits; else null. */
    private fun fractionValue(text: String): String? {
        val (numerator, denominator) = plainFraction.matchEntire(text)?.destructured
            ?.let { (a, b) -> a to b }
            ?: latexFraction.matchEntire(text)?.destructured?.let { (sign, a, b) -> "$sign$a" to b }
            ?: return null
        val n = numerator.removePrefix("--").toBigDecimalOrNull() ?: return null
        val d = denominator.toBigDecimalOrNull()?.takeIf { it.signum() != 0 } ?: return null
        return n.divide(d, java.math.MathContext.DECIMAL128).toPlainString()
    }

    private fun standaloneNumbers(text: String, lineHasEquals: Boolean): List<String> =
        numberPattern.findAll(text)
            .filter { isStandalone(text, it.range, lineHasEquals) }
            .map { it.value.removeSuffix(".") }
            .toList()

    /**
     * Numerically equal ("0.25" = ".25", "14" = "14.0"), or one is the other rounded or cut off to
     * its own number of decimals ("0.3333" for 0.333333…, "0.6667" or "0.6666" for 0.666666…).
     * The shorter one needs at least two decimals for that, so "0" doesn't count as 0.25 rounded.
     */
    private fun sameValue(a: String, b: String): Boolean {
        val x = a.toBigDecimalOrNull() ?: return false
        val y = b.toBigDecimalOrNull() ?: return false
        if (x.compareTo(y) == 0) return true
        val (short, long) = if (x.scale() <= y.scale()) x to y else y to x
        if (short.scale() < 2) return false
        return long.setScale(short.scale(), java.math.RoundingMode.HALF_UP).compareTo(short) == 0 ||
            long.setScale(short.scale(), java.math.RoundingMode.DOWN).compareTo(short) == 0
    }

    /** True if the number at [range] isn't an operand of an operator or LaTeX group. */
    private fun isStandalone(text: String, range: IntRange, lineHasEquals: Boolean): Boolean {
        val before = text.substring(0, range.first).trimEnd().lastOrNull()
        val after = text.substring(range.last + 1).trimStart().firstOrNull()
        if (before != null && before in OPERAND_NEIGHBORS) return false
        if (after != null && after in OPERAND_NEIGHBORS &&
            !isSentenceExclamation(text, range, lineHasEquals)
        ) return false
        // A leading '-' glued to a previous digit is a binary minus ("10-3"); the pattern
        // includes it in this match, so look one character further back.
        if (text[range.first] == '-' && before != null && (before.isDigit() || before == ')')) return false
        // The argument of a function call ("sqrt(2)", "ln(5)"): '(' glued to a name; or a bracketed
        // operand ("2^(3)", "5 × (3)").
        if (before == '(') {
            val paren = text.lastIndexOf('(', range.first)
            if (paren > 0 && text[paren - 1].isLetter()) return false
            // Only after a binary operator: "\\frac{1}{4} (0.25)" and "50% (0.5)" are asides, and
            // so is "*1/4* (0.25)", where the "*" closes italics (glued to the text before it).
            val head = text.substring(0, paren.coerceAtLeast(0))
            val beforeParen = head.trimEnd().lastOrNull()
            // An opener earlier on the line too: "2* (3)" multiplies.
            val lineHead = head.substringAfterLast('\n')
            val italicCloser = beforeParen == '*' && head.length > head.trimEnd().length &&
                head.trimEnd().dropLast(1).lastOrNull()?.isWhitespace() == false &&
                lineHead.replace("**", "").count { it == '*' } % 2 == 0
            if (beforeParen != null && beforeParen in "+-*/^×÷·" && !italicCloser) return false
        }
        // Digits glued to letters are identifiers or units without a space, not answers ("x2").
        if (before != null && before.isLetter() && range.first > 0 && !text[range.first - 1].isWhitespace()) return false
        return true
    }

    /**
     * "The answer is 42!": a '!' that ends a sentence of prose is punctuation, not a factorial.
     * Only when the '!' is glued to the number and followed by the end of the line or a new
     * word, the line has no '=', and words come before the number. Math such as "= 5!", a bare
     * "5!", "3!!" or "4! + 1" stays a factorial, so it's rejected rather than read as 5, 3 or 4.
     */
    private fun isSentenceExclamation(text: String, range: IntRange, lineHasEquals: Boolean): Boolean {
        if (lineHasEquals) return false
        val bang = range.last + 1
        if (bang >= text.length || text[bang] != '!') return false
        val next = text.getOrNull(bang + 1)
        if (next != null && !next.isWhitespace()) return false // "5!3", "3!!"
        val rest = text.substring(bang + 1).trimStart()
        if (rest.isNotEmpty() && !rest.first().isLetter()) return false // "4! + 1"
        return text.substring(0, range.first).any { it.isLetter() } // prose before the number
    }
}
