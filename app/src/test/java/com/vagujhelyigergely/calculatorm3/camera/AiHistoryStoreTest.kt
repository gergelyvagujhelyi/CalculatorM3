package com.vagujhelyigergely.calculatorm3.camera

import com.vagujhelyigergely.calculatorm3.ai.ScanQuality
import com.vagujhelyigergely.calculatorm3.ai.SolvedSteps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AiHistoryStoreTest {

    private val dir: File = Files.createTempDirectory("ai_history").toFile()
    private val store = AiHistoryStore(dir, maxEntries = 3)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun typed(time: Long, text: String = "6 × 7") = AiHistoryEntry(
        id = "", timestamp = time, mode = AiEntry.TYPE, typedText = text,
        output = "Problem: $text\nAnswer: 42", outcome = AiHistoryOutcome.SOLVED, answer = "42",
        steps = SolvedSteps(text, "1. 6 × 7 = 42", "42", "42"), model = "Gemma 4 E2B", elapsedMs = 9_000
    )

    @Test
    fun `every kind of entry survives a save and a load`() {
        val drawn = AiHistoryEntry(
            id = "", timestamp = 2, mode = AiEntry.WRITE,
            strokes = listOf(InkStroke(listOf(InkPoint(0.1f, 0.2f), InkPoint(0.3f, 0.4f))), InkStroke(listOf(InkPoint(0.5f, 0.5f)))),
            output = "Problem: 7 + 5\nAnswer: 12", outcome = AiHistoryOutcome.SOLVED, answer = "12",
            steps = SolvedSteps("7 + 5", "", "12", "12"), model = "Gemma 4 E2B", speed = ScanQuality.FAST, elapsedMs = 15_000
        )
        val photo = AiHistoryEntry(
            id = "", timestamp = 3, mode = AiEntry.CAMERA, output = "5/4", outcome = AiHistoryOutcome.CHECK,
            message = "Could not extract a numerical answer", model = "Gemma 3n E2B", elapsedMs = 20_000
        )
        val saved = listOf(store.add(typed(1)), store.add(drawn), store.add(photo))
        val loaded = store.load()
        assertEquals(saved.reversed(), loaded)
        assertEquals(drawn.strokes, loaded[1].strokes)
        assertEquals(ScanQuality.FAST, loaded[1].speed)
        assertNull(loaded[0].speed)
    }

    @Test
    fun `a picture is copied in and deleted with its entry`() {
        val source = File(dir.parentFile, "src_${System.nanoTime()}.jpg").apply { writeText("jpeg") }
        try {
            val saved = store.add(
                AiHistoryEntry(id = "", timestamp = 5, mode = AiEntry.GALLERY, output = "42",
                    outcome = AiHistoryOutcome.SOLVED, answer = "42", model = "m", elapsedMs = 1),
                image = source
            )
            val picture = store.imageOf(saved)
            assertNotNull(picture)
            assertEquals("jpeg", picture!!.readText())
            assertTrue("the original stays where it was (the scan deletes it)", source.exists())
            store.delete(saved.id)
            assertFalse(picture.exists())
            assertTrue(store.load().isEmpty())
        } finally {
            source.delete()
        }
    }

    @Test
    fun `only the newest entries are kept`() {
        (1L..5L).forEach { store.add(typed(it, "problem $it")) }
        assertEquals(listOf("problem 5", "problem 4", "problem 3"), store.load().map { it.typedText })
    }

    @Test
    fun `clearing removes everything and a damaged file is skipped`() {
        store.add(typed(1))
        File(dir, "broken.json").writeText("{ not json")
        assertEquals(1, store.load().size)
        store.clear()
        assertTrue(store.load().isEmpty())
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test
    fun `an answer corrected by the calculator keeps the correction`() {
        val steps = SolvedSteps("96 - 48", "1. 8 - 4 = 4", "4", "48", calculated = "48")
        store.add(AiHistoryEntry(
            id = "", timestamp = 1, mode = AiEntry.WRITE, output = "o", outcome = AiHistoryOutcome.SOLVED,
            answer = "48", steps = steps, model = "m", elapsedMs = 1
        ))
        assertEquals(steps, store.load().single().steps)
    }

    @Test
    fun `an answer saved with a lowercase exponent loads as E notation`() {
        // Saved before answers used "E": "1.5e10" in the calculator is 1.5 × e × 10.
        store.add(AiHistoryEntry(
            id = "", timestamp = 1, mode = AiEntry.CAMERA, output = "1.5e10", outcome = AiHistoryOutcome.SOLVED,
            answer = "1.5e10", steps = SolvedSteps("p", "", "1.5e10", "2.5e-3"), model = "m", elapsedMs = 1
        ))
        val loaded = store.load().single()
        assertEquals("1.5E10", loaded.answer)
        assertEquals("2.5E-3", loaded.steps!!.usableAnswer)
        assertEquals("1.5e10", loaded.steps!!.answer) // shown as the model wrote it
    }

    @Test
    fun `an old answer that may be Euler's e is no longer offered`() {
        // Saved before #149: the model ended in "2e−1" (2e − 1 or 0.2), stored as usable "2e-1".
        store.add(AiHistoryEntry(
            id = "", timestamp = 1, mode = AiEntry.TYPE, typedText = "p",
            output = "Problem: p\n1. 2 × e − 1\nAnswer: 2e−1", outcome = AiHistoryOutcome.SOLVED,
            answer = "2e-1", steps = SolvedSteps("p", "1. 2 × e − 1", "2e−1", "2e-1"), model = "m", elapsedMs = 1
        ))
        store.add(AiHistoryEntry(
            id = "", timestamp = 2, mode = AiEntry.CAMERA, output = "2e−1", outcome = AiHistoryOutcome.SOLVED,
            answer = "2e-1", model = "m", elapsedMs = 1
        ))
        val (photo, typed) = store.load()
        assertEquals(AiHistoryOutcome.SOLVED, typed.outcome)
        assertEquals("", typed.answer)
        assertEquals("", typed.steps!!.usableAnswer)
        assertEquals("2e−1", typed.steps!!.answer) // still shown as the model wrote it
        // A photo has no steps to show it in: it's one to check, as a new photo of "2e−1" is.
        assertEquals(AiHistoryOutcome.CHECK, photo.outcome)
        assertEquals("", photo.answer)
        assertEquals("2e−1", photo.output)
    }

    @Test
    fun `an old exponent the model wrote unambiguously still loads as E notation`() {
        for (output in listOf("2e-1", "2E−1", "x = 2e-1")) {
            store.add(AiHistoryEntry(
                id = "", timestamp = 1, mode = AiEntry.CAMERA, output = output, outcome = AiHistoryOutcome.SOLVED,
                answer = "2e-1", model = "m", elapsedMs = 1
            ))
            val loaded = store.load().first()
            assertEquals(output, AiHistoryOutcome.SOLVED, loaded.outcome)
            assertEquals(output, "2E-1", loaded.answer)
        }
    }

    @Test
    fun `an entry can be found by its id`() {
        val saved = store.add(typed(7))
        assertEquals(saved, store.find(saved.id))
        assertNull(store.find("missing"))
    }

    @Test
    fun `follow-ups are saved with their entry and an update keeps the picture`() {
        val source = File(dir.parentFile, "src_${System.nanoTime()}.jpg").apply { writeText("jpeg") }
        try {
            val saved = store.add(typed(9).copy(mode = AiEntry.CAMERA, typedText = null), image = source)
            val asked = saved.copy(followUps = listOf(FollowUp("Why 42?", "Because 6 × 7 = 42.")))
            store.update(asked)
            val loaded = store.find(saved.id)!!
            assertEquals(asked.followUps, loaded.followUps)
            assertEquals(saved.imageFile, loaded.imageFile)
            assertNotNull(store.imageOf(loaded))
            assertEquals(1, store.load().size)
        } finally {
            source.delete()
        }
    }

    @Test
    fun `a translated follow-up keeps the model's English reply`() {
        val saved = store.add(typed(11))
        val asked = saved.copy(followUps = listOf(
            FollowUp("Miért?", "Mert 6 × 7 = 42.", englishReply = "Because 6 × 7 = 42."),
            FollowUp("Why?", "Because."),
        ))
        store.update(asked)
        assertEquals(asked.followUps, store.find(saved.id)!!.followUps)
    }

    @Test
    fun `updating an entry that was deleted doesn't bring it back`() {
        val saved = store.add(typed(10))
        store.delete(saved.id)
        store.update(saved.copy(followUps = listOf(FollowUp("q", "a"))))
        assertTrue(store.load().isEmpty())
    }
}
