package com.vagujhelyigergely.calculatorm3.ai

import com.vagujhelyigergely.calculatorm3.CalculatorViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Answers to plain arithmetic, checked by the calculator ([SolverPrompts.checkedByCalculator]). */
class CalculatorCheckTest {

    private val calculator = CalculatorViewModel()

    private fun check(raw: String, typed: String = "") =
        SolverPrompts.checkedByCalculator(SolverPrompts.parseSteps(raw, typed)!!, typed, calculator::evaluateStandalone)

    private fun value(problem: String) =
        SolverPrompts.plainArithmetic(problem)?.let(calculator::evaluateStandalone)

    @Test
    fun `a slip in the working is replaced by the calculator's result`() {
        // Gemma 4 E2B on a Note 9, handwritten 96-48 at the Fast setting.
        val solved = check(
            "Problem: Solve the subtraction problem 96 - 48.\n1. Set up the subtraction: \$96 - 48\$\n" +
                "2. Subtract the ones digits: \$6 - 8\$\n" +
                "3. Borrow from the tens digit: \$16 - 8 = 8\$, and \$9\$ becomes \$8\$.\n" +
                "4. Subtract the remaining tens digits: \$8 - 4 = 4\$.\nAnswer: 4"
        )
        assertEquals("48", solved.usableAnswer)
        assertEquals("48", solved.calculated)
        assertEquals("48", solved.shownAnswer)
        assertEquals("4", solved.answer)
    }

    @Test
    fun `a right answer is offered though the working seemed to disagree`() {
        // LiteRT-LM 0.21.0 on a Note 9: the last "=" in the working is about the tens only.
        val raw = "Problem: Solve the subtraction problem \$100 - 37\$.\n1. Set up the subtraction: \$100 - 37\$.\n" +
            "2. Subtract the ones place: \$10 - 7 = 3\$.\n3. Subtract the tens place: \$9 - 3 = 6\$.\nAnswer: 63"
        assertEquals("", SolverPrompts.parseSteps(raw, "")!!.usableAnswer)
        assertEquals("63", check(raw).usableAnswer)
        assertNull(check(raw).calculated)
    }

    @Test
    fun `problems as the model writes them are read as arithmetic`() {
        assertEquals("12", value("Solve the addition problem \$7+5\$."))
        assertEquals("48", value("Solve the multiplication problem \$8 \\times 6\$."))
        assertEquals("23", value("5 x 4 + 3"))
        assertEquals("19", value("12+7="))
        assertEquals("4", value("Find the value of \$\\sqrt{16}\$"))
        assertEquals("4", value("Solve the math problem \$8 \\div 2\$."))
        assertEquals("0.25", value("Solve the equation \$1 \\div 4 = \$".replace("the equation ", "")))
        assertEquals("63", value("What is 100 − 37?"))
        assertEquals("1.25", value("\$\\frac{1}{2} + \\frac{3}{4}\$"))
        assertEquals("1239", value("1,234 + 5"))
        assertEquals("32", value("2^{5}"))
    }

    @Test
    fun `anything that isn't clearly one sum is left alone`() {
        for (problem in listOf("3x + 5 = 20", "What is 15% of 80?", "Double 3 + 4", "Add 5 to 3 + 4", "1 1/4 + 2",
            "6 ÷ 2(1 + 2)", "-3^2", "2^3^2", "2**3", "100 + 5%", "1,5 + 2", "4 + 5 = 9", "Ann has 3 pens", "42", "")) {
            assertNull(problem, value(problem))
        }
    }

    @Test
    fun `other kinds of answer are left as they were`() {
        for (raw in listOf("Problem: 1/2 + 3/4\nAnswer: 5/4", "Problem: 1/5\nAnswer: 20%",
            "Problem: 10 ÷ 3\nAnswer: 3.3", "Problem: 3x = 15\nAnswer: x = 5")) {
            assertEquals(raw, SolverPrompts.parseSteps(raw, ""), check(raw))
        }
        assertEquals("3.33", check("Problem: 10 ÷ 3\nAnswer: 3.33").usableAnswer)
        assertNull(check("Problem: 10 ÷ 3\nAnswer: 3.33").calculated)
    }

    @Test
    fun `typed text decides what the problem is, not the model's restatement`() {
        // A word problem restated as a sum the model may have got wrong.
        assertNull(check("Problem: 3 + 4\nAnswer: 12", typed = "Ann buys 3 packs of 4 pens. How many pens?").calculated)
        assertEquals("48", check("Problem: 96 - 43\nAnswer: 53", typed = "96-48").calculated)
    }
}
