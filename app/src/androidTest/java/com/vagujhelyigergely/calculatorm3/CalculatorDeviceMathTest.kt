package com.vagujhelyigergely.calculatorm3

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Calculator maths that takes a different path on a device than in JVM unit tests: from API 33,
 * √ is BigDecimal.sqrt, which drops a trailing zero from a rounded root (√7 has 33 digits). Such a
 * root must still count as rounded, so products with it are rounded too (as they always were),
 * instead of exactly squaring its rounding error into a 60-digit result.
 */
@RunWith(AndroidJUnit4::class)
class CalculatorDeviceMathTest {
    private fun evaluate(vararg keys: String): String {
        val vm = CalculatorViewModel()
        keys.forEach { vm.onButtonPress(it) }
        vm.onButtonPress("=")
        return vm.expression
    }

    @Test
    fun productsOfARoundedRootAreRounded() {
        assertEquals("0", evaluate("√", "2", "( )", "×", "√", "2", "( )", "−", "2"))
        // The rounded product of the rounded root leaves a last-digit difference; that's long-standing
        // (the same before exact products). Multiplied exactly, it became
        // -0.00000000000000000000000000000000225264695273457411721806578665.
        assertEquals("-0.000000000000000000000000000000002", evaluate("√", "7", "( )", "×", "√", "7", "( )", "−", "7"))
        assertEquals("-0.00000000000000000000000000000001", evaluate("√", "5", "0", "( )", "×", "√", "5", "0", "( )", "−", "5", "0"))
    }

    @Test
    fun anExactRootStaysExact() {
        // √16 = 4 exactly, so 4 × 40! keeps every digit.
        assertEquals(
            "3263661132991590937382445078384463577088000000000",
            evaluate("√", "1", "6", "( )", "×", "4", "0", "!")
        )
    }
}
