package com.vagujhelyigergely.calculatorm3.ai

import com.vagujhelyigergely.calculatorm3.CalculatorViewModel
import com.vagujhelyigergely.calculatorm3.NumberSeparators
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pictures with numbers written the user's way ([PictureSolve], #184). */
class PictureSolveTest {

    private val german = NumberSeparators(decimal = ',', grouping = '.')

    /** Replies [fromPicture] to a picture and [fromText] to a text, noting the texts it got. */
    private class FakeSolver(val fromPicture: String, val fromText: String = "") : MathSolver {
        val texts = mutableListOf<String>()
        override val isModelLoaded = true
        override val activeBackend = "fake"
        override suspend fun loadModel(modelPath: String) = Unit
        override suspend fun release() = Unit
        override suspend fun solveFromImageStepsStreaming(imagePath: String, onToken: suspend (String) -> Unit) =
            Result.success(RecognitionResult(fromPicture, "")).also { onToken(fromPicture) }
        override suspend fun solveFromTextStreaming(problem: String, onToken: suspend (String) -> Unit): Result<RecognitionResult> {
            texts += problem
            onToken(fromText)
            return Result.success(RecognitionResult(fromText, ""))
        }
    }

    private fun solve(solver: FakeSolver, separators: NumberSeparators, tokens: MutableList<String> = mutableListOf()) = runBlocking {
        val picture = PictureSolve(solver, separators, CalculatorViewModel()::evaluateStandalone)
        picture.parse(picture.solve("picture.jpg") { tokens += it }.getOrThrow().raw)!!
    }

    // Gemma 4 E2B on a Note 9, for a picture of "1,234 + 5".
    private val misread = "Problem: 1,234 + 5\n1. Perform the addition: 1,234 + 5 = 1,239.\nAnswer: 1239"

    @Test
    fun `a number English reads differently is solved again as text`() {
        val solver = FakeSolver(misread, "Problem: 1.234 + 5\n1. 1.234 + 5 = 6.234\nAnswer: 6.234")
        val tokens = mutableListOf<String>()
        val steps = solve(solver, german, tokens)
        assertEquals(listOf("1.234 + 5"), solver.texts)
        assertEquals("6.234", steps.usableAnswer)
        assertNull(steps.calculated)
        assertEquals("read as written", "1,234 + 5", steps.problem)
        assertTrue("the output starts again", "" in tokens)
    }

    @Test
    fun `thousands with points are thousands`() {
        val solver = FakeSolver("Problem: x + 1 = 1.234\nAnswer: x = 0.234", "Problem: x + 1 = 1234\n1. x = 1233\nAnswer: x = 1233")
        assertEquals("1233", solve(solver, german).usableAnswer)
        assertEquals(listOf("x + 1 = 1234"), solver.texts)
    }

    @Test
    fun `a clear decimal comma is solved once and checked by the calculator`() {
        // Same phone: the working's "2,50" didn't match the answer, so it wasn't offered.
        val solver = FakeSolver("Problem: 3,75 - 1,25\n1. Combine the results: 3,75 - 1,25 = 2,50\nAnswer: 2.5")
        assertEquals("2.5", solve(solver, german).usableAnswer)
        assertTrue(solver.texts.isEmpty())
    }

    @Test
    fun `English pictures are solved once, as before`() {
        val solver = FakeSolver(misread)
        assertEquals("1239", solve(solver, NumberSeparators.ENGLISH).usableAnswer)
        assertTrue(solver.texts.isEmpty())
    }

    @Test
    fun `only numbers that English reads differently count`() {
        for (text in listOf("1,234", "x = 1.234", "1.234,5 + 1")) assertTrue(text, german.differsFromEnglish(text))
        for (text in listOf("2,5", "0,125", "2.5", "0.125", "1234", "3,5,7", "24.12.2026")) {
            assertEquals(text, false, german.differsFromEnglish(text))
        }
        val french = NumberSeparators(decimal = ',', grouping = '\u202F')
        assertTrue(french.differsFromEnglish("1,234"))
        assertEquals(false, french.differsFromEnglish("1.234"))
    }
}
