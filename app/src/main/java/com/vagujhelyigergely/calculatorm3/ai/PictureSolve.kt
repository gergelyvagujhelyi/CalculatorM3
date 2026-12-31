package com.vagujhelyigergely.calculatorm3.ai

import com.vagujhelyigergely.calculatorm3.NumberSeparators

/**
 * One photo or drawing solved step by step, with its numbers read the way the user writes them
 * ([separators], #184).
 *
 * The model reads numbers the English way, so where a comma is the decimal sign "1,234 + 5" became
 * 1239. Telling it in the prompt didn't help (measured on a Note 9: same mistakes). But it copies
 * the problem as written, so when that has a number the two ways of writing read differently, the
 * problem is solved once more, as text with plain numbers. Any other picture is solved once.
 */
internal class PictureSolve(
    private val solver: MathSolver,
    private val separators: NumberSeparators,
    private val calculate: (String) -> String?,
) {
    /** The problem as written in the picture, if it was solved again as text. */
    private var asWritten: String? = null

    suspend fun solve(imagePath: String, onToken: suspend (partialRaw: String) -> Unit): Result<RecognitionResult> {
        val first = solver.solveFromImageStepsStreaming(imagePath, onToken)
        val problem = first.getOrNull()?.let { SolverPrompts.parseSteps(it.raw, "") }?.problem ?: return first
        if (!separators.differsFromEnglish(problem)) return first
        asWritten = problem
        onToken("") // the output starts again
        return solver.solveFromTextStreaming(separators.toPlain(problem), onToken)
    }

    /** The reply [solve] ended with, checked by the calculator; null if it isn't in the step format. */
    fun parse(raw: String): SolvedSteps? {
        val steps = SolverPrompts.parseSteps(raw, "") ?: return null
        val plain = separators.toPlain(asWritten ?: steps.problem)
        val checked = SolverPrompts.checkedByCalculator(steps, plain, calculate)
        // "Read as" shows what's in the picture, and Fix as text starts from it.
        return asWritten?.let { checked.copy(problem = it) } ?: checked
    }
}
