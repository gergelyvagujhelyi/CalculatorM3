package com.vagujhelyigergely.calculatorm3

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FormattingTest {

    // ── formatExpression ────────────────────────────────────────────

    @Test
    fun `separators added to 4+ digit integers`() {
        assertEquals("1,234", formatExpression("1234"))
        assertEquals("12,345", formatExpression("12345"))
        assertEquals("123,456", formatExpression("123456"))
        assertEquals("1,234,567", formatExpression("1234567"))
        assertEquals("1,234,567,890", formatExpression("1234567890"))
    }

    @Test
    fun `no separator for 3 or fewer digits`() {
        assertEquals("0", formatExpression("0"))
        assertEquals("1", formatExpression("1"))
        assertEquals("12", formatExpression("12"))
        assertEquals("123", formatExpression("123"))
    }

    @Test
    fun `separators only in integer part of decimals`() {
        assertEquals("1,234.56", formatExpression("1234.56"))
        assertEquals("1,000.5", formatExpression("1000.5"))
        assertEquals("1.23456", formatExpression("1.23456"))
        assertEquals("0.123456", formatExpression("0.123456"))
    }

    @Test
    fun `operator spacing preserved with separators`() {
        assertEquals("12,345 + 67,890", formatExpression("12345+67890"))
        assertEquals("1,000 × 2,000", formatExpression("1000×2000"))
        assertEquals("1,000 ÷ 500", formatExpression("1000÷500"))
        assertEquals("1,000 − 500", formatExpression("1000−500"))
    }

    @Test
    fun `no spacing for operator at position 0`() {
        assertEquals("+5,000", formatExpression("+5000"))
        assertEquals("×1,234", formatExpression("×1234"))
    }

    @Test
    fun `ascii minus from negate not spaced`() {
        assertEquals("-12,345", formatExpression("-12345"))
        assertEquals("5 + -1,000", formatExpression("5+-1000"))
    }

    @Test
    fun `E notation passed through without separators`() {
        assertEquals("1E+30", formatExpression("1E+30"))
        assertEquals("1.23E+30", formatExpression("1.23E+30"))
        assertEquals("369.7E+195", formatExpression("369.7E+195"))
        assertEquals("5E-3", formatExpression("5E-3"))
    }

    @Test
    fun `special characters pass through`() {
        assertEquals("√(12,345)", formatExpression("√(12345)"))
        assertEquals("π", formatExpression("π"))
        assertEquals("12,345!", formatExpression("12345!"))
        assertEquals("1,000%", formatExpression("1000%"))
        assertEquals("2,000^3", formatExpression("2000^3"))
    }

    @Test
    fun `empty and dot-start strings`() {
        assertEquals("", formatExpression(""))
        assertEquals(".", formatExpression("."))
        assertEquals(".5", formatExpression(".5"))
        assertEquals(".12345", formatExpression(".12345"))
    }

    @Test
    fun `history strings formatted correctly`() {
        assertEquals("1,000 + 2,000 =", formatExpression("1000+2000 ="))
        assertEquals("12,345 =", formatExpression("12345 ="))
    }

    // ── formatResultNumber ──────────────────────────────────────────

    @Test
    fun `result separators for large numbers`() {
        assertEquals("1,234", formatResultNumber("1234"))
        assertEquals("12,345", formatResultNumber("12345"))
        assertEquals("1,234,567", formatResultNumber("1234567"))
    }

    @Test
    fun `result no separator for small numbers`() {
        assertEquals("0", formatResultNumber("0"))
        assertEquals("123", formatResultNumber("123"))
        assertEquals("999", formatResultNumber("999"))
    }

    @Test
    fun `result handles decimals`() {
        assertEquals("1,000.5", formatResultNumber("1000.5"))
        assertEquals("1,234.5678", formatResultNumber("1234.5678"))
    }

    @Test
    fun `result handles negatives`() {
        assertEquals("-1,234", formatResultNumber("-1234"))
        assertEquals("-1,000.5", formatResultNumber("-1000.5"))
    }

    @Test
    fun `result skips E notation`() {
        assertEquals("1.23E+30", formatResultNumber("1.23E+30"))
        assertEquals("1e10", formatResultNumber("1e10"))
    }

    @Test
    fun `result skips errors and empty`() {
        assertEquals("Error: divisionByZero", formatResultNumber("Error: divisionByZero"))
        assertEquals("", formatResultNumber(""))
    }

    // ── Cursor mapping round-trips ──────────────────────────────────

    @Test
    fun `cursor round-trip simple number`() {
        assertCursorRoundTrip("12345")
    }

    @Test
    fun `cursor round-trip expression with operators`() {
        assertCursorRoundTrip("12345+67890")
    }

    @Test
    fun `cursor round-trip decimal number`() {
        assertCursorRoundTrip("1234.5678")
    }

    @Test
    fun `cursor round-trip negative number`() {
        assertCursorRoundTrip("-12345")
    }

    @Test
    fun `cursor round-trip small number`() {
        assertCursorRoundTrip("123")
    }

    @Test
    fun `cursor round-trip with special chars`() {
        assertCursorRoundTrip("√(12345)")
    }

    @Test
    fun `cursor round-trip complex expression`() {
        assertCursorRoundTrip("12345+67890×100")
    }

    @Test
    fun `cursor round-trip empty string`() {
        assertCursorRoundTrip("")
    }

    // ── Cursor mapping specific positions ────────────────────────────

    @Test
    fun `cursor at end maps to formatted length`() {
        // "12,345" has length 6
        assertEquals(6, mapCursorToFormatted("12345", 5))
    }

    @Test
    fun `cursor before separator maps correctly`() {
        // raw "12345" → formatted "12,345"
        // raw pos 2 (between '2' and '3') → formatted pos 2 (before ',')
        assertEquals(2, mapCursorToFormatted("12345", 2))
    }

    @Test
    fun `tap on separator maps to before next digit`() {
        // formatted "12,345" pos 3 (after ',') → raw pos 2 (before '3')
        assertEquals(2, mapCursorFromFormatted("12345", 3))
    }

    @Test
    fun `cursor at position 0`() {
        assertEquals(0, mapCursorToFormatted("12345", 0))
        assertEquals(0, mapCursorFromFormatted("12345", 0))
    }

    @Test
    fun `operator at position 0 counts as 1 char`() {
        assertEquals(1, mapCursorToFormatted("+5000", 1))
    }

    @Test
    fun `operator at non-zero position counts as 3 chars`() {
        // "5" = 1 char, "+" = 3 chars (" + "), total = 4
        assertEquals(4, mapCursorToFormatted("5+3", 2))
    }

    // ── Helper ──────────────────────────────────────────────────────

    private fun assertCursorRoundTrip(raw: String) {
        for (pos in 0..raw.length) {
            val formatted = mapCursorToFormatted(raw, pos)
            val back = mapCursorFromFormatted(raw, formatted)
            assertEquals("Round-trip failed for \"$raw\" at pos=$pos", pos, back)
        }
    }

    // ── Separators of the phone's language and region (#184) ────────

    private val german = NumberSeparators(decimal = ',', grouping = '.')

    @Test
    fun `German separators in expressions`() {
        assertEquals("1.234,56 + 7", formatExpression("1234.56+7", german))
        assertEquals("1.234.567", formatExpression("1234567", german))
        assertEquals("0,", formatExpression("0.", german))
        assertEquals(",", formatExpression(".", german))
        assertEquals(",5", formatExpression(".5", german))
        assertEquals("1,5E+31", formatExpression("1.5E+31", german))
    }

    @Test
    fun `German separators in results`() {
        assertEquals("0,125", formatResultNumber("0.125", german))
        assertEquals("-1.234,5678", formatResultNumber("-1234.5678", german))
        assertEquals("1,5E+31", formatResultNumber("1.5E+31", german))
        assertEquals("Error", formatResultNumber("Error", german))
    }

    @Test
    fun `cursor mapping holds for every separator`() {
        val raw = "1234567.89+1234×.5"
        val german = formatExpression(raw, german)
        assertEquals(formatExpression(raw).length, german.length)
        for (cursor in 0..raw.length) {
            assertEquals(cursor, mapCursorFromFormatted(raw, mapCursorToFormatted(raw, cursor)))
        }
        assertEquals("1.234.567,", german.substring(0, mapCursorToFormatted(raw, 8)))
    }

    @Test
    fun `separators follow the region`() {
        assertEquals(NumberSeparators.ENGLISH, NumberSeparators.of(Locale.US))
        assertEquals(german, NumberSeparators.of(Locale.GERMANY))
        assertEquals('.', NumberSeparators.of(Locale.forLanguageTag("de-CH")).decimal)
        assertEquals(',', NumberSeparators.of(Locale.forLanguageTag("hu-HU")).decimal)
        assertEquals(german, NumberSeparators.of(Locale.forLanguageTag("en-DE")))
    }

    @Test
    fun `Arabic decimal sign falls back to English`() {
        assertEquals(NumberSeparators.ENGLISH, NumberSeparators.of(decimal = '٫', grouping = '٬'))
    }

    // ── Numbers typed for the AI ────────────────────────────────────

    private val hungarian = NumberSeparators(decimal = ',', grouping = '\u00A0')

    @Test
    fun `typed German numbers become plain`() {
        assertEquals("1234.5", german.toPlain("1.234,5"))
        assertEquals("1234+1", german.toPlain("1.234+1"))
        assertEquals("1234567.89 × 2", german.toPlain("1.234.567,89 × 2"))
        assertEquals("2.5+1", german.toPlain("2,5+1"))
        assertEquals("4 Hefte zu je 2.50, bitte.", german.toPlain("4 Hefte zu je 2,50, bitte."))
        assertEquals("Es kostet 1234.50.", german.toPlain("Es kostet 1.234,50."))
    }

    @Test
    fun `typed text that is not clearly one number stays`() {
        for (text in listOf("3,5,7", "3, 5, 7", "24.12.2026", "1,234.5", "0.125", "2.5", "12.3456", "1,234,567", "x = 5")) {
            assertEquals(text, german.toPlain(text))
        }
    }

    @Test
    fun `a point is not a thousands separator where spaces are`() {
        assertEquals("1.234", hungarian.toPlain("1.234"))
        assertEquals("1.234", hungarian.toPlain("1,234"))
    }

    @Test
    fun `English typed text stays`() {
        for (text in listOf("1,234.5", "2,5", "1.234")) assertEquals(text, NumberSeparators.ENGLISH.toPlain(text))
    }

    @Test
    fun `typed German numbers reach the calculator right`() {
        val vm = CalculatorViewModel()
        assertEquals("1235", vm.evaluateStandalone(german.toPlain("1.234+1")))
        assertEquals("3.5", vm.evaluateStandalone(german.toPlain("2,5+1")))
        assertEquals(null, vm.evaluateStandalone(german.toPlain("3,5,7+1")))
    }

    // ── The AI's answer ─────────────────────────────────────────────

    @Test
    fun `a single number answer is localized`() {
        assertEquals("0,25", german.localizeAnswer("0.25"))
        assertEquals("1.234,5", german.localizeAnswer("1,234.5"))
        assertEquals("1.500", german.localizeAnswer("**1,500**"))
        assertEquals("x = -2,5", german.localizeAnswer("\$x = -2.5\$"))
        assertEquals("12,5%", german.localizeAnswer("12.5\\%"))
        assertEquals("1\u00A0234,5", hungarian.localizeAnswer("1,234.5"))
    }

    @Test
    fun `any other answer stays as the AI wrote it`() {
        for (answer in listOf("**42**", "x = 5", "\\frac{1}{2}", "0.5 or 1/2", "2.5 km", "0,5", "3, 5", "1.5E+31", "")) {
            assertEquals(answer, german.localizeAnswer(answer))
        }
        assertEquals("1,234.5", NumberSeparators.ENGLISH.localizeAnswer("1,234.5"))
    }
}
