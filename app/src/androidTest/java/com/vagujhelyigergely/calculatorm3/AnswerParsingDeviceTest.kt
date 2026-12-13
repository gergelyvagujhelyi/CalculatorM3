package com.vagujhelyigergely.calculatorm3

import com.vagujhelyigergely.calculatorm3.ai.SolverPrompts
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Answer parsing on Android's own regex engine (ICU), not the JVM's: its lookbehinds and
 * lookaheads must compile and match here too. The real-model tests that would load these
 * patterns skip without a model, so this runs them with none.
 */
class AnswerParsingDeviceTest {

    private fun usable(raw: String) = SolverPrompts.parseSteps(raw, "")!!.usableAnswer

    @Test
    fun separatorsAndDecimalCommas() {
        assertEquals("1234.5", SolverPrompts.extractAnswer("Total: 1,234.5"))
        assertEquals("", SolverPrompts.extractAnswer("The answer is 1.234,567"))
        assertEquals("0.125", SolverPrompts.extractAnswer("1 ÷ 8 = 0,125"))
        // A single comma group is read as English, as on the camera path (#151).
        assertEquals("1500", usable("Problem: 1000 + 500\n1. 1000 + 500 = 1,500\nAnswer: 1,500"))
        assertEquals("1234567", usable("Problem: p\n1. 1000000 + 234567 = 1,234,567\nAnswer: 1,234,567"))
    }

    @Test
    fun exponentsAndPowers() {
        assertEquals("1.5E-3", SolverPrompts.extractAnswer("x = 1.5E−3"))
        assertEquals("", SolverPrompts.extractAnswer("x = 2e−1"))
        assertEquals("", SolverPrompts.extractAnswer("2**10"))
    }

    @Test
    fun emphasisAroundTheAnswer() {
        for (raw in listOf(
            "Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: **42**",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n**Answer: 42**.",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n***Answer: 42***",
            "Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: *42*",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n- **Answer:** 42",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n**Answer: **42**",
            "Problem: 6 × 7\n1. 6 × 7 = 42\nAnswer: *42*.",
            "Problem: 6 × 7\n1. 6 × 7 = 42\n2. Answer: 42",
        )) {
            assertEquals(raw, "42", usable(raw))
        }
        assertEquals("0.25", SolverPrompts.extractAnswer("*x = 1/4* (0.25)"))
        assertEquals("", SolverPrompts.extractAnswer("2*x = 3* (4)"))
        assertEquals("", SolverPrompts.extractAnswer("2 * x = 3* (4)"))
    }

    @Test
    fun stepNumbersAndPercentages() {
        val working = "Problem: p\n1. 10 / 50 = 0.2\n2. 0.2 × 100 = 20\\%\n3. The price increased by 20%."
        assertEquals("", usable("$working\nAnswer: 3"))
        assertEquals("20", usable("$working\nAnswer: 20"))
        assertEquals("0.75", usable("Problem: p\n1. 3/4 = 75%\nAnswer: 0.75"))
    }
}
