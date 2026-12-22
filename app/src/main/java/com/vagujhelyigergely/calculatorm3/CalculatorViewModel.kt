package com.vagujhelyigergely.calculatorm3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

data class HistoryEntry(
    val expression: String,
    val result: String,
    val timestamp: Long = System.currentTimeMillis()
)

class CalculatorViewModel(
    private val dataStore: DataStore<Preferences>? = null,
    private val savedState: SavedStateHandle = SavedStateHandle(),
    /**
     * Scope for history writes. It must outlive this ViewModel: a write launched in
     * viewModelScope is dropped if the user leaves right after "=", because clearing the
     * ViewModel cancels it before DataStore runs it.
     */
    private val persistScope: CoroutineScope = MainScope()
) : ViewModel() {

    var expression by mutableStateOf(savedState.get<String>("expression") ?: "")
        private set
    var cursorPosition by mutableIntStateOf(savedState.get<Int>("cursorPosition") ?: 0)
        private set
    var result by mutableStateOf(savedState.get<String>("result") ?: "")
        private set
    var history by mutableStateOf(savedState.get<String>("history") ?: "")
        private set
    var maxDisplayLength = 24

    /** The scientific row's second row (e, ln, log, sin, cos, tan) is open. Kept across launches. */
    var moreFunctions by mutableStateOf(savedState.get<Boolean>(KEY_MORE_FUNCTIONS) ?: false)
        private set

    /** sin, cos and tan take degrees (the default) or radians. Kept across launches. */
    var degrees by mutableStateOf(savedState.get<Boolean>(KEY_DEGREES) ?: true)
        private set

    fun toggleMoreFunctions() {
        moreFunctions = !moreFunctions
        savedState[KEY_MORE_FUNCTIONS] = moreFunctions
        saveSetting(MORE_FUNCTIONS_PREF, moreFunctions)
    }

    fun toggleDegrees() {
        degrees = !degrees
        savedState[KEY_DEGREES] = degrees
        saveSetting(DEGREES_PREF, degrees)
        // The same expression means something else now.
        updatePreview()
    }

    private fun saveSetting(key: Preferences.Key<Boolean>, value: Boolean) {
        val store = dataStore ?: return
        persistScope.launch {
            try {
                store.edit { it[key] = value }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Best effort, like the history: the setting just won't survive a restart.
            }
        }
    }

    /**
     * True while [expression] holds the answer of a just-completed "=". The next number-like
     * key (digit, ".", π, "(") then starts a new entry instead of appending to the answer;
     * operators and unary functions continue from it. Cleared by any other input, explicit
     * cursor placement, AC, scan input and history recall.
     */
    private var justEvaluated = savedState.get<Boolean>(KEY_JUST_EVALUATED) ?: false

    /**
     * Typing into a root that √ just started ("9 + √(…)"): an operator at its end steps out of it.
     * Off once the cursor is moved by hand, so editing inside an existing root stays inside.
     */
    private var typingInRoot = false

    /**
     * Length of an answer placed into [expression] by "=" or history recall. Typing gets its
     * normal [MAX_EXPRESSION_LENGTH] budget on top of it, so a long answer (10^200 is 201
     * digits) can still be continued with an operator. Reset when a new entry starts.
     */
    private var answerAllowance = savedState.get<Int>(KEY_ANSWER_ALLOWANCE) ?: 0

    private val _historyList = mutableStateListOf<HistoryEntry>()
    val historyList: List<HistoryEntry> get() = _historyList

    /**
     * False until the saved history has been read from disk (or [clearHistory] made it moot).
     * The load is asynchronous, so until then the list may lack the saved entries, and every
     * write merges with what is on disk instead of overwriting it.
     */
    @Volatile private var historyLoaded = false

    /** The disk load started in init; cancelled by [clearHistory] so it can't bring entries back. */
    private var restoreJob: Job? = null

    init {
        // The panel and angle unit from disk, unless saved state (process death) already has them.
        if (dataStore != null && savedState.get<Boolean>(KEY_DEGREES) == null) {
            viewModelScope.launch {
                try {
                    val prefs = dataStore.data.first()
                    prefs[MORE_FUNCTIONS_PREF]?.let { moreFunctions = it }
                    prefs[DEGREES_PREF]?.let { if (it != degrees) { degrees = it; updatePreview() } }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
        }
        // Restore history list: prefer saved state (process death), fall back to disk
        if (restoreHistoryFromSavedState() || dataStore == null) {
            historyLoaded = true
        } else {
            restoreJob = viewModelScope.launch { restoreHistoryFromDisk(dataStore) }
        }
    }

    private fun restoreHistoryFromSavedState(): Boolean {
        val expressions = savedState.get<List<String>>("historyExpressions") ?: return false
        val results = savedState.get<List<String>>("historyResults") ?: return false
        val timestamps = savedState.get<List<Long>>("historyTimestamps") ?: return false
        expressions.indices.forEach { i ->
            _historyList.add(HistoryEntry(expressions[i], results[i], timestamps[i]))
        }
        return expressions.isNotEmpty()
    }

    private suspend fun restoreHistoryFromDisk(store: DataStore<Preferences>) {
        val saved = try {
            parseHistory(store.data.first()[HISTORY_JSON_KEY])
        } catch (e: Exception) {
            // Cancellation must still stop the load (clearHistory cancels it).
            if (e is CancellationException) throw e
            // Any other failure (unreadable file, a failed SharedPreferences migration, …) means
            // an empty history, not a crash: before DataStore, a failed load did the same.
            emptyList()
        }
        val merged = mergeHistory(_historyList.toList(), saved)
        _historyList.clear()
        _historyList.addAll(merged)
        historyLoaded = true
        saveState()
    }

    /**
     * Entries evaluated during the load are newer than the saved ones, so they go on top. The
     * saved list may already contain them (a write can land before the read), hence the filter.
     */
    private fun mergeHistory(newer: List<HistoryEntry>, saved: List<HistoryEntry>): List<HistoryEntry> =
        (newer + saved.filterNot { it in newer }).take(MAX_HISTORY_SIZE)

    private fun parseHistory(json: String?): List<HistoryEntry> {
        json ?: return emptyList()
        val entries = mutableListOf<HistoryEntry>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                entries.add(HistoryEntry(
                    expression = obj.getString("expr"),
                    result = obj.getString("result"),
                    timestamp = obj.getLong("ts")
                ))
            }
        } catch (_: Exception) {
            // Corrupted JSON: keep the entries read before the bad one
        }
        return entries
    }

    private fun historyToJson(entries: List<HistoryEntry>): String {
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(JSONObject().apply {
                put("expr", entry.expression)
                put("result", entry.result)
                put("ts", entry.timestamp)
            })
        }
        return arr.toString()
    }

    private fun saveState() {
        savedState["expression"] = expression
        savedState["cursorPosition"] = cursorPosition
        savedState["result"] = result
        savedState["history"] = history
        savedState[KEY_JUST_EVALUATED] = justEvaluated
        savedState[KEY_ANSWER_ALLOWANCE] = answerAllowance
        savedState["historyExpressions"] = _historyList.map { it.expression }
        savedState["historyResults"] = _historyList.map { it.result }
        savedState["historyTimestamps"] = _historyList.map { it.timestamp }
    }

    private fun saveHistoryToDisk() {
        val store = dataStore ?: return
        persistScope.launch {
            try {
                // Serialise the list as it is when the write runs, not when it was queued, so
                // whichever write lands last always holds the latest history.
                store.edit { prefs ->
                    val current = _historyList.toList()
                    val entries = if (historyLoaded) current
                        else mergeHistory(current, parseHistory(prefs[HISTORY_JSON_KEY]))
                    prefs[HISTORY_JSON_KEY] = historyToJson(entries)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Best-effort persist: an uncaught failure here would crash the app from MainScope.
            }
        }
    }

    companion object {
        private val HISTORY_JSON_KEY = stringPreferencesKey("history_json")
        private const val MAX_HISTORY_SIZE = 100
        private const val MAX_EXPRESSION_LENGTH = 200
        private const val MAX_PAREN_DEPTH = 20
        /**
         * Characters around a number (see [operandAround]): operators, brackets, √, !, and π, e
         * and %, which multiply by what follows ("1.5π2.5" is two numbers).
         */
        private val OPERAND_BOUNDARIES = setOf('+', '-', '×', '÷', '−', '^', '(', ')', '√', '!', 'π', 'e', '%')

        /** [c] ends a number: one of [OPERAND_BOUNDARIES], or a function name's letter ("sin"). */
        private fun isOperandBoundary(c: Char) = c in OPERAND_BOUNDARIES || (c.isLetter() && c != 'E')

        /** Characters that end a number: a decimal point can't follow them. */
        private val NUMBER_ENDING_CHARS = setOf('π', 'e', '%', '!', ')')

        /** Largest |x| for x!: whole numbers by multiplying (see [factorial]), fractions via the Gamma function. */
        private const val MAX_FACTORIAL = 99

        /** Digits shown for a result that used a factorial of a fraction. */
        private val APPROXIMATE_PRECISION = MathContext(15, RoundingMode.HALF_UP)

        private const val LANCZOS_G = 7.0
        private val LANCZOS = doubleArrayOf(
            0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313,
            -176.61502916214059, 12.507343278686905, -0.13857109526572012,
            9.9843695780195716e-6, 1.5056327351493116e-7,
        )

        /** Working precision for ln and log: well beyond the 30 digits a result shows. */
        private val LN_MC = MathContext(50, RoundingMode.HALF_EVEN)

        /** e to 50 digits. */
        private val E = BigDecimal("2.7182818284590452353602874713526624977572470936999595749669676")

        /** exp(x) to [LN_MC], for the |x| ≤ about 3 that [lnNear] needs: Taylor series after halving x. */
        private fun expNear(x: BigDecimal): BigDecimal {
            var halvings = 0
            var r = x
            while (r.abs() > BigDecimal("0.01")) { r = r.divide(BigDecimal(2), LN_MC); halvings++ }
            var term = BigDecimal.ONE
            var sum = BigDecimal.ONE
            var n = 1
            val epsilon = BigDecimal.ONE.movePointLeft(LN_MC.precision + 2)
            while (term.abs() > epsilon) {
                term = term.multiply(r, LN_MC).divide(BigDecimal(n), LN_MC)
                sum = sum.add(term, LN_MC)
                n++
            }
            repeat(halvings) { sum = sum.multiply(sum, LN_MC) }
            return sum
        }

        /**
         * ln m for a moderate m (about 0.1 to 10): Halley's iteration y ← y + 2(m − eʸ)/(m + eʸ)
         * from the Double estimate, which triples the correct digits each step (16 → 50 in two).
         */
        private fun lnNear(m: BigDecimal): BigDecimal {
            if (m.compareTo(BigDecimal.ONE) == 0) return BigDecimal.ZERO
            var y = BigDecimal(Math.log(m.toDouble()))
            repeat(3) {
                val ey = expNear(y)
                y = y.add(BigDecimal(2).multiply(m.subtract(ey), LN_MC).divide(m.add(ey), LN_MC), LN_MC)
            }
            return y
        }

        private val LN10: BigDecimal = lnNear(BigDecimal.TEN)

        private val NINETY = BigDecimal(90)
        private val ONE_EIGHTY = BigDecimal(180)
        private val HALF_PI: BigDecimal = BigDecimal("3.14159265358979323846264338327950288").divide(BigDecimal(2))

        /** Beyond this, an angle has too few digits left after the reduction to mean anything. */
        private val MAX_TRIG_ARGUMENT = BigDecimal("1E+15")

        /** sin r by its Taylor series, for |r| ≤ π/4. */
        private fun sinSeries(r: BigDecimal): BigDecimal {
            val r2 = r.multiply(r, LN_MC)
            var term = r
            var sum = r
            var n = 1
            val epsilon = BigDecimal.ONE.movePointLeft(LN_MC.precision + 2)
            while (term.abs() > epsilon) {
                term = term.multiply(r2, LN_MC).divide(BigDecimal((2L * n) * (2L * n + 1)), LN_MC).negate()
                sum = sum.add(term, LN_MC)
                n++
            }
            return sum
        }

        /** cos r by its Taylor series, for |r| ≤ π/4. */
        private fun cosSeries(r: BigDecimal): BigDecimal {
            val r2 = r.multiply(r, LN_MC)
            var term = BigDecimal.ONE
            var sum = BigDecimal.ONE
            var n = 1
            val epsilon = BigDecimal.ONE.movePointLeft(LN_MC.precision + 2)
            while (term.abs() > epsilon) {
                term = term.multiply(r2, LN_MC).divide(BigDecimal((2L * n - 1) * (2L * n)), LN_MC).negate()
                sum = sum.add(term, LN_MC)
                n++
            }
            return sum
        }

        /** Functions written before a bracket; longest first, so "log" isn't read as "lo" + … */
        private val FUNCTION_NAMES = listOf("log", "sin", "cos", "tan", "ln", "√")

        /** Before the cursor, these leave nothing to take the root of: √ starts a new root. */
        private val ROOT_STARTERS = setOf('+', '−', '×', '÷', '^', '(', '-')
        private const val KEY_JUST_EVALUATED = "justEvaluated"
        private const val KEY_MORE_FUNCTIONS = "moreFunctions"
        private const val KEY_DEGREES = "degrees"
        private val MORE_FUNCTIONS_PREF = booleanPreferencesKey("more_functions")
        private val DEGREES_PREF = booleanPreferencesKey("angle_degrees")
        private const val KEY_ANSWER_ALLOWANCE = "answerAllowance"

        /**
         * Longest plain-decimal result the calculator will produce. Above this, "=" reports
         * the overflow (out of range) error instead of expanding a compact value like
         * 1E+998001 into a megabyte string. Comfortably above [MAX_EXACT_DIGITS], so every
         * exact sum stays representable.
         */
        private const val MAX_RESULT_PLAIN_LENGTH = 4200L

        /** [SVal.unknownBelow] of a number that has no unknown digits before the point. */
        private const val ALL_KNOWN = Long.MIN_VALUE
        private const val RANGE_LIMIT_MESSAGE = "Result out of range"

        /** History results longer than this are stored in exact scientific form (1E+999). */
        private const val MAX_HISTORY_RESULT_LENGTH = 400

        /** Integer exponents handled exactly by BigDecimal.pow (its documented limit). */
        private const val MAX_EXACT_POW_EXPONENT = 999_999_999

        /** An E after a number's digits with no exponent digits after it (and its sign, if any). */
        // The keypad's "−" counts as the sign too: "1E−2" is 0.01, as the tokenizer reads it. A
        // sign goes with the E only when nothing it could apply to follows ("1E+", "1E+×2");
        // before π, e, a bracket or a function it's an operator ("1E−π" is 1 − π, not 1π).
        private val exponentDigitRun = Regex("(?<=[\\d.])E[+\\-−]?(\\d+)")

        private val unfinishedExponent =
            Regex("(?<=[\\d.])E(?:[+\\-−](?=\$|[+\\-−×÷^)])|(?![+\\-−]?\\d))")

        /** Keys that still work inside a number in E notation (see [insideENotation]). */
        private val E_NOTATION_SAFE_LABELS = setOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "⌫", "=", "AC", "+/−")

        private val OPERATOR_LABELS = setOf("+", "−", "×", "÷")

        /** Keys that begin a new entry when pressed right after "=" (see [justEvaluated]). */
        private val NEW_ENTRY_LABELS = setOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "π", "e", "( )", "ln", "log", "sin", "cos", "tan")

        /**
         * Upper bound on the coefficient digits an exact addition/subtraction may need after
         * aligning the operands' scales (see [checkedExactAdd]). Keeps 10^100 + 1 − 10^100 exact;
         * beyond it (1 + 1E-2000000000) the sum is rounded instead of allocating the alignment.
         */
        private const val MAX_EXACT_DIGITS = 4096L

        // Locale-independent error codes used as the internal "result" sentinel
        // (detected via startsWith("Error")) and persisted across config changes.
        // They are mapped to localized, human-readable text only at the display
        // layer (CalculatorScreen) so calculator errors honor the device language.
        const val ERROR_DIVISION_BY_ZERO = "Error: divisionByZero"
        const val ERROR_INVALID_OPERATION = "Error: invalidOperation"
        const val ERROR_OVERFLOW = "Error: overflow"

        /** Operators and functions that make typed text a calculation ([evaluateStandalone]). */
        private const val INSTANT_OPERATORS = "+-*/×÷−^√!%"
    }

    fun moveCursorTo(position: Int) {
        cursorPosition = outsideFunctionNames(expression, position.coerceIn(0, expression.length))
        // Tapping the display is an explicit choice to edit the answer in place.
        justEvaluated = false
        typingInRoot = false
        // Save immediately so a process restore doesn't put the cursor back where it was.
        saveState()
    }

    /** [position], moved to the start of a function name ("ln", "log") it would split. */
    private fun outsideFunctionNames(expr: String, position: Int): Int {
        for (name in FUNCTION_NAMES) {
            if (name.length < 2) continue
            var start = expr.indexOf(name)
            while (start >= 0) {
                if (position > start && position < start + name.length) return start
                start = expr.indexOf(name, start + 1)
            }
        }
        return position
    }

    /** The function name ("√", "ln", "log") right before index [open] of a "(", or null. */
    private fun functionBefore(expr: String, open: Int): String? =
        FUNCTION_NAMES.firstOrNull { expr.startsWith(it, open - it.length) && open >= it.length }

    /** True if an expression of [newLength] characters stays within the typing budget. */
    private fun fitsLengthLimit(newLength: Int) = newLength <= MAX_EXPRESSION_LENGTH + answerAllowance

    private fun maxParenDepth(expr: String): Int {
        var depth = 0
        var max = 0
        for (c in expr) {
            if (c == '(') max = maxOf(max, ++depth) else if (c == ')') depth--
        }
        return max
    }

    private fun insertAtCursor(text: String) {
        if (!fitsLengthLimit(expression.length + text.length)) return
        expression = expression.substring(0, cursorPosition) + text + expression.substring(cursorPosition)
        cursorPosition += text.length
    }

    /**
     * After a deletion, a point may be glued to π, e, a bracket or a function, which can't be
     * evaluated. Keep the value instead: "2.π" (from "2.5π") drops the point, as 2. is 2, and
     * "π.5" (from "π5.5") becomes "π0.5". False when the deletion can't be kept: a point with no
     * digit before it would go with its number (".5π" → ".π" isn't π), it merged two
     * numbers into one that can't be read (unless one already couldn't: [unreadableBefore], as in a
     * scanned "1.2.3"), or the "0" doesn't fit the length limit.
     */
    private fun unglueDecimalPoint(unreadableBefore: Boolean): Boolean {
        if (isUnreadableNumber(operandAround(cursorPosition)) && !unreadableBefore) return false
        val before = expression.getOrNull(cursorPosition - 1)
        val after = expression.getOrNull(cursorPosition)
        if (before == '.' && (after == 'π' || after == 'e' || after == '(' ||
                FUNCTION_NAMES.any { expression.startsWith(it, cursorPosition) })
        ) {
            if (expression.getOrNull(cursorPosition - 2)?.isDigit() != true) return false
            expression = expression.removeRange(cursorPosition - 1, cursorPosition)
            cursorPosition--
        } else if (after == '.' && before != null && before in NUMBER_ENDING_CHARS) {
            if (!fitsLengthLimit(expression.length + 1)) return false
            expression = expression.substring(0, cursorPosition) + "0" + expression.substring(cursorPosition)
        }
        return true
    }

    /**
     * Two points ("2.5.5"), a point after the E of E notation ("1E+5000.5"), or an E with no
     * digit before it ("E+5000", which the tokenizer would skip and read as 5000; ".E+5000"). An E still
     * waiting for its exponent ("1E+", while deleting) is fine.
     */
    private fun isUnreadableNumber(operand: String): Boolean {
        val e = operand.indexOf('E')
        return operand.count { it == '.' } > 1 ||
            (e >= 0 && (operand.indexOf('.', e) >= 0 || !hasMantissaBefore(operand, e)))
    }

    /**
     * True with the cursor inside a number in E notation ("1.5|E3", "1.5E|3"), where only digits
     * can go: π, a function or an operator there would split the number or change what the E
     * applies to ("1.5πE3" is 1.5 × π × 1000).
     */
    private fun insideENotation(): Boolean {
        val before = expression.getOrNull(cursorPosition - 1) ?: return false
        // Right after an E or its sign ("1E|", "1E+|"), only the exponent's digits can follow.
        if (before == 'E' && hasMantissaBefore(expression, cursorPosition - 1)) return true
        if (isExponentSign(cursorPosition - 1)) return true
        val after = expression.getOrNull(cursorPosition) ?: return false
        // The exponent's own sign ("1E|+5000", "1E+|5000") is part of the number; any other
        // operator, bracket or constant beside the cursor means it's outside the number.
        if (isOperandBoundary(before) && !isExponentSign(cursorPosition - 1)) return false
        if (isOperandBoundary(after) && !isExponentSign(cursorPosition)) return false
        return operandAround(cursorPosition).contains('E')
    }

    /** How many digits all exponents in [expr] have together ("1E+50×2E3" has 3). */
    private fun exponentDigits(expr: String): Int =
        exponentDigitRun.findAll(expr).sumOf { it.groupValues[1].length }

    /**
     * After a deletion, an E or an exponent's sign now meets a sign that was an operator
     * ("1.5E3+2" → "1.5E+2" is 150, not 1502; "1E+5−2" → "1E+−2"): the deletion is refused.
     */
    private fun joinsExponentToASign(): Boolean {
        if (expression.getOrNull(cursorPosition) !in setOf('+', '-', '−')) return false
        val before = expression.getOrNull(cursorPosition - 1)
        return (before == 'E' && hasMantissaBefore(expression, cursorPosition - 1)) ||
            isExponentSign(cursorPosition - 1)
    }

    /** The "+" or "-" at [i] is the sign of an exponent: "1E+5000". */
    private fun isExponentSign(i: Int): Boolean = isExponentSign(expression, i)

    /**
     * The "+", "-" or "−" at [i] of [expr] follows the E of a number: "1E+5000", "1.E+5000", and
     * "1E−2" (left by deleting, read as 0.01 like "1E-2").
     */
    private fun isExponentSign(expr: String, i: Int): Boolean {
        val c = expr.getOrNull(i)
        return (c == '+' || c == '-' || c == '−') && expr.getOrNull(i - 1) == 'E' && hasMantissaBefore(expr, i - 1)
    }

    /** Digits (and at most a point) end right before index [e] of [expr]: "1E", "1.E", ".5E", not ".E". */
    private fun hasMantissaBefore(expr: String, e: Int): Boolean {
        var i = e - 1
        var digits = 0
        while (i >= 0 && (expr[i].isDigit() || expr[i] == '.')) { if (expr[i].isDigit()) digits++; i-- }
        return digits > 0
    }

    /**
     * The number the cursor is in, between operators and brackets. The sign of an exponent
     * ("1E+5000" from history) belongs to the number, not an operator.
     */
    private fun operandAround(cursor: Int, expr: String = expression): String {
        fun isBoundary(i: Int) = isOperandBoundary(expr[i]) &&
            !isExponentSign(expr, i)
        val start = (cursor - 1 downTo 0).firstOrNull { isBoundary(it) }?.plus(1) ?: 0
        val end = (cursor until expr.length).firstOrNull { isBoundary(it) } ?: expr.length
        return expr.substring(start, end)
    }

    private fun deleteAtCursor() {
        if (cursorPosition > 0) {
            expression = expression.substring(0, cursorPosition - 1) + expression.substring(cursorPosition)
            cursorPosition--
        }
    }

    fun setExpressionFromScan(expr: String) {
        val clamped = expr.take(MAX_EXPRESSION_LENGTH)
        expression = clamped
        cursorPosition = clamped.length
        result = ""
        history = ""
        justEvaluated = false
        answerAllowance = 0
        updatePreview()
        saveState()
    }

    fun loadHistoryEntry(entry: HistoryEntry) {
        // History holds the full result, in scientific form when long (and display-rounded
        // E notation in entries saved by older versions). A rounded result (#155:
        // "1.329…0345E+36" for 2^120, "1.42…857E+32" for 10^33÷7) stays in E notation, as "="
        // gave it, so its zeros don't look exact. A digit times a power of ten (1E+999) is exact
        // and is written out for easy editing, unless that would exceed the result range.
        val plain = try {
            val value = BigDecimal(entry.result)
            if (plainLength(value) <= MAX_RESULT_PLAIN_LENGTH && !endsInUnknownZeros(value)) value.toPlainString()
            else entry.result
        } catch (_: Exception) {
            entry.result
        }
        expression = plain
        cursorPosition = plain.length
        result = ""
        history = "${entry.expression} ="
        justEvaluated = false
        answerAllowance = plain.length
        saveState()
    }

    fun clearHistory() {
        restoreJob?.cancel()
        historyLoaded = true // the saved entries are being cleared too, so don't merge them back
        _historyList.clear()
        saveState()
        saveHistoryToDisk()
    }

    private val _refusedKeys = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Emits when a key press is refused (#154), so the screen can tell the user instead of the
     * key looking broken: ⌫ that would merge "1.5×2.5" into "1.52.5", an operator inside
     * "1.5|E3", π next to a decimal point, a digit past the length limit.
     */
    val refusedKeys: SharedFlow<Unit> = _refusedKeys.asSharedFlow()

    /**
     * Handles a key. Returns false when the key was refused: it changed neither the expression
     * nor the cursor although there was something it could have acted on. Not a refusal: AC and
     * "=", any key on an empty display, ⌫ at the start, an operator typed over the same one, and a
     * key that starts a new entry after "=" (5 after "2+3=" replaces the answer 5 with a new 5).
     */
    fun onButtonPress(label: String): Boolean {
        val expressionBefore = expression
        val cursorBefore = cursorPosition
        val startsNewEntry = justEvaluated && label in NEW_ENTRY_LABELS
        applyKey(label)
        val refused = !startsNewEntry && expression == expressionBefore && cursorPosition == cursorBefore &&
            label != "AC" && label != "=" && expressionBefore.isNotEmpty() &&
            !(label == "⌫" && cursorBefore == 0) &&
            !(label in OPERATOR_LABELS && expressionBefore.getOrNull(cursorBefore - 1)?.toString() == label)
        if (refused) _refusedKeys.tryEmit(Unit)
        return !refused
    }

    private fun applyKey(label: String) {
        if (justEvaluated && label != "=") {
            justEvaluated = false
            if (label in NEW_ENTRY_LABELS) {
                // Start a new calculation; drop the answer and its stale preview/history labels.
                expression = ""
                cursorPosition = 0
                result = ""
                history = ""
                answerAllowance = 0
            }
        }
        if (label == "AC" || label == "=") typingInRoot = false
        // Right after an E with no sign yet ("1E|5", "1E|"), − and + type the exponent's sign:
        // an ASCII "-" or "+", the only ones an exponent takes.
        if ((label == "−" || label == "+") && expression.getOrNull(cursorPosition - 1) == 'E' &&
            hasMantissaBefore(expression, cursorPosition - 1) && !isExponentSign(cursorPosition)
        ) {
            insertAtCursor(if (label == "−") "-" else "+")
            updatePreview()
            saveState()
            return
        }
        if (insideENotation() &&
            // Between the E and its sign ("1E|+5000") not even a digit: "1E7+5000" adds 5000.
            (label !in E_NOTATION_SAFE_LABELS || (isExponentSign(cursorPosition) && label.length == 1 && label[0].isDigit()))
        ) return
        when (label) {
            "AC" -> {
                expression = ""
                cursorPosition = 0
                result = ""
                history = ""
                answerAllowance = 0
            }
            "⌫" -> {
                if (expression.isNotEmpty() && cursorPosition > 0) {
                    val beforeDelete = expression
                    val cursorBeforeDelete = cursorPosition
                    val charBefore = expression[cursorPosition - 1]
                    // A function is removed as a whole: from right after its "(" ("√(|9)"), from right
                    // after its ")" ("√(9)|"), or from between its name and "(" ("sin|(30)", where
                    // deleting one letter would leave "si(30)", read as plain (30)).
                    val nameBefore = FUNCTION_NAMES.firstOrNull {
                        it.length > 1 && cursorPosition >= it.length && expression.startsWith(it, cursorPosition - it.length)
                    }
                    val openAfterName = if (charBefore == '(') functionBefore(expression, cursorPosition - 1) else null
                    val closeOpen = if (charBefore == ')') findMatchingOpen(expression, cursorPosition - 1) else null
                    val closeName = closeOpen?.let { functionBefore(expression, it) }
                    when {
                        // A name without brackets (scanned "2sin30", "2√9"): what it multiplied
                        // stays a product, "2×30", rather than becoming one number, 230.
                        (nameBefore ?: "√".takeIf { charBefore == '√' }) != null &&
                            expression.getOrNull(cursorPosition) != '(' -> {
                            val nameStart = cursorPosition - (nameBefore ?: "√").length
                            expression = expression.removeRange(nameStart, cursorPosition)
                            val shift = keepSignedFactor(nameStart) + repairJoin(nameStart)
                            cursorPosition = nameStart + beforeAddedZero(nameStart, shift)
                        }
                        nameBefore != null ->
                            removeFunction(cursorPosition - nameBefore.length, cursorPosition, FunctionEdge.NAME)
                        openAfterName != null ->
                            removeFunction(cursorPosition - 1 - openAfterName.length, cursorPosition - 1, FunctionEdge.OPEN)
                        closeOpen != null && closeName != null ->
                            removeFunction(closeOpen - closeName.length, closeOpen, FunctionEdge.CLOSE)
                        else -> {
                            val previous = expression
                            val previousCursor = cursorPosition
                            // Whether the numbers on both sides of what's deleted were already
                            // unreadable (a scanned "1.2.3"): then ⌫ must still work.
                            val unreadableBefore = isUnreadableNumber(operandAround(cursorPosition - 1)) ||
                                isUnreadableNumber(operandAround(cursorPosition))
                            val deleted = expression[cursorPosition - 1]
                            // "1E|+5000" → "1+5000" would add 5000; the sign must go first.
                            if (deleted == 'E' && isExponentSign(cursorPosition)) return
                            // "1.5E|3" → "1.5", not "1.53" (1500 would become 1.53): an unsigned
                            // exponent's digits go with its E.
                            if (deleted == 'E' && hasMantissaBefore(expression, cursorPosition - 1)) {
                                var end = cursorPosition
                                while (end < expression.length && expression[end].isDigit()) end++
                                expression = expression.removeRange(cursorPosition, end)
                            }
                            deleteAtCursor()
                            // A plain "(" goes alone, as in Google Calculator (#152): "2×(3+4)" →
                            // "2×3+4)", whose stray ")" can't be evaluated, rather than a silent 2×3+4.
                            if (deleted == '(') keepSignedFactor(cursorPosition)
                            // A bracket, π, e, "!" or "%" between two numbers multiplied them: keep
                            // that product ("(2)3" → "(2×3", not 23). An operator's numbers just join.
                            if (deleted in "()πe!%") cursorPosition += repairJoin(cursorPosition).coerceAtMost(0)
                            // Refused when it would merge two numbers into an unreadable one
                            // ("2.5+.5" → "2.5.5", "1E+5000+.5" → "1E+5000.5").
                            // Also when the repair put back what was deleted (the "0" of "π0.5"):
                            // then the cursor mustn't move either.
                            if (!unglueDecimalPoint(unreadableBefore) || expression == previous ||
                                joinsExponentToASign()
                            ) {
                                expression = previous
                                cursorPosition = previousCursor
                            }
                        }
                    }
                    // Whatever was removed, digits that followed it mustn't join an exponent:
                    // "1E+(2)" is 1 + 2, "1E+2" would be 100.
                    if (exponentDigits(expression) > exponentDigits(beforeDelete)) {
                        expression = beforeDelete
                        cursorPosition = cursorBeforeDelete
                    }
                }
            }
            "=" -> {
                if (expression.isNotEmpty()) {
                    // Strip leading/trailing operators that lack an operand and close any open
                    // brackets (as the preview does)
                    val evaluable = closeBrackets(stripDanglingOperators(expression))
                    if (evaluable.isEmpty()) {
                        expression = ""
                        cursorPosition = 0
                        return
                    }
                    val res = evaluate(evaluable)
                    if (res.startsWith("Error")) {
                        // Like Google Calculator (#152): what was typed stays, cursor and all, so
                        // it can be fixed; the error shows below it until the next edit.
                        result = res
                        return
                    }
                    expression = evaluable
                    history = "$expression ="
                    // Store the full result; it is formatted for the screen only when drawn,
                    // so recalling it gives back the same value at any screen width.
                    _historyList.add(0, HistoryEntry(expression, compactForHistory(res)))
                    if (_historyList.size > MAX_HISTORY_SIZE) {
                        _historyList.removeRange(MAX_HISTORY_SIZE, _historyList.size)
                    }
                    saveHistoryToDisk()
                    result = res
                    expression = res
                    cursorPosition = expression.length
                    justEvaluated = true
                    answerAllowance = expression.length
                }
            }
            "+/−" -> {
                if (expression.isEmpty()) return
                // Find the start of the operand the cursor is in
                val boundaryChars = setOf('+', '−', '×', '÷', '^', '(', ')', '√', '!')
                val operandStart = (cursorPosition - 1 downTo 0)
                    // The sign of an exponent ("1E+5000" from history) is part of the number.
                    .firstOrNull { (expression[it] in boundaryChars || isBinaryMinus(it)) &&
                        !isExponentSign(it) }
                    ?.plus(1) ?: 0

                val ch = expression.getOrNull(operandStart)
                val effectiveStart = when {
                    // Right after ")" or "!", what follows is multiplied ("(2)5", "3!e", "(2)sin(30)"):
                    // a "-" there would read as a subtraction, so negate the whole product instead.
                    operandStart > 0 && expression[operandStart - 1] in ")!" ->
                        productStart(expression, operandStart - 1)
                    // If cursor is right at a boundary, check if there's an operand ahead
                    operandStart >= cursorPosition && operandStart > 0 -> {
                        val operandAhead = ch != null && (ch.isDigit() || ch == '.' || ch == '-' || ch == 'π' ||
                            ch == 'e' || ch == '(' || FUNCTION_NAMES.any { expression.startsWith(it, operandStart) })
                        if (operandAhead) {
                            // Between a function and its bracket ("√|(9)"): the sign goes before
                            // the function, not inside it ("√-(9)" can't be evaluated).
                            val function = if (ch == '(') functionBefore(expression, operandStart) else null
                            val start = operandStart - (function?.length ?: 0)
                            val before = expression.getOrNull(start - 1)
                            if (function != null && before == '-' && !isBinaryMinus(start - 1)) {
                                start - 1 // "-√|(9)": the sign already there is removed again
                            } else if (function != null && before != null &&
                                (before.isDigit() || before == '.' || before in NUMBER_ENDING_CHARS)
                            ) {
                                // "2√|(9)" is 2 × √9: "2-√(9)" would subtract, so negate the product.
                                productStart(expression, start - 1)
                            } else {
                                start // negate the operand starting here
                            }
                        } else {
                            0 // no operand ahead, negate whole expression
                        }
                    }
                    else -> operandStart
                }

                if (effectiveStart < expression.length && expression[effectiveStart] == '-') {
                    // Remove existing negative sign
                    expression = expression.removeRange(effectiveStart, effectiveStart + 1)
                    cursorPosition = (cursorPosition - 1).coerceAtLeast(effectiveStart)
                } else if (fitsLengthLimit(expression.length + 1)) {
                    // Insert negative sign at start of operand
                    expression = expression.substring(0, effectiveStart) + "-" + expression.substring(effectiveStart)
                    cursorPosition++
                }
            }
            "%" -> {
                val charBefore = if (cursorPosition > 0) expression[cursorPosition - 1] else null
                // Not right before a point: "2%.5" can't be evaluated.
                if (charBefore != null && charBefore.isDigit() && expression.getOrNull(cursorPosition) != '.') {
                    insertAtCursor("%")
                }
            }
            "√" -> {
                // Adding "√(" and ")": respect the same length budget as typing, and stop at the
                // nesting depth evaluation accepts instead of building an unusable expression.
                if (fitsLengthLimit(expression.length + 3) && maxParenDepth(expression) < MAX_PAREN_DEPTH) {
                    val charBefore = expression.getOrNull(cursorPosition - 1)
                    if (charBefore == null || charBefore in ROOT_STARTERS) {
                        // Nothing to take the root of yet (an empty display, or right after an
                        // operator): start a root at the cursor, to be typed into, so "9 + √ 4"
                        // reads as written: 9 + √(4). Not right before a point: "√(4).5" is invalid.
                        if (!touchesDecimalPoint()) {
                            expression = expression.substring(0, cursorPosition) + "√()" + expression.substring(cursorPosition)
                            cursorPosition += 2
                            typingInRoot = true
                        }
                    } else {
                        // After a number: the root of everything typed so far ("4 + 5 √" = √(9)).
                        expression = "√($expression)"
                        cursorPosition = expression.length
                        typingInRoot = false
                    }
                }
            }
            "( )" -> {
                // One key for both brackets: ")" when there's an open bracket before the cursor
                // and a number just typed to close it with, "(" otherwise.
                val before = expression.substring(0, cursorPosition)
                val unclosed = before.count { it == '(' } - before.count { it == ')' }
                val charBefore = before.lastOrNull()
                val afterOperand = charBefore != null && (charBefore.isDigit() || charBefore in NUMBER_ENDING_CHARS)
                if (unclosed > 0 && afterOperand) {
                    if (expression.getOrNull(cursorPosition) == ')') {
                        // A ")" is already here (a root's): step over it rather than add another.
                        cursorPosition++
                        typingInRoot = false
                    } else if (expression.getOrNull(cursorPosition) != '.') { // "(2).5" can't be evaluated
                        insertAtCursor(")")
                    }
                } else if (charBefore != '.') {
                    val opened = expression.substring(0, cursorPosition) + "(" + expression.substring(cursorPosition)
                    if (maxParenDepth(opened) <= MAX_PAREN_DEPTH) insertAtCursor("(")
                }
            }
            // A constant or function glued to a decimal point ("2.π", "π.5") can only produce an
            // invalid expression, so like "(" after a point, these keys do nothing there.
            "π", "e" -> {
                if (!touchesDecimalPoint()) insertAtCursor(label)
            }
            "ln", "log", "sin", "cos", "tan" -> {
                // Like √ after an operator: the function and its brackets, typed into. After a
                // number it multiplies (2 ln(3) = 2 × ln(3)).
                val opened = expression.substring(0, cursorPosition) + "$label()" + expression.substring(cursorPosition)
                if (!touchesDecimalPoint() && fitsLengthLimit(opened.length) && maxParenDepth(opened) <= MAX_PAREN_DEPTH) {
                    expression = opened
                    cursorPosition += label.length + 1
                    typingInRoot = true
                }
            }
            "^" -> {
                val charBefore = if (cursorPosition > 0) expression[cursorPosition - 1] else null
                if (charBefore != null && (charBefore.isDigit() || charBefore == ')' || charBefore == 'π' || charBefore == 'e' || charBefore == '!')) {
                    insertAtCursor("^")
                }
            }
            "!" -> {
                val charBefore = if (cursorPosition > 0) expression[cursorPosition - 1] else null
                if (charBefore != null && (charBefore.isDigit() || charBefore == ')' || charBefore == 'π' || charBefore == 'e') &&
                    expression.getOrNull(cursorPosition) != '.' // "2!.5" can't be evaluated
                ) {
                    insertAtCursor("!")
                }
            }
            "+", "−", "×", "÷" -> {
                // At the end of a root started with √ (cursor right before its ")", with a number
                // typed in it), the operator continues after the root: "9 + √ 4 + 1" is
                // 9 + √(4) + 1. There's no ")" key to step out of it otherwise.
                if (typingInRoot && expression.getOrNull(cursorPosition) == ')' &&
                    expression.getOrNull(cursorPosition - 1).let { it != null && (it.isDigit() || it in NUMBER_ENDING_CHARS) }
                ) {
                    val open = findMatchingOpen(expression, cursorPosition)
                    if (open != null && functionBefore(expression, open) != null) {
                        cursorPosition++
                        typingInRoot = false
                    }
                }
                val operators = listOf('+', '−', '×', '÷', '^')
                val charBefore = if (cursorPosition > 0) expression[cursorPosition - 1] else null
                val charAfter = if (cursorPosition < expression.length) expression[cursorPosition] else null
                if (charBefore != null && charBefore in operators) {
                    // Replace the operator before cursor
                    expression = expression.substring(0, cursorPosition - 1) + label + expression.substring(cursorPosition)
                } else {
                    if (charAfter != null && charAfter in operators) {
                        // Replace the operator after cursor
                        expression = expression.substring(0, cursorPosition) + label + expression.substring(cursorPosition + 1)
                        cursorPosition++
                    } else {
                        insertAtCursor(label)
                    }
                }
            }
            "." -> {
                // Check the number the point would land in: no second point, none in an exponent
                // ("1.5E3" is fine, "1E3.5" isn't).
                val withPoint = expression.substring(0, cursorPosition) + "." + expression.substring(cursorPosition)
                // π, a percent, a factorial or a closing bracket ends a number, so a point right
                // after one ("2π.", "5%.") can only produce an invalid expression; so does one right
                // before π, e, a bracket or a function ("2.π", "2.(3)", "2.sin(30)"), or in E
                // notation ("1E+5000.").
                val charBefore = expression.getOrNull(cursorPosition - 1)
                val charAfter = expression.getOrNull(cursorPosition)
                val beforeConstantOrFunction = charAfter == 'π' || charAfter == 'e' || charAfter == '(' ||
                    FUNCTION_NAMES.any { expression.startsWith(it, cursorPosition) }
                if (!isUnreadableNumber(operandAround(cursorPosition + 1, withPoint)) && charBefore !in NUMBER_ENDING_CHARS &&
                    !beforeConstantOrFunction
                ) {
                    insertAtCursor(label)
                }
            }
            else -> {
                insertAtCursor(label)
            }
        }
        // The long-answer allowance covers only what's left of the answer: deleting it (or part of
        // it) gives back the normal typing budget instead of silently raising it.
        if (label != "=") answerAllowance = minOf(answerAllowance, expression.length)
        // Every edit refreshes the preview from the new expression ("=" sets the result itself).
        if (label != "=") updatePreview()
        saveState()
    }

    /**
     * Start of the product that ends at [from] ("3+(2)5" → the "(2)5"): back past bracketed
     * groups to the nearest + − × ÷ or unmatched "(" (an exponent's sign, "1E+5", isn't one).
     */
    private fun productStart(expr: String, from: Int): Int {
        var depth = 0
        for (i in from downTo 0) {
            val c = expr[i]
            when {
                c == ')' -> depth++
                c == '(' -> if (depth == 0) return i + 1 else depth--
                // Not "^": a power belongs to its base's product ("2^(3)" → "-2^(3)").
                depth == 0 && (c in "+−×÷" || isBinaryMinus(i, expr)) &&
                    !isExponentSign(expr, i) -> return i + 1
            }
        }
        return 0
    }

    /**
     * Removes the function whose name starts at [nameStart] and whose "(" is at [open]: with its
     * brackets when they hold nothing, a single number or constant, or the whole expression;
     * otherwise only the name, so the brackets keep the grouping ("2×√(3+4)" → "2×(3+4)", not
     * 2×3+4; "1÷√(2π)" → "1÷(2π)"). What's left is then joined up with [repairJoin], so it stays
     * the product it was: "2sin(30)" → "2×30", not 230. The cursor stays at the same place
     * relative to what's left: before, inside or after it.
     */
    private fun removeFunction(nameStart: Int, open: Int, edge: FunctionEdge) {
        val close = findMatchingClose(expression, open)
        val content = expression.substring(open + 1, close ?: expression.length)
        val nameLength = open - nameStart
        val whole = nameStart == 0 && (close == null || close == expression.lastIndex)
        val single = content.all { it.isDigit() || it == '.' } || content == "π" || content == "e"
        if (whole || single) {
            expression = (if (close != null) expression.removeRange(close, close + 1) else expression)
                .removeRange(nameStart, open + 1)
            val left = repairJoin(nameStart)
            val contentEnd = nameStart + left + content.length
            val right = if (content.isEmpty()) 0 else repairJoin(contentEnd)
            cursorPosition = if (edge == FunctionEdge.CLOSE) contentEnd + minOf(right, 0) else nameStart + beforeAddedZero(nameStart, left)
        } else {
            expression = expression.removeRange(nameStart, open)
            val left = repairJoin(nameStart) // only a point before the bracket goes: "2.(" → "2("
            cursorPosition = when (edge) {
                FunctionEdge.NAME -> nameStart + left
                FunctionEdge.OPEN -> nameStart + left + 1
                FunctionEdge.CLOSE -> cursorPosition - nameLength + left
            }
        }
    }

    /**
     * [shift] from [repairJoin] at [at] for placing the cursor: a "0" it put before a lone point
     * ("π.5" → "π0.5") starts the number, so the cursor stays before it, as typing would expect.
     */
    private fun beforeAddedZero(at: Int, shift: Int) =
        if (shift == 1 && expression.getOrNull(at) == '0' && expression.getOrNull(at + 1) == '.') 0 else shift

    /**
     * Keeps the expression readable where two pieces meet at [at] after something was removed
     * between them: two numbers get a "×" ("2" and "30" → "2×30"), a point before π, e, a bracket
     * or a function goes ("2.π" → "2π", as 2. is 2), and a point after π, e, ")", "!" or "%" gets a
     * "0" ("π.5" → "π0.5"). Returns how far what was at [at] moved: −1, 0 or 1.
     */
    private fun repairJoin(at: Int): Int {
        val a = expression.getOrNull(at - 1)
        val b = expression.getOrNull(at)
        fun numeric(c: Char?) = c != null && (c.isDigit() || c == '.')
        return when {
            a == '.' && (b == 'π' || b == 'e' || b == '(' || FUNCTION_NAMES.any { expression.startsWith(it, at) }) -> {
                if (expression.getOrNull(at - 2)?.isDigit() == true) {
                    expression = expression.removeRange(at - 1, at)
                    -1
                } else {
                    // A lone point is 0 (scanned "2+.√9"): keep that value.
                    expression = expression.replaceRange(at - 1, at, "0")
                    0
                }
            }
            b == '.' && a != null && a in NUMBER_ENDING_CHARS -> {
                expression = expression.substring(0, at) + "0" + expression.substring(at)
                1
            }
            numeric(a) && numeric(b) -> {
                // A point at the join ends or starts its number: "2." is 2 and a lone "." is 0
                // ("2.√5" → "2×5", "2+.√9" → "2+0×9", not "2.×5" or "+.×9").
                var join = at
                if (a == '.' && expression.getOrNull(at - 2)?.isDigit() == true) {
                    expression = expression.removeRange(at - 1, at)
                    join--
                } else if (a == '.') {
                    expression = expression.replaceRange(at - 1, at, "0")
                }
                if (b == '.' && expression.getOrNull(join + 1)?.isDigit() != true) {
                    expression = expression.replaceRange(join, join + 1, "0")
                }
                expression = expression.substring(0, join) + "×" + expression.substring(join)
                join + 1 - at
            }
            else -> 0
        }
    }

    /**
     * After a function name or "(" was removed at [at], a sign that was its argument's ("2sin-30",
     * "2(-3)") would subtract from what's before it ("2-30"): put a "×" in to keep the product.
     * Returns the change in length at [at]: 0 or 1.
     */
    private fun keepSignedFactor(at: Int): Int {
        val a = expression.getOrNull(at - 1) ?: return 0
        val sign = expression.getOrNull(at)
        // The keypad's "−" as well as a scanned "-".
        if ((sign != '-' && sign != '−') || !(a.isDigit() || a == '.' || a in NUMBER_ENDING_CHARS)) return 0
        if (!fitsLengthLimit(expression.length + 1)) return 0
        expression = expression.substring(0, at) + "×" + expression.substring(at)
        return 1
    }

    /** Where ⌫ was pressed on a function: between its name and "(", after "(", or after ")". */
    private enum class FunctionEdge { NAME, OPEN, CLOSE }

    /**
     * An ASCII "-" right after a number, ")" or "!" ("2-5", "(2)-5", scanned) subtracts, as the
     * tokenizer reads it; +/− only puts a sign after an operator or "(", or negates a product.
     */
    private fun isBinaryMinus(i: Int, expr: String = expression): Boolean {
        if (expr.getOrNull(i) != '-') return false
        val before = expr.getOrNull(i - 1) ?: return false
        return before.isDigit() || before == '.' || before in NUMBER_ENDING_CHARS
    }

    /** A decimal point right before or after the cursor. */
    private fun touchesDecimalPoint() =
        expression.getOrNull(cursorPosition - 1) == '.' || expression.getOrNull(cursorPosition) == '.'

    private fun findMatchingClose(expr: String, openIndex: Int): Int? {
        var depth = 1
        for (i in (openIndex + 1) until expr.length) {
            when (expr[i]) {
                '(' -> depth++
                ')' -> { depth--; if (depth == 0) return i }
            }
        }
        return null
    }

    private fun findMatchingOpen(expr: String, closeIndex: Int): Int? {
        var depth = 1
        for (i in (closeIndex - 1) downTo 0) {
            when (expr[i]) {
                ')' -> depth++
                '(' -> { depth--; if (depth == 0) return i }
            }
        }
        return null
    }

    /**
     * Recompute the preview as "=" would evaluate the expression right now (dangling leading /
     * trailing operators ignored), or clear it when there is nothing to show. Called after
     * every expression change, so it can never describe a previous expression.
     */
    private fun updatePreview() {
        val evaluable = closeBrackets(stripDanglingOperators(expression))
        if (evaluable.none { it.isDigit() || it == 'π' || it == 'e' }) {
            result = ""
            return
        }
        val preview = evaluate(evaluable)
        result = if (!preview.startsWith("Error")) formatForDisplay(preview) else ""
    }

    /**
     * The calculator's own answer for a typed problem (the AI Type screen), or null when it isn't
     * plain arithmetic the calculator understands. Strict: [evaluate]'s tokenizer skips unknown
     * characters, so anything beyond digits, operators, √ π ! % ^ and parentheses (letters, '=',
     * a second '.') is left to the AI rather than misread ("solve 3x+5" must not become 3+5).
     * Keyboard `*` `/` `-` are accepted; a trailing "=" is ignored. Doesn't touch the calculator.
     */
    fun evaluateStandalone(text: String): String? {
        val trimmed = text.trim().removeSuffix("=").trim()
        if (!instantAllowed.matches(trimmed)) return null
        // The keypad always writes √ with brackets, "√(9)"; a bare √ would take everything after
        // it ("√144+2^5" = √176). Typed, it means the number right after it: bracket that, and
        // leave any other bare √ ("√-4", "√√16") to the AI.
        val compact = trimmed.filterNot { it.isWhitespace() }.replace(bareSqrtOfNumber, "√($1)")
        if (bareSqrt.containsMatchIn(compact)) return null
        // A bare number isn't a calculation; it needs an operator or function.
        if (compact.none { it in INSTANT_OPERATORS } || compact.none { it.isDigit() || it == 'π' }) return null
        val value = evaluate(compact)
        return value.takeUnless { it.startsWith("Error") }
    }

    private val instantAllowed = Regex("[0-9.\\s+\\-*/×÷−^√π!%()]+")
    private val bareSqrtOfNumber = Regex("√(\\d+(?:\\.\\d+)?|π)")
    private val bareSqrt = Regex("√(?!\\()")

    /** Drop operators that lack an operand at either end, exactly as "=" does before evaluating. */
    private fun stripDanglingOperators(expr: String): String {
        // An exponent still being typed, anywhere ("1E+", "1E+×2", "(1E)"): the number without it.
        var stripped = expr.replace(unfinishedExponent, "").trimStart('+', '×', '÷', '^')
        // So do brackets and roots opened but not typed into yet ("9 + (", "9 + √()"), with
        // the operator before them.
        while (true) {
            var shorter = stripped.trimEnd('+', '−', '×', '÷', '^', '(').removeSuffix("()")
            for (name in FUNCTION_NAMES) shorter = shorter.removeSuffix("$name()").removeSuffix(name)
            if (shorter == stripped) return stripped
            stripped = shorter
        }
    }

    /** [expr] with its open brackets closed at the end: "(2+3" is evaluated as "(2+3)". */
    private fun closeBrackets(expr: String): String {
        val open = expr.count { it == '(' } - expr.count { it == ')' }
        return if (open > 0) expr + ")".repeat(open) else expr
    }

    private val MC = MathContext.DECIMAL128
    private val PI = BigDecimal("3.14159265358979323846264338327950288")
    private val HUNDRED = BigDecimal("100")
    private val RESULT_PRECISION = MathContext(30, RoundingMode.HALF_UP)

    /** Format a plain value string as E notation when it exceeds display width. */
    fun formatForDisplay(value: String): String {
        if (!value.startsWith("Error") && value.length > maxDisplayLength) {
            try {
                val bd = BigDecimal(value)
                // Iteratively reduce precision until the E notation fits.
                // Large exponents (E+197) and engineering notation (369.7E+195)
                // need more overhead chars than a fixed estimate can provide.
                var sigFigs = (maxDisplayLength - 4).coerceIn(6, 30)
                while (sigFigs >= 6) {
                    val rounded = bd.round(MathContext(sigFigs, RoundingMode.HALF_UP)).stripTrailingZeros()
                    val eng = rounded.toEngineeringString()
                    val result = if (eng.contains('E') || eng.length <= maxDisplayLength) eng
                        else buildEngineeringString(rounded)
                    if (result.length <= maxDisplayLength) return result
                    sigFigs--
                }
                // Fallback: return the shortest E notation we could produce
                val rounded = bd.round(MathContext(6, RoundingMode.HALF_UP)).stripTrailingZeros()
                val eng = rounded.toEngineeringString()
                return if (eng.contains('E')) eng else buildEngineeringString(rounded)
            } catch (_: NumberFormatException) {}
        }
        return value
    }

    private fun buildEngineeringString(bd: BigDecimal): String {
        val plain = bd.toPlainString()
        val negative = plain.startsWith("-")
        val abs = if (negative) plain.substring(1) else plain
        val intPartLen = abs.indexOf('.').let { if (it >= 0) it else abs.length }
        val engExp = ((intPartLen - 1).coerceAtLeast(0) / 3) * 3
        val mantissaIntLen = (intPartLen - engExp).coerceIn(1, abs.length)
        val allDigits = abs.replace(".", "")
        val safeIntLen = mantissaIntLen.coerceAtMost(allDigits.length)
        val mantissaFrac = allDigits.substring(safeIntLen).trimEnd('0')
        val mantissa = allDigits.substring(0, safeIntLen) +
                if (mantissaFrac.isNotEmpty()) ".$mantissaFrac" else ""
        val prefix = if (negative) "-" else ""
        return "${prefix}${mantissa}E+$engExp"
    }

    /** Expression formatted for display (E notation for standalone large numbers). */
    val displayExpression: String
        get() = formatForDisplay(expression)

    // π as a plain decimal string, plus the implicit-multiplication / normalization patterns
    // for [evaluate]. Compiled once (per ViewModel) instead of on every keystroke — evaluate()
    // runs from updatePreview() on each input.
    private val piPlain = PI.toPlainString()
    private val ePlain = E.toPlainString()
    private val rePctDigit = Regex("%(\\d)")
    // The constants π and e multiply like numbers: 2π, πe, e(…), 3e, e√2.
    private val rePctPi = Regex("%([πe])")
    private val reDigitPi = Regex("(\\d)([πe])")
    private val rePiDigit = Regex("([πe])(\\d)")
    private val rePiBeforePi = Regex("([πe])(?=[πe])")
    private val reRParenPi = Regex("\\)([πe])")
    private val rePiLParen = Regex("([πe])\\(")
    private val rePiSqrt = Regex("([πe])√")
    // Before a function (internal codes: L = ln, G = log, S/C/T = sin/cos/tan): 2ln(3), π sin(…).
    private val reBeforeFunction = Regex("([\\d)πe!%])([LGSCT])")
    private val reRParenDigit = Regex("\\)(\\d)")
    private val reDigitLParen = Regex("(\\d)\\(")
    private val reDigitSqrt = Regex("(\\d)√")
    private val reFactDigit = Regex("!(\\d)")
    private val reRParenSqrt = Regex("\\)√")
    private val reFactSqrt = Regex("!√")
    private val rePctSqrt = Regex("%√")
    private val reBeforeLParen = Regex("([)!%])\\(")

    private fun evaluate(expr: String): String {
        return try {
            val sanitized = expr
                // Function names become one-letter codes for the tokenizer.
                .replace("log", "G")
                .replace("ln", "L")
                .replace("sin", "S")
                .replace("cos", "C")
                .replace("tan", "T")
                .replace("×", "*")
                .replace("÷", "/")
                .replace("−", "-")
                // Implicit multiply after %: 50%3 → 50%*3, 50%π → 50%*π
                .replace(rePctDigit, "%*$1")
                .replace(rePctPi, "%*$1")
                // Implicit multiplication around π and e, and before a function
                .replace(reDigitPi, "$1*$2")
                .replace(rePiDigit, "$1*$2")
                .replace(rePiBeforePi, "$1*")
                .replace(reRParenPi, ")*$1")
                .replace(rePiLParen, "$1*(")
                .replace(rePiSqrt, "$1*√")
                .replace(reBeforeFunction, "$1*$2")
                .replace("π", piPlain)
                .replace("e", ePlain)
                // Implicit multiplication between ) and digit, digit and (, digit and √, ! and digit
                .replace(reRParenDigit, ")*$1")
                .replace(reDigitLParen, "$1*(")
                .replace(reDigitSqrt, "$1*√")
                .replace(reFactDigit, "!*$1")
                // Implicit multiplication before √ from ), !, %
                .replace(reRParenSqrt, ")*√")
                .replace(reFactSqrt, "!*√")
                .replace(rePctSqrt, "%*√")
                // Implicit multiplication before ( from ), !, %: (1+2)(3+4), 3!(2), 50%(4)
                .replace(reBeforeLParen, "$1*(")

            approximate = false
            rounded = false
            unknownBelow = ALL_KNOWN
            val result = evaluateExpression(sanitized)

            val stripped = result.stripTrailingZeros()
            // Integers keep all digits; fractions round to RESULT_PRECISION significant digits,
            // or to 15 when a factorial of a fraction (good to about 15) went into the result.
            val precision = if (approximate) APPROXIMATE_PRECISION else RESULT_PRECISION
            val integer = stripped.scale() <= 0 && !approximate
            val printable = if (integer) stripped
                else result.round(precision).stripTrailingZeros()
            // Measure before expanding: a compact value like 1E+998001 would otherwise become a
            // megabyte-long string (and hang the UI) on its way to the display.
            if (plainLength(printable) > MAX_RESULT_PLAIN_LENGTH) {
                throw ArithmeticException(RANGE_LIMIT_MESSAGE)
            }
            // Rounded to fewer digits than its whole part has (#155): written out, the digits at
            // the end would look exact (2^120 as 1329…0345000 for 1329…0344576), so it's shown
            // in E notation instead, 1.329…0345E+36. A fraction rounded into its whole part
            // (10^33÷7) always is. A whole number is when a step rounded (or it continues from
            // such an answer) and it has more than DECIMAL128's 34 digits, or when it continues from
            // a rounded fraction and has more than its 30. Not when it's one digit then zeros:
            // 10^40, and 10^40÷7×7, are still written out.
            if (!integer && printable.scale() < 0) return printable.toString()
            if (integer) {
                val pastDecimal128 = rounded && wholeDigits(printable) > MC.precision
                val pastFraction = unknownBelow > 0 && wholeDigits(printable) > RESULT_PRECISION.precision
                if (pastDecimal128 || pastFraction) {
                    var kept = if (pastDecimal128) printable.round(MC) else printable
                    if (pastFraction && unknownBelow < wholeDigits(kept)) {
                        kept = kept.setScale(-unknownBelow.toInt(), MC.roundingMode)
                    }
                    kept = kept.stripTrailingZeros()
                    if (kept.precision() > 1) return kept.toString()
                }
            }
            if (printable.scale() <= 0) printable.toBigInteger().toString()
            else printable.toPlainString()
        } catch (e: ArithmeticException) {
            when {
                e.message?.contains("Division by zero") == true -> ERROR_DIVISION_BY_ZERO
                e.message?.contains("Negative sqrt") == true -> ERROR_INVALID_OPERATION
                e.message?.contains("Invalid factorial") == true -> ERROR_INVALID_OPERATION
                e.message?.contains("Non-finite") == true -> ERROR_OVERFLOW
                e.message == RANGE_LIMIT_MESSAGE -> ERROR_OVERFLOW
                e.message?.contains("Nesting too deep") == true -> ERROR_INVALID_OPERATION
                else -> ERROR_INVALID_OPERATION
            }
        } catch (_: Exception) {
            ERROR_INVALID_OPERATION
        }
    }

    private fun evaluateExpression(expr: String): BigDecimal {
        val depth = expr.fold(0) { max, c ->
            val cur = if (c == '(') max + 1 else max
            if (cur > MAX_PAREN_DEPTH) throw ArithmeticException("Nesting too deep")
            if (c == ')') cur - 1 else cur
        }
        val tokens = tokenize(expr)
        val postfix = infixToPostfix(tokens)
        return evaluatePostfix(postfix)
    }

    // Precedence, lowest to highest: + − < × ÷ < prefix sign < ^ (right-assoc) < postfix ! %.
    // A prefix sign therefore negates a whole power (-2^2 = -4, 2^-2^2 = 2^(-(2^2))) but
    // binds tighter than a product (-2×3 = (-2)×3).
    private sealed class Token {
        data class Num(val value: BigDecimal) : Token()
        data class Op(val op: Char, val precedence: Int, val leftAssoc: Boolean = true) : Token()
        data class UnaryOp(val op: Char) : Token()
        /** Prefix unary sign ('+' or '-'), kept separate from numeric literals. */
        data class Sign(val negate: Boolean) : Token()
        data object LParen : Token()
        data object RParen : Token()
    }

    private val SIGN_PRECEDENCE = 3

    /** True when the next token must be an operand, so a '+'/'-' here is a prefix sign. */
    private fun expectsOperand(last: Token?): Boolean = when (last) {
        null, is Token.LParen, is Token.Op, is Token.Sign -> true
        is Token.UnaryOp -> last.op != '!' && last.op != '%' // prefix √, ln, log; postfix ! and % end an operand
        else -> false
    }

    private fun tokenize(expr: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            when {
                c.isDigit() || c == '.' -> {
                    val start = i
                    while (i < expr.length && (expr[i].isDigit() || expr[i] == '.')) i++
                    // Consume E notation suffix (e.g., E+18, E-3, E6)
                    // (Only a capital E: a lowercase e is the constant, already replaced by its value.)
                    if (i < expr.length && expr[i] == 'E') {
                        i++
                        if (i < expr.length && (expr[i] == '+' || expr[i] == '-')) i++
                        while (i < expr.length && expr[i].isDigit()) i++
                    }
                    val numStr = expr.substring(start, i)
                    tokens.add(Token.Num(if (numStr == ".") BigDecimal.ZERO else BigDecimal(numStr)))
                    continue
                }
                c == '(' -> tokens.add(Token.LParen)
                c == ')' -> tokens.add(Token.RParen)
                c == '+' || c == '-' -> {
                    // A sign in operand position is unary; the literal after it (including any
                    // E notation) is read by the number branch above on the next iteration.
                    tokens.add(
                        if (expectsOperand(tokens.lastOrNull())) Token.Sign(negate = c == '-')
                        else Token.Op(c, 1)
                    )
                }
                c == '*' -> tokens.add(Token.Op('*', 2))
                c == '/' -> tokens.add(Token.Op('/', 2))
                c == '^' -> tokens.add(Token.Op('^', 4, leftAssoc = false))
                c == '√' || c in "LGSCT" -> tokens.add(Token.UnaryOp(c))
                c == '!' -> tokens.add(Token.UnaryOp('!'))
                c == '%' -> tokens.add(Token.UnaryOp('%'))
            }
            i++
        }
        return tokens
    }

    private fun infixToPostfix(tokens: List<Token>): List<Token> {
        val output = mutableListOf<Token>()
        val stack = ArrayDeque<Token>()

        for (token in tokens) {
            when (token) {
                is Token.Num -> output.add(token)
                is Token.Op -> {
                    while (stack.isNotEmpty()) {
                        val topPrecedence = when (val top = stack.last()) {
                            is Token.Op -> top.precedence
                            is Token.Sign -> SIGN_PRECEDENCE
                            else -> break
                        }
                        if ((token.leftAssoc && token.precedence <= topPrecedence) ||
                            (!token.leftAssoc && token.precedence < topPrecedence)
                        ) {
                            output.add(stack.removeLast())
                        } else break
                    }
                    stack.addLast(token)
                }
                // A prefix sign has no left operand, so it must not pop pending operators
                // (2^-3 keeps the ^ waiting for its signed exponent).
                is Token.Sign -> stack.addLast(token)
                is Token.UnaryOp -> {
                    if (token.op == '!' || token.op == '%') {
                        output.add(token) // postfix unary: immediately output
                    } else {
                        stack.addLast(token) // prefix unary (√): push to stack
                    }
                }
                is Token.LParen -> stack.addLast(token)
                is Token.RParen -> {
                    while (stack.isNotEmpty() && stack.last() !is Token.LParen) {
                        output.add(stack.removeLast())
                    }
                    // A ")" with no "(" ("2×3+4)", left by ⌫ on the "("): which part it closed is
                    // unknown, so like Google Calculator it isn't evaluated (#152).
                    if (stack.isEmpty()) throw ArithmeticException("Unmatched bracket")
                    stack.removeLast()
                    if (stack.isNotEmpty() && stack.last() is Token.UnaryOp) {
                        output.add(stack.removeLast())
                    }
                }
            }
        }
        while (stack.isNotEmpty()) output.add(stack.removeLast())
        return output
    }

    /** Stack entry: value + flag indicating it came from % (for consumer-style percent). */
    private data class SVal(
        val v: BigDecimal,
        val pct: Boolean = false,
        /** Digits below 10^this aren't known: 3 for 1.42…857E+32, which has 30 of its 33 digits. */
        val unknownBelow: Long = ALL_KNOWN
    )

    /**
     * Where the unknown digits of [result] = a × b, a ÷ b, a^b, √a or a% start, given [operands]:
     * it has as many known digits as the operand with the fewest.
     */
    private fun unknownAfterScaling(result: BigDecimal, vararg operands: SVal): Long {
        val inexact = operands.filter { it.unknownBelow != ALL_KNOWN && it.v.signum() != 0 }
        if (inexact.isEmpty() || result.signum() == 0) return ALL_KNOWN
        return wholeDigits(result) - inexact.minOf { wholeDigits(it.v) - it.unknownBelow }
    }

    private fun evaluatePostfix(tokens: List<Token>): BigDecimal {
        val stack = ArrayDeque<SVal>()
        for (token in tokens) {
            when (token) {
                is Token.Num -> {
                    // An answer given in E notation because it was rounded is still rounded.
                    if (isRoundedENotation(token.value)) rounded = true
                    val unknown = if (isRoundedFraction(token.value))
                        (wholeDigits(token.value) - RESULT_PRECISION.precision).toLong() else ALL_KNOWN
                    stack.addLast(SVal(token.value, unknownBelow = unknown))
                }
                is Token.Op -> {
                    if (stack.size < 2) throw ArithmeticException("Insufficient operands")
                    val b = stack.removeLast()
                    val a = stack.removeLast()
                    val result = when (token.op) {
                        // + and − are exact (bounded by checkedExactAdd) so a small term survives
                        // cancellation of large ones: 10^100 + 1 − 10^100 = 1. The percent
                        // product itself is still rounded to DECIMAL128, as before.
                        '+' -> if (b.pct) checkedExactAdd(a.v, rounding { a.v.multiply(b.v, it) })
                               else checkedExactAdd(a.v, b.v)
                        '-' -> if (b.pct) checkedExactAdd(a.v, rounding { a.v.multiply(b.v, it) }.negate())
                               else checkedExactAdd(a.v, b.v.negate())
                        '*' -> rounding { a.v.multiply(b.v, it) }
                        '/' -> {
                            if (b.v.compareTo(BigDecimal.ZERO) == 0) throw ArithmeticException("Division by zero")
                            rounding { a.v.divide(b.v, it) }
                        }
                        '^' -> {
                            val bExact = try { b.v.intValueExact() } catch (_: ArithmeticException) { null }
                            if (bExact != null && bExact in -MAX_EXACT_POW_EXPONENT..MAX_EXACT_POW_EXPONENT) {
                                // Integer exponent: BigDecimal power (repeated squaring, rounded to
                                // DECIMAL128), so 10^-1000 is 1E-1000 rather than a Double underflow to 0.
                                if (bExact < 0 && a.v.signum() == 0) throw ArithmeticException("Division by zero")
                                try {
                                    if (bExact >= 0) rounding { a.v.pow(bExact, it) }
                                    else rounding { BigDecimal.ONE.divide(a.v.pow(-bExact, it), it) }
                                } catch (_: ArithmeticException) {
                                    // Exponent of the result overflows BigDecimal's scale range.
                                    throw ArithmeticException(RANGE_LIMIT_MESSAGE)
                                }
                            } else {
                                nonExactPow(a.v, b.v)
                            }
                        }
                        else -> throw ArithmeticException("Unknown operator")
                    }
                    val unknown = when {
                        token.op != '+' && token.op != '-' -> unknownAfterScaling(result, a, b)
                        result.signum() == 0 -> ALL_KNOWN // it cancelled out
                        b.pct -> maxOf(a.unknownBelow, unknownAfterScaling(a.v.multiply(b.v, MC), a, b))
                        else -> maxOf(a.unknownBelow, b.unknownBelow)
                    }
                    stack.addLast(SVal(result, unknownBelow = unknown))
                }
                is Token.Sign -> {
                    if (stack.isEmpty()) throw ArithmeticException("Insufficient operands")
                    val a = stack.removeLast()
                    // Keep the percent flag so 200 + -10% stays consumer-style (= 180).
                    stack.addLast(if (token.negate) a.copy(v = a.v.negate()) else a)
                }
                is Token.UnaryOp -> {
                    if (stack.isEmpty()) throw ArithmeticException("Insufficient operands")
                    val a = stack.removeLast()
                    when (token.op) {
                        '√' -> {
                            if (a.v < BigDecimal.ZERO) throw ArithmeticException("Negative sqrt")
                            val root = bigSqrt(a.v)
                            if (root.multiply(root).compareTo(a.v) != 0) rounded = true
                            stack.addLast(SVal(root, unknownBelow = unknownAfterScaling(root, a)))
                        }
                        'L', 'S', 'C', 'T', 'G' -> {
                            rounded = true
                            stack.addLast(SVal(when (token.op) {
                                'L' -> bigLn(a.v)
                                'G' -> bigLog10(a.v)
                                else -> trig(a.v, token.op)
                            }))
                        }
                        '!' -> {
                            val intVal = try { a.v.intValueExact() } catch (_: ArithmeticException) { null }
                            stack.addLast(SVal(when {
                                // Whole numbers: multiplied up, rounding like × from 37! on.
                                intVal != null && intVal in 0..MAX_FACTORIAL -> factorial(intVal.toLong())
                                // Fractions: x! = Γ(x + 1), e.g. 0.5! = √π / 2.
                                intVal == null && a.v.abs() <= BigDecimal(MAX_FACTORIAL) -> gammaFactorial(a.v)
                                else -> throw ArithmeticException("Invalid factorial")
                            }))
                        }
                        '%' -> {
                            // Divide by 100, flag as percent for consumer-style + and -
                            val percent = rounding { a.v.divide(HUNDRED, it) }
                            stack.addLast(SVal(percent, pct = true, unknownBelow = unknownAfterScaling(percent, a)))
                        }
                        else -> throw ArithmeticException("Unknown operator")
                    }
                }
                else -> {}
            }
        }
        if (stack.size != 1) throw ArithmeticException("Malformed expression")
        unknownBelow = stack.last().unknownBelow
        return stack.last().v
    }

    /**
     * a + b, exact when the aligned coefficients fit in [MAX_EXACT_DIGITS], otherwise rounded to
     * DECIMAL128 as before exact addition existed. The check runs before any scale alignment,
     * and BigDecimal's rounded add skips the alignment when one operand is far below the other's
     * precision, so neither path allocates a huge coefficient. Only + and − are exact; ×, ÷, ^,
     * √ and ! still round to DECIMAL128, so the calculator is not exact or symbolic arithmetic.
     */
    private fun checkedExactAdd(a: BigDecimal, b: BigDecimal): BigDecimal {
        // A zero operand needs no alignment; skip it so a zero with an extreme scale is harmless.
        if (a.signum() == 0) return b
        if (b.signum() == 0) return a
        // BigDecimal.add rescales the operand with the smaller scale up to the larger scale,
        // multiplying its coefficient by 10^(scale difference). Compute the resulting digit
        // counts in Long (scale differences can exceed Int range) before doing any of that.
        val targetScale = maxOf(a.scale(), b.scale()).toLong()
        val alignedDigits = maxOf(
            a.precision() + (targetScale - a.scale()),
            b.precision() + (targetScale - b.scale())
        )
        // Too far apart to add exactly (1 + 10^-5000): the rounded sum is the displayed answer anyway.
        if (alignedDigits > MAX_EXACT_DIGITS) return rounding { a.add(b, it) }
        return a.add(b)
    }

    /** Length of [value].toPlainString(), computed without building the string. */
    private fun plainLength(value: BigDecimal): Long {
        val sign = if (value.signum() < 0) 1L else 0L
        val precision = value.precision().toLong()
        val scale = value.scale().toLong()
        if (scale <= 0) return sign + precision - scale // digits followed by -scale zeros
        val integerDigits = (precision - scale).coerceAtLeast(1) // "0" when |value| < 1
        return sign + integerDigits + 1 + scale // integer part, '.', fraction digits
    }

    /**
     * A full-precision result as stored in history: plain when reasonably short, otherwise
     * the exact scientific form (1E+999) so saved state stays small. Only a result with more
     * than [MAX_HISTORY_RESULT_LENGTH] significant digits (possible from exact additions) is
     * rounded to fit.
     */
    private fun compactForHistory(res: String): String {
        if (res.length <= MAX_HISTORY_RESULT_LENGTH) return res
        val value = try { BigDecimal(res).stripTrailingZeros() } catch (_: NumberFormatException) { return res }
        val scientific = value.toString()
        if (scientific.length <= MAX_HISTORY_RESULT_LENGTH) return scientific
        return value.round(MathContext(MAX_HISTORY_RESULT_LENGTH - 20, RoundingMode.HALF_UP))
            .stripTrailingZeros().toString()
    }

    private fun bigSqrt(a: BigDecimal): BigDecimal {
        if (a.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return a.sqrt(MC)
        }
        // Newton's method for API < 33. Seed it from the decimal magnitude instead of a.toDouble(),
        // which overflows to Infinity above ~1E+308 and underflows to 0 below ~1E-324.
        // Write a = m × 10^e with e even and 1 ≤ m < 100, so √a ≈ √m × 10^(e/2).
        val exponent = a.precision() - a.scale() - 1 // a = d.ddd × 10^exponent
        val evenExponent = if (exponent % 2 == 0) exponent else exponent - 1 // floor to even
        val mantissa = a.scaleByPowerOfTen(-evenExponent)
        var x = BigDecimal.valueOf(Math.sqrt(mantissa.toDouble())).scaleByPowerOfTen(evenExponent / 2)
        val two = BigDecimal(2)
        repeat(3) {
            x = a.divide(x, MC).add(x, MC).divide(two, MC)
        }
        return x
    }

    /**
     * [base]^[exponent] for an exponent that isn't a small integer (0.5, 1.5, 100001). Computed in
     * Double when base and result fit; otherwise through logarithms, so (10^400)^0.5 = 1E+200
     * instead of overflowing on base.toDouble() = Infinity, and 2^5000.5 gets an answer.
     */
    private fun nonExactPow(base: BigDecimal, exponent: BigDecimal): BigDecimal {
        val integerExponent = exponent.signum() == 0 || exponent.stripTrailingZeros().scale() <= 0
        // A negative number has no real root: (−8)^0.5 is invalid, not out of range.
        if (base.signum() < 0 && !integerExponent) throw ArithmeticException("Negative base with fractional exponent")
        if (base.signum() == 0) {
            if (exponent.signum() < 0) throw ArithmeticException("Division by zero")
            return BigDecimal.ZERO
        }
        rounded = true // through Double: about 16 digits at most
        val dBase = base.toDouble()
        val dExponent = exponent.toDouble()
        val dResult = Math.pow(dBase, dExponent)
        if (dBase.isFinite() && dBase != 0.0 && dResult.isFinite() && dResult != 0.0) {
            return BigDecimal.valueOf(dResult)
        }
        // Outside Double's range: |base|^exponent = 10^(exponent × log10|base|), with log10 taken
        // from the decimal magnitude (|base| = m × 10^e, 1 ≤ m < 10) so it never overflows.
        val magnitude = base.abs()
        val e = magnitude.precision() - magnitude.scale() - 1
        val log10Base = e + Math.log10(magnitude.scaleByPowerOfTen(-e).toDouble())
        val log10Result = dExponent * log10Base
        if (!log10Result.isFinite() || Math.abs(log10Result) > MAX_RESULT_PLAIN_LENGTH) {
            throw ArithmeticException(RANGE_LIMIT_MESSAGE)
        }
        val wholePart = Math.floor(log10Result)
        // The logarithm's rounding error grows with its size: at |log10Result| up to the result
        // limit (4200) about 12 significant digits are right, so don't claim more.
        val result = BigDecimal.valueOf(Math.pow(10.0, log10Result - wholePart))
            .round(MathContext(12, RoundingMode.HALF_UP))
            .scaleByPowerOfTen(wholePart.toInt())
        // Only an integer exponent reaches here with a negative base; an odd one keeps the sign.
        val oddExponent = integerExponent && exponent.toBigInteger().testBit(0)
        return if (base.signum() < 0 && oddExponent) result.negate() else result
    }

    /**
     * x! = Γ(x + 1) for a non-integer x, by the Lanczos approximation (g = 7, 9 terms) and, below
     * 1/2, the reflection formula Γ(z)Γ(1 − z) = π / sin(πz). That's good to about 15 digits, so
     * the result is rounded to 15 rather than showing digits it doesn't know.
     */
    private fun gammaFactorial(x: BigDecimal): BigDecimal {
        approximate = true
        val g = gamma(x.toDouble() + 1.0)
        if (!g.isFinite()) throw ArithmeticException("Invalid factorial")
        return BigDecimal(g).round(MathContext(15, RoundingMode.HALF_EVEN))
    }

    /** Set while evaluating when a factorial of a fraction was used: the result is good to 15 digits. */
    private var approximate = false

    /**
     * Set while evaluating when a step dropped digits (DECIMAL128 rounding, a √, ln, log or trig,
     * a power through Double), so a long whole result's zeros at the end may not be exact (#155).
     */
    private var rounded = false

    /** [SVal.unknownBelow] of the last result. Reset by [evaluate]. */
    private var unknownBelow = ALL_KNOWN

    private val MC_EXACT = MathContext(MC.precision, RoundingMode.UNNECESSARY)

    /** Digits before the point: 3 for 123.45, 37 for 1.329E+36. */
    private fun wholeDigits(value: BigDecimal): Int = value.precision() - value.scale()

    /**
     * [value] is in E notation with zeros at the end that may stand for unknown digits: "=" only
     * gives rounded results that way (#155). One digit then zeros (1E+999) is a power of ten times
     * a digit, exact, and doesn't count.
     */
    private fun endsInUnknownZeros(value: BigDecimal): Boolean =
        value.scale() < 0 && value.precision() > 1

    /** [value] has the form "=" gives a rounded whole result in (#155): 1.329…0345E+36. */
    private fun isRoundedENotation(value: BigDecimal): Boolean =
        endsInUnknownZeros(value) && wholeDigits(value) > MC.precision

    /**
     * [value] has the form "=" gives a fraction in that was rounded to 30 digits, fewer than its
     * whole part has: 1.42857142857142857142857142857E+32 for 10^33÷7. Its last digits can be
     * zeros, which aren't written, so a few less than 30 count too; 1.5E+31 is exact.
     */
    private fun isRoundedFraction(value: BigDecimal): Boolean =
        endsInUnknownZeros(value) && value.precision() in RESULT_PRECISION.precision - 4..RESULT_PRECISION.precision &&
            wholeDigits(value) in RESULT_PRECISION.precision + 1..MC.precision

    /**
     * [op] to DECIMAL128 ([MC]). It's tried first without rounding, which throws when digits
     * would be lost; then [rounded] is set and it's done again, rounded.
     */
    private inline fun rounding(op: (MathContext) -> BigDecimal): BigDecimal =
        try {
            op(MC_EXACT)
        } catch (_: ArithmeticException) {
            rounded = true
            op(MC)
        }

    private fun gamma(z: Double): Double {
        if (z < 0.5) return Math.PI / (Math.sin(Math.PI * z) * gamma(1.0 - z))
        val zz = z - 1.0
        var sum = LANCZOS[0]
        for (k in 1 until LANCZOS.size) sum += LANCZOS[k] / (zz + k)
        val t = zz + LANCZOS_G + 0.5
        return Math.sqrt(2 * Math.PI) * Math.pow(t, zz + 0.5) * Math.exp(-t) * sum
    }

    /**
     * sin, cos or tan ([which] = S, C, T) of [x] in the current unit ([degrees]). The angle is
     * first reduced to x = k·90° + r (or k·π/2 + r) with exact arithmetic, so a multiple of 90°
     * gives an exact 0 or ±1 (sin 180° = 0, not 1E-50) and tan 90° is an error, not a huge number;
     * the series then only sees |r| ≤ 45°.
     */
    private fun trig(x: BigDecimal, which: Char): BigDecimal {
        if (x.abs() > MAX_TRIG_ARGUMENT) throw ArithmeticException("Angle out of range")
        val quarter = if (degrees) NINETY else HALF_PI
        val k = x.divide(quarter, 0, RoundingMode.HALF_EVEN)
        val rest = x.subtract(quarter.multiply(k))
        val r = if (degrees) rest.multiply(PI, LN_MC).divide(ONE_EIGHTY, LN_MC) else rest
        val s = if (r.signum() == 0) BigDecimal.ZERO else sinSeries(r)
        val c = if (r.signum() == 0) BigDecimal.ONE else cosSeries(r)
        // sin(k·90° + r) and cos(k·90° + r) for k mod 4 = 0, 1, 2, 3.
        val quadrant = k.toBigInteger().mod(java.math.BigInteger.valueOf(4)).toInt()
        val sin = when (quadrant) { 0 -> s; 1 -> c; 2 -> s.negate(); else -> c.negate() }
        val cos = when (quadrant) { 0 -> c; 1 -> s.negate(); 2 -> c.negate(); else -> s }
        return when (which) {
            'S' -> sin
            'C' -> cos
            else -> {
                if (cos.signum() == 0) throw ArithmeticException("Invalid tangent")
                sin.divide(cos, LN_MC)
            }
        }
    }

    /** ln x to [LN_MC], for x > 0: x = m·10^k with 1 ≤ m < 10, so ln x = ln m + k·ln 10. */
    private fun bigLn(x: BigDecimal): BigDecimal {
        if (x.signum() <= 0) throw ArithmeticException("Invalid logarithm")
        val k = x.precision() - x.scale() - 1
        val m = x.scaleByPowerOfTen(-k)
        return lnNear(m).add(LN10.multiply(BigDecimal(k), LN_MC), LN_MC)
    }

    /** log₁₀ x; exact for powers of ten (log 1000 = 3), otherwise ln x / ln 10. */
    private fun bigLog10(x: BigDecimal): BigDecimal {
        if (x.signum() <= 0) throw ArithmeticException("Invalid logarithm")
        val stripped = x.stripTrailingZeros()
        if (stripped.unscaledValue() == java.math.BigInteger.ONE) return BigDecimal(-stripped.scale())
        return bigLn(x).divide(LN10, LN_MC)
    }

    /**
     * n! multiplied up with the same rounding as ×, so it agrees with the calculator's own
     * products (n! − n × (n−1)! and 40! × 1 − 40! are 0). From 37! on that's not the exact value:
     * exact factorials mixed with rounded products left differences such as 5728000000000.
     */
    private fun factorial(n: Long): BigDecimal {
        var result = BigDecimal.ONE
        for (i in 2..n) result = rounding { result.multiply(BigDecimal(i), it) }
        return result
    }
}
