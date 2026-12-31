package com.vagujhelyigergely.calculatorm3

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * The decimal sign and thousands separator numbers are shown with (#184): 1,234.56 in English,
 * 1.234,56 in German. Only for display: expressions, results and history always hold a plain '.'
 * and no thousands separators. Each is one character, which the cursor mapping relies on.
 */
internal data class NumberSeparators(val decimal: Char, val grouping: Char) {

    /** [value] with this decimal sign and no thousands separators. */
    fun withDecimalSign(value: String): String = value.replace('.', decimal)

    /**
     * [text] someone typed, with its numbers rewritten the plain way ("1234.5"), for the calculator
     * and the AI, which both read a point as the decimal sign. Changes only what can be read one
     * way with these separators: "2,5" is 2.5 and, where points group thousands, "1.234,5" is
     * 1234.5 and "1.234" is 1234. Left as typed: lists ("3,5,7", "3, 5"), dates ("24.12.2026"),
     * English numbers ("1,234.5") and "0.125".
     */
    fun toPlain(text: String): String {
        if (decimal != ',') return text
        return separatedNumber.replace(text) { match ->
            val typed = match.value
            when {
                grouping == '.' && pointGrouped.matches(typed) -> typed.replace(".", "").replace(',', '.')
                decimalComma.matches(typed) -> typed.replace(',', '.')
                else -> typed
            }
        }
    }

    /**
     * [text] has a number that means something else in English: "1,234" (1.234, not 1234) or,
     * where points group thousands, "1.234" and "1.234,5". Not "2,5" or "0,125", which can only
     * be a decimal comma.
     */
    fun differsFromEnglish(text: String): Boolean = decimal == ',' &&
        separatedNumber.findAll(text).any { englishThousands.matches(it.value) || (grouping == '.' && pointGrouped.matches(it.value)) }

    /**
     * An AI [answer] shown with these separators, if it is a single number, also as "x = 2.5",
     * a percentage or in bold or $…$. The AI writes numbers the English way. Anything else (a
     * fraction, a unit, two solutions) is returned as it is.
     */
    fun localizeAnswer(answer: String): String {
        if (this == ENGLISH) return answer
        val match = numberAnswer.matchEntire(answer.trim()) ?: return answer
        val (variable, number, percent) = match.destructured
        // A whole number without separators looks the same everywhere: keep its markup.
        if (number.none { it == ',' || it == '.' }) return answer
        val localized = buildString {
            for (c in number) append(when (c) { ',' -> grouping; '.' -> decimal; else -> c })
        }
        return variable + localized + if (percent.isEmpty()) "" else "%"
    }

    companion object {
        /** Digits joined by single points or commas, as one piece: "1.234,5", "24.12.2026", "3,5,7". */
        private val separatedNumber = Regex("(?<![\\d.,])\\d+(?:[.,]\\d+)+")
        private val pointGrouped = Regex("[1-9]\\d{0,2}(?:\\.\\d{3})+(?:,\\d+)?")
        private val englishThousands = Regex("[1-9]\\d{0,2},\\d{3}")
        private val decimalComma = Regex("\\d+,\\d+")

        /** One English number and at most a variable before it and a percent sign after it. */
        private val numberAnswer = Regex(
            "(?:\\$|\\*\\*)?\\s*([a-zA-Z]\\s*=\\s*)?([-−]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?)" +
                "\\s*(\\\\?%)?\\s*(?:\\$|\\*\\*)?\\.?"
        )

        val ENGLISH = NumberSeparators(decimal = '.', grouping = ',')

        fun of(locale: Locale): NumberSeparators {
            val symbols = DecimalFormatSymbols.getInstance(locale)
            return of(symbols.decimalSeparator, symbols.groupingSeparator)
        }

        /**
         * English for a decimal sign other than point and comma (the Arabic ٫): it belongs with
         * Arabic digits, and the calculator shows 0-9.
         */
        fun of(decimal: Char, grouping: Char): NumberSeparators =
            if ((decimal == '.' || decimal == ',') && grouping != decimal) NumberSeparators(decimal, grouping)
            else ENGLISH
    }
}

/** The separators of the language and region the app is shown in. */
@Composable
internal fun numberSeparators(): NumberSeparators {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberSeparators.of(locale) }
}
