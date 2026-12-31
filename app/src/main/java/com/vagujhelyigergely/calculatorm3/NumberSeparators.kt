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

    companion object {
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
