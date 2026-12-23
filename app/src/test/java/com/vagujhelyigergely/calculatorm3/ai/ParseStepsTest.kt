package com.vagujhelyigergely.calculatorm3.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading a typed problem's step-by-step reply ([SolverPrompts.parseSteps]). */
class ParseStepsTest {

    private fun parse(raw: String, typed: String = "typed") = SolverPrompts.parseSteps(raw, typed)

    @Test
    fun `a reply in the requested shape is split into problem, steps and answer`() {
        val solved = parse(
            """
            Problem: What is 15% of 80?
            1. 15% = 0.15
            2. 0.15 × 80 = 12
            Answer: 12
            """.trimIndent()
        )!!
        assertEquals("What is 15% of 80?", solved.problem)
        assertEquals("1. 15% = 0.15\n2. 0.15 × 80 = 12", solved.steps)
        assertEquals("12", solved.answer)
        assertEquals("12", solved.usableAnswer)
    }

    @Test
    fun `an equation's one solution is offered as its number`() {
        val solved = parse("Problem: 3x + 5 = 20\n1. 3x = 15\n2. x = 5\nAnswer: x = 5")!!
        assertEquals("x = 5", solved.answer)
        assertEquals("5", solved.usableAnswer)
        assertEquals("-2.5", parse("Problem: p\nAnswer: \$y = -2.5\$")!!.usableAnswer)
        // It must still agree with the working.
        assertEquals("", parse("Problem: p\n1. x = 5\nAnswer: x = 6")!!.usableAnswer)
    }

    @Test
    fun `several solutions, fractions and other letters are not offered`() {
        for (answer in listOf("x = 2 or x = -2", "x = 1/2 or x = 3", "x = 2, x = -2", "x = 3, y = 4", "x = 5/4",
            "x = 2y", "x = ±2", "x = 5 cm", "e = 5")) {
            assertEquals(answer, "", parse("Problem: p\nAnswer: $answer")!!.usableAnswer)
        }
    }

    @Test
    fun `fractions and units are not numbers to Use`() {
        assertEquals("", parse("Problem: 1/2 + 3/4\n1. 2/4 + 3/4 = 5/4\nAnswer: 5/4")!!.usableAnswer)
        assertEquals("", parse("Problem: speed\n1. 120 / 2 = 60\nAnswer: 60 km/h")!!.usableAnswer)
        assertEquals("", parse("Problem: half\nAnswer: \\frac{1}{2}")!!.usableAnswer)
    }

    @Test
    fun `an answer that contradicts the working is not offered for Use`() {
        // The #116 slip: the working says 0.25, the final line 25.
        assertEquals("", parse("Problem: 1 ÷ 4\n1. 1 ÷ 4 = 0.25\nAnswer: 25")!!.usableAnswer)
    }

    @Test
    fun `markdown and LaTeX around the labels and the answer are tolerated`() {
        val solved = parse("**Problem:** 7 × 6\n1. 7 × 6 = 42\n**Answer:** \$\\boxed{42}\$")!!
        assertEquals("7 × 6", solved.problem)
        assertEquals("42", solved.usableAnswer)
        assertEquals("42", parse("Problem: 6 × 7\nFinal answer: 42")!!.usableAnswer)
        assertEquals("42", parse("## Problem: 6 × 7\n**Answer: 42**")!!.answer)
    }

    @Test
    fun `a times star in the maths is kept`() {
        val solved = parse("**Problem:** 5*4+3\n1. 5*4 = 20\n2. 20 + 3 = 23\n**Answer:** 23")!!
        assertEquals("5*4+3", solved.problem)
        assertEquals("23", solved.usableAnswer)
    }

    @Test
    fun `exponent notation is a number, not a letter`() {
        assertEquals("1.5E+3", parse("Problem: big\n1. 1500 = 1.5E+3\nAnswer: 1.5E+3")!!.usableAnswer)
    }

    @Test
    fun `without a Problem line the typed text is the problem`() {
        val solved = parse("1. 2 + 2 = 4\nAnswer: 4", typed = "  2 + 2  ")!!
        assertEquals("2 + 2", solved.problem)
        assertEquals("1. 2 + 2 = 4", solved.steps)
    }

    @Test
    fun `without an Answer line there is nothing to show as the answer`() {
        assertNull(parse("Problem: 2 + 2\n1. 2 + 2 = 4"))
        assertNull(parse("Problem: 2 + 2\nAnswer:"))
    }

    @Test
    fun `the last Answer line wins`() {
        val solved = parse("Problem: p\nAnswer: 3\n1. actually 2 + 2 = 4\nAnswer: 4")!!
        assertEquals("4", solved.answer)
        assertEquals("Answer: 3\n1. actually 2 + 2 = 4", solved.steps)
    }

    @Test
    fun `a restated picture prompt is dropped from the problem`() {
        assertEquals("5*4+3", parse("Problem: Solve the handwritten math problem 5*4+3\nAnswer: 23")!!.problem)
        assertEquals("\$7+5\$", parse("Problem: Solve the math problem \$7+5\$\nAnswer: 12")!!.problem)
        assertEquals("Solve for x: 3x = 15", parse("Problem: Solve for x: 3x = 15\nAnswer: x = 5")!!.problem)
    }

    @Test
    fun `the same value written two ways offers its plain number`() {
        // Seen on a photo of 1 ÷ 4 with the step prompt.
        assertEquals("0.25", parse("Problem: 1 ÷ 4\n1. 1 ÷ 4 = 0.25\nAnswer: \$\\frac{1}{4}\$ or 0.25")!!.usableAnswer)
        assertEquals("1.25", parse("Problem: 5/4\n1. 5 ÷ 4 = 1.25\nAnswer: 5/4 or 1.25")!!.usableAnswer)
    }

    @Test
    fun `alternatives that aren't one plain number offer nothing`() {
        assertEquals("", parse("Problem: p\nAnswer: 4 or 5")!!.usableAnswer)
        assertEquals("", parse("Problem: x^2 = 4\nAnswer: x = 2 or x = -2")!!.usableAnswer)
        assertEquals("", parse("Problem: p\nAnswer: 5/4 or 1 1/4")!!.usableAnswer)
        // The plain one must still agree with the working.
        assertEquals("", parse("Problem: 1 ÷ 4\n1. 1 ÷ 4 = 0.25\nAnswer: \\frac{1}{4} or 25")!!.usableAnswer)
    }

    @Test
    fun `a mixed number is never read as its whole part`() {
        // "1 1/4" isn't 1, even when there's no working to check it against.
        assertEquals("", parse("Problem: 5/4 as a mixed number\nAnswer: 1 1/4")!!.usableAnswer)
        assertEquals("12", parse("Problem: 7 + 5\nAnswer: 12.")!!.usableAnswer)
    }

    @Test
    fun `a typed problem is sent with the request to answer in English, which isn't echoed back`() {
        val message = SolverPrompts.stepsMessage("  Egy ing 40 euró. Mennyit fizetek?  ")
        assertEquals("Egy ing 40 euró. Mennyit fizetek?\n\n${SolverPrompts.IN_ENGLISH}", message)
        val solved = parse(
            "Problem: A shirt costs 40 euros. How much do I pay? ${SolverPrompts.IN_ENGLISH}\n1. 40\nAnswer: 40"
        )!!
        assertEquals("A shirt costs 40 euros. How much do I pay?", solved.problem)
    }

    @Test
    fun `an answer written with a Unicode minus or separators is offered for Use`() {
        assertEquals("-5", parse("Problem: 3 − 8\n1. 3 − 8 = −5\nAnswer: −5")!!.usableAnswer)
        assertEquals("1234567", parse("Problem: 1000000 + 234567\n1. 1000000 + 234567 = 1,234,567\nAnswer: 1,234,567")!!.usableAnswer)
        assertEquals("1234.5", parse("Problem: 1000 + 234.5\n1. 1000 + 234.5 = 1,234.5\nAnswer: 1,234.5")!!.usableAnswer)
        assertEquals("0.5", parse("Problem: 1 ÷ 2\n1. 1 ÷ 2 = 0,5\nAnswer: 0,5")!!.usableAnswer)
        // Still not a number on its own:
        assertEquals("", parse("Problem: 5/4 as a mixed number\nAnswer: 1 1/4")!!.usableAnswer)
    }

    @Test
    fun `a bold answer value keeps no emphasis marks`() {
        for (raw in listOf(
            "Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: **42**",
            "**Problem:** 6 × 7\n1. 6 × 7 = 42\n**Answer:** **42**",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n__Answer: 42__",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n**Answer: 42**",
        )) {
            val solved = parse(raw)!!
            assertEquals(raw, "42", solved.answer)
            assertEquals(raw, "42", solved.usableAnswer)
        }
    }

    @Test
    fun `balanced bold inside an answer is left for Markdown`() {
        val two = parse("Problem: 1 ÷ 4\n1. 1 ÷ 4 = 0.25\nAnswer: **1/4** or **0.25**")!!
        assertEquals("**1/4** or **0.25**", two.answer)
        assertEquals("0.25", two.usableAnswer)
        val period = parse("Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: **42**.")!!
        assertEquals("**42**.", period.answer)
        assertEquals("42", period.usableAnswer)
    }

    @Test
    fun `only bold marks at the ends of an answer are removed`() {
        val p = "Problem: 6 × 7\n1. 6 × 7 = 42\n"
        assertEquals("42", parse(p + "**Answer: 42 **")!!.answer)
        assertEquals("2**10", parse("Problem: 2 to the 10th\n**Answer: 2**10**")!!.answer)
        assertEquals("(x+1)** 2", parse("Problem: square it\nAnswer: (x+1)** 2")!!.answer)
        assertEquals("42", parse(p + "Answer: 42**")!!.answer)
    }

    @Test
    fun `a power written with two stars is neither changed nor offered as a number`() {
        val solved = parse("Problem: 2 to the 10th\nAnswer: 2**10")!!
        assertEquals("2**10", solved.answer)
        assertEquals("", solved.usableAnswer)
        assertEquals("5 ** 2", parse("Problem: 5 squared\nAnswer: 5 ** 2")!!.answer)
    }

    @Test
    fun `a single comma group is read as English, like the camera path reads it`() {
        // 1,500 could be 1.5 with a decimal comma, but the model answers in English, and the
        // button shows the value it inserts ("Use 1500").
        val solved = parse("Problem: 1000 + 500\n1. 1000 + 500 = 1,500\nAnswer: 1,500")!!
        assertEquals("1,500", solved.answer)
        assertEquals("1500", solved.usableAnswer)
        assertEquals(SolverPrompts.extractAnswer("1,500"), solved.usableAnswer)
        assertEquals("1234", parse("Problem: 1000 + 234\nAnswer: **1,234**")!!.usableAnswer)
    }

    @Test
    fun `European separators aren't offered for Use, a dash-signed comma group is`() {
        // 1.234,567 is 1234.567 in Europe; read as English it would become 1.234567.
        assertEquals("", parse("Problem: 1000 + 234.567\n1. 1000 + 234,567 = 1.234,567\nAnswer: 1.234,567")!!.usableAnswer)
        // An en dash is a minus, and the comma group is read as English.
        assertEquals("-1500", parse("Problem: 500 − 2000\nAnswer: –1,500")!!.usableAnswer)
    }

    @Test
    fun `the closer of a bold label is removed even with text after it`() {
        val p = "Problem: 6 × 7\n1. 6 × 7 = 42\n"
        val period = parse(p + "**Answer: 42**.")!!
        assertEquals("42.", period.answer)
        assertEquals("42", period.usableAnswer)
        assertEquals("42 (exact)", parse(p + "**Answer: 42** (exact)")!!.answer)
        assertEquals("2**10.", parse("Problem: 2 to the 10th\n**Answer: 2**10**.")!!.answer)
        val boldItalic = parse(p + "***Answer: 42***")!!
        assertEquals("42", boldItalic.answer)
        assertEquals("42", boldItalic.usableAnswer)
    }

    @Test
    fun `an unclosed bold label doesn't eat a power, and a comma group before × 10^n is read as English`() {
        val power = parse("Problem: 2 to the 10th\n**Answer: 2**10")!!
        assertEquals("2**10", power.answer)
        assertEquals("", power.usableAnswer)
        // 1,500 × 10^3 is 1,500,000 in English.
        assertEquals("1500E3", parse("Problem: big\nAnswer: 1,500 × 10^3")!!.usableAnswer)
        assertEquals("1234567", parse("Problem: 1000000 + 234567\n1. 1000000 + 234567 = 1,234,567\nAnswer: 1,234,567")!!.usableAnswer)
    }

    @Test
    fun `a bold label's closer is the first mark that ends a word`() {
        val solved = parse("Problem: 1 ÷ 4\n1. 1 ÷ 4 = 0.25\n**Answer: 1/4** or **0.25**")!!
        assertEquals("1/4 or **0.25**", solved.answer)
        assertEquals("0.25", solved.usableAnswer)
    }

    @Test
    fun `a lowercase exponent is offered with a capital E, which the calculator reads as one`() {
        assertEquals("1.5E3", parse("Problem: 1500 in scientific notation\nAnswer: 1.5e3")!!.usableAnswer)
        assertEquals("1.5E3", SolverPrompts.extractAnswer("1.5e3"))
    }

    @Test
    fun `a bold-italic label followed by text leaves no stray mark`() {
        val p = "Problem: 6 × 7\n1. 6 × 7 = 42\n"
        val solved = parse(p + "***Answer: 42***.")!!
        assertEquals("42.", solved.answer)
        assertEquals("42", solved.usableAnswer)
        assertEquals("42 (exact)", parse(p + "***Answer: 42*** (exact)")!!.answer)
    }

    @Test
    fun `an italic answer value keeps no emphasis marks`() {
        for (raw in listOf(
            "Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: *42*",
            "Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: _42_",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n**Answer:** *42*",
        )) {
            val solved = parse(raw)!!
            assertEquals(raw, "42", solved.answer)
            assertEquals(raw, "42", solved.usableAnswer)
        }
        // A mark inside isn't italics around the value.
        assertEquals("*2*3*", parse("Problem: p\n1. x\nAnswer: *2*3*")!!.answer)
    }

    @Test
    fun `a bulleted answer label isn't read as italics`() {
        val solved = parse("Problem: 6 × 7\n1. 6 × 7 = 42\n* Answer: **42**.")!!
        assertEquals("**42**.", solved.answer)
        assertEquals("42", solved.usableAnswer)
    }

    @Test
    fun `an exponent with a Unicode minus also gets a capital E`() {
        assertEquals("1.5E-3", SolverPrompts.extractAnswer("1.5E−3"))
        assertEquals("1.5E-3", SolverPrompts.extractAnswer("1.5E–3"))
        assertEquals("1.5E-3", SolverPrompts.extractAnswer("1.5e-3"))
    }

    @Test
    fun `a lowercase e before a Unicode minus may be Euler's e, so it isn't offered`() {
        // "2e−1" is 2e − 1 ≈ 4.44 as much as 2 × 10⁻¹: Use mustn't guess.
        assertEquals("", SolverPrompts.extractAnswer("2e−1"))
        assertEquals("", SolverPrompts.extractAnswer("1.5e–3"))
        assertEquals("", parse("Problem: twice e minus one\n1. 2e − 1 ≈ 4.44\nAnswer: 2e−1")!!.usableAnswer)
    }

    @Test
    fun `a bold label's closer may be followed by any punctuation, but not by an exponent`() {
        val p = "Problem: 6 × 7\n1. 6 × 7 = 42\n"
        assertEquals("42—done", parse(p + "**Answer: 42**—done")!!.answer)
        assertEquals("42\"", parse(p + "**Answer: 42**\"")!!.answer)
        assertEquals("2**-1", parse("Problem: a half\n**Answer: 2**-1")!!.answer)
        // Glued to a bracket, the label's "**" is its closer (#157): Markdown closes its bold.
        assertEquals("2 (3)", parse("Problem: eight\n**Answer: 2**(3)")!!.answer)
    }

    @Test
    fun `a bold label closed right before an aside shows without the mark`() {
        // #157: "17**(12 + 5)" showed a stray "**". It's an aside, so still not offered.
        val solved = parse("Problem: 12 + 5\n1. 12 + 5 = 17\n**Answer: 17**(12 + 5)")!!
        assertEquals("17 (12 + 5)", solved.answer)
        assertEquals("", solved.usableAnswer)
        assertEquals("17 (12 + 5)", parse("Problem: 12 + 5\n__Answer: 17__(12 + 5)")!!.answer)
        // With a second "**" after it, that one is the closer, and "**(" stays a possible power.
        assertEquals("2**(3)", parse("Problem: p\n**Answer: 2**(3)**")!!.answer)
        // A power with no bold label stays a power.
        assertEquals("2**(3)", parse("Problem: eight\nAnswer: 2**(3)")!!.answer)
    }

    @Test
    fun `an exponent with a Unicode minus is offered for Use`() {
        assertEquals("1.5E-3", parse("Problem: small\nAnswer: 1.5E−3")!!.usableAnswer)
    }

    @Test
    fun `a bold closer before a bracketed word and an italic label around a subscript`() {
        assertEquals("42(exact)", parse("Problem: 6 × 7\n1. 6 × 7 = 42\n**Answer: 42**(exact)")!!.answer)
        assertEquals("x_{1} = 5", parse("Problem: p\n_Answer: x_{1} = 5_")!!.answer)
    }

    @Test
    fun `dash-bulleted problem and answer lines are read`() {
        val solved = parse("- **Problem:** 6 × 7\n1. 6 × 7 = 42\n- **Answer:** 42")!!
        assertEquals("6 × 7", solved.problem)
        assertEquals("42", solved.answer)
        assertEquals("42", solved.usableAnswer)
    }

    // ── #133: step numbers, percentage results, a numbered answer line ──

    private val percentWorking = "Problem: 50 rose to 60. By what percent?\n" +
        "1. 60 - 50 = 10\n2. 10 / 50 = 0.2\n3. 0.2 × 100 = 20\\%\n4. The price increased by 20%."

    @Test
    fun `a step number after the result doesn't make a wrong answer agree`() {
        assertEquals("", parse("$percentWorking\nAnswer: 4")!!.usableAnswer)
        assertEquals("", parse("Problem: p\n1. 10 / 50 = 0.2\n2. Multiply by 100.\nAnswer: 2")!!.usableAnswer)
        assertEquals("", parse("Problem: p\n1. 10 / 50 = 0.2\n**2.** Multiply by 100.\nAnswer: 2")!!.usableAnswer)
        // A number the step states is still a result.
        assertEquals("20", parse("Problem: p\n1. 10 / 50 = 0.2\n2. Multiply by 100 to get 20.\nAnswer: 20")!!.usableAnswer)
    }

    @Test
    fun `a percentage result agrees with its number`() {
        assertEquals("20", parse("$percentWorking\nAnswer: 20")!!.usableAnswer)
        assertEquals("20", parse("Problem: p\n1. 0.2 × 100 = 20%\nAnswer: 20")!!.usableAnswer)
        assertEquals("", parse("Problem: p\n1. 0.2 × 100 = 20%\nAnswer: 25")!!.usableAnswer)
        // The percentage's value agrees too.
        assertEquals("0.2", parse("Problem: 1/5 as a decimal\n1. 1/5 = 0.2 = 20%\nAnswer: 0.2")!!.usableAnswer)
        assertEquals("0.75", parse("Problem: p\n1. 3/4 = 75%\nAnswer: 0.75")!!.usableAnswer)
        assertEquals("", parse("Problem: p\n1. 3/4 = 75%\nAnswer: 7.5")!!.usableAnswer)
    }

    @Test
    fun `a numbered answer line is the answer`() {
        val solved = parse("Problem: 1 + 1\n1. 1 + 1 = 2\n2. Answer: 2")!!
        assertEquals("1. 1 + 1 = 2", solved.steps)
        assertEquals("2", solved.answer)
        assertEquals("2", solved.usableAnswer)
        assertEquals("2", parse("Problem: 1 + 1\n1. 1 + 1 = 2\n2) **Answer:** 2")!!.usableAnswer)
    }

    // ── #157: more emphasis around a plain answer ──

    @Test
    fun `bold around the value after a bold label is removed`() {
        val solved = parse("Problem: 40 + 2\n1. 40 + 2 = 42\n**Answer: **42**")!!
        assertEquals("42", solved.answer)
        assertEquals("42", solved.usableAnswer)
    }

    @Test
    fun `italics before a sentence period are offered like bold`() {
        val solved = parse("Problem: 40 + 2\n1. 40 + 2 = 42\nAnswer: *42*.")!!
        assertEquals("*42*.", solved.answer)
        assertEquals("42", solved.usableAnswer)
        assertEquals("42", parse("Problem: 40 + 2\n1. 40 + 2 = 42\nAnswer: _42_.")!!.usableAnswer)
    }

    @Test
    fun `a multiplication before the last equals sign isn't read as italics`() {
        // Only italics opened by a line's first character count (#157, below): a "*" anywhere
        // else before the "=" may be a multiplication ("2 *x", "a* b").
        for (line in listOf("x = 2* (3)", "2*x = 3* (4)", "Area = 3*4 = 12* (2)", "2 * x = 3* (4)",
            "* 2x = 3* (4)", "*x* = 3* (4)", "2 *x = 3* (4)", "a* b = 3* (4)", "x* = 3* (4)",
            "*x = 2 * 3")) {
            assertEquals(line, "", SolverPrompts.extractAnswer(line))
        }
        assertEquals("0.25", SolverPrompts.extractAnswer("*1/4* (0.25)"))
    }

    @Test
    fun `italics opened before the equals sign close after it`() {
        // #157: "*x = 1/4* (0.25)" reads like "x = 1/4 (0.25)".
        assertEquals("0.25", SolverPrompts.extractAnswer("*x = 1/4* (0.25)"))
        assertEquals("0.25", SolverPrompts.extractAnswer("*x = 0.25*"))
        assertEquals("0.25", SolverPrompts.extractAnswer("*x = 0.25*."))
        // Two numbers after the "=" are a doubt, as without the italics ("x = 3 (4)").
        assertEquals("", SolverPrompts.extractAnswer("*x = 3* (4)"))
        assertEquals("", SolverPrompts.extractAnswer("x = 3 (4)"))
    }

    @Test
    fun `a fraction result agrees only with its value`() {
        val p = "Problem: 1/5 as a decimal\n1. 1 ÷ 5 = 1/5\n2. Convert to a decimal.\n"
        assertEquals("", parse(p + "Answer: 0.5")!!.usableAnswer)
        assertEquals("0.2", parse(p + "Answer: 0.2")!!.usableAnswer)
        assertEquals("0.333", parse("Problem: p\n1. 1 ÷ 3 = 1/3\n2. Convert.\nAnswer: 0.333")!!.usableAnswer)
        assertEquals("", parse("Problem: p\n1. 1 ÷ 5 = \\frac{1}{5}\n2. Convert.\nAnswer: 0.5")!!.usableAnswer)
        assertEquals("0.2", parse("Problem: p\n1. 1 ÷ 5 = \$\\frac{1}{5}\$\nAnswer: 0.2")!!.usableAnswer)
        assertEquals("-0.5", parse("Problem: p\n1. -1 ÷ 2 = -1/2\nAnswer: -0.5")!!.usableAnswer)
    }

    @Test
    fun `a percentage and its value are one answer, offered as the value`() {
        val p = "Problem: p\n1. 1 ÷ 2 = 0.5\n"
        assertEquals("0.5", parse(p + "Answer: 50% or 0.5")!!.usableAnswer)
        assertEquals("0.5", parse(p + "Answer: 0.5 or 50\\%")!!.usableAnswer)
        // Different values are a doubt.
        assertEquals("", parse(p + "Answer: 20% or 0.5")!!.usableAnswer)
        assertEquals("", parse(p + "Answer: 20% or 50%")!!.usableAnswer)
    }

    @Test
    fun `a percentage answer is offered as its number`() {
        // #133, point 5: "by what percent" — 20 is what goes into the calculator.
        val p = "Problem: 50 to 60, by what percent?\n1. 60 − 50 = 10\n2. 10 ÷ 50 × 100 = 20%\n"
        assertEquals("20", parse(p + "Answer: 20%")!!.usableAnswer)
        assertEquals("20", parse(p + "Answer: 20\\%")!!.usableAnswer)
        assertEquals("20", parse(p + "Answer: **20 %**")!!.usableAnswer)
        assertEquals("20%", parse(p + "Answer: 20%")!!.answer) // shown as written
        // It must still agree with the working.
        assertEquals("", parse(p + "Answer: 25%")!!.usableAnswer)
        // Working that gives the fraction agrees too, as 20 is read from "= 20%" only.
        assertEquals("0.2", parse("Problem: p\n1. 1 ÷ 5 = 0.2 = 20%\nAnswer: 0.2")!!.usableAnswer)
        // Not a percentage of something.
        assertEquals("", parse(p + "Answer: 20% of 50")!!.usableAnswer)
    }

    @Test
    fun `a reply that corrects itself isn't offered`() {
        // #133, point 8: after "Wait, let's re-read…" the answer (360) was still wrong.
        val p = "Problem: p\n1. 4 × 90 = 360\n"
        assertEquals("360", parse(p + "Answer: 360")!!.usableAnswer)
        for (turn in listOf("Wait, let's re-read the problem.", "**Wait.** The total is 400.",
            "Hold on, that's not right.", "2. Let me recalculate: 4 × 100 = 400", "I made a mistake above.",
            "Let's reconsider the units.", "Wait a moment — 400.")) {
            val solved = parse(p + turn + "\nAnswer: 360")!!
            assertEquals(turn, "", solved.usableAnswer)
            assertEquals(turn, "360", solved.answer) // still shown
        }
        // A step about waiting, or a check of the result, is no correction.
        assertEquals("15", parse("Problem: p\n1. Wait time = 5 × 3 = 15\nAnswer: 15")!!.usableAnswer)
        assertEquals("360", parse(p + "2. Let me check: 90 × 4 = 360\nAnswer: 360")!!.usableAnswer)
        // The problem may say it: that's the user's text.
        assertEquals("6", parse("Problem: Ann re-read 2 books 3 times each. How many reads?\n1. 2 × 3 = 6\nAnswer: 6")!!.usableAnswer)
    }
}
