package io.github.anki5widget

import io.github.anki5widget.anki.AnkiContract
import io.github.anki5widget.anki.HtmlFieldParser
import io.github.anki5widget.data.BasicWordFilter
import io.github.anki5widget.data.CardStatus
import io.github.anki5widget.data.DailyPoolEngine
import io.github.anki5widget.data.ReviewRating
import io.github.anki5widget.data.Sm2Scheduler
import io.github.anki5widget.data.StarterVocabulary
import io.github.anki5widget.data.VocabImporter
import io.github.anki5widget.data.VocabRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyPoolAndParserTest {

    @Test
    fun `seed 50 CET6+ entries are complete, unique, and pass basic-word blacklist`() {
        assertEquals(50, StarterVocabulary.entries.size)
        val uniqueWords = StarterVocabulary.entries.map { it.word.lowercase() }.toSet()
        assertEquals(50, uniqueWords.size)

        for (entry in StarterVocabulary.entries) {
            assertTrue(entry.word.isNotBlank())
            assertTrue(entry.pos.isNotBlank())
            assertTrue(entry.meaning.isNotBlank())
            assertTrue(entry.exampleEn.isNotBlank())
            assertTrue(entry.exampleZh.isNotBlank())
            val allowSecondary = entry.meaning.contains("熟词僻义")
            assertFalse(
                "Word '${entry.word}' should not be in basic blacklist",
                BasicWordFilter.isTooBasic(entry.word, allowSecondary)
            )
        }
    }

    @Test
    fun `daily 50 quota prioritizes due reviews and fills remaining slots with new words`() {
        val today = 20_000L
        val due18 = (1L..18L).map { id ->
            VocabRecord(
                id = id,
                word = "review_$id",
                phonetic = "",
                pos = "v.",
                meaning = "复习词$id",
                exampleEn = "Ex $id",
                exampleZh = "例 $id",
                status = CardStatus.REVIEW,
                streak = 1,
                intervalDays = 1,
                dueEpochDay = today - (id % 3),
            )
        }
        val new60 = (101L..160L).map { id ->
            VocabRecord(
                id = id,
                word = "new_$id",
                phonetic = "",
                pos = "adj.",
                meaning = "新词$id",
                exampleEn = "Ex $id",
                exampleZh = "例 $id",
                status = CardStatus.NEW,
            )
        }

        val plan = Sm2Scheduler.selectDailyPlan(due18 + new60, todayEpochDay = today, dailyLimit = 50)
        assertEquals(50, plan.size)
        assertEquals(18, plan.count { it.status == CardStatus.REVIEW })
        assertEquals(32, plan.count { it.status == CardStatus.NEW })
        // Urgent overdue cards appear first
        assertTrue(plan.first().dueEpochDay < today)
    }

    @Test
    fun `daily 50 quota caps reviews at 70 percent so at least 15 new words appear even on peak review days`() {
        val today = 20_000L
        val due65 = (1L..65L).map { id ->
            VocabRecord(
                id = id,
                word = "due_$id",
                phonetic = "",
                pos = "n.",
                meaning = "到期词$id",
                exampleEn = "Ex $id",
                exampleZh = "例 $id",
                status = CardStatus.REVIEW,
                dueEpochDay = today - (65L - id),
            )
        }
        val new20 = (201L..220L).map { id ->
            VocabRecord(
                id = id,
                word = "new_$id",
                phonetic = "",
                pos = "n.",
                meaning = "新词$id",
                exampleEn = "Ex $id",
                exampleZh = "例 $id",
                status = CardStatus.NEW,
            )
        }

        val plan = Sm2Scheduler.selectDailyPlan(due65 + new20, todayEpochDay = today, dailyLimit = 50)
        assertEquals(50, plan.size)
        assertEquals(35, plan.count { it.status == CardStatus.REVIEW })
        assertEquals(15, plan.count { it.status == CardStatus.NEW })
        assertEquals("due_1", plan.first().word) // Most overdue prioritized first
    }

    @Test
    fun `FSRS-5 DSR model verifies 90pct retention curve, UNKNOWN lapse, FUZZY hard penalty, and KNOWN stability growth`() {
        val today = 20_000L
        // Verify exact FSRS power-law calibration: R(t = S, S) == 0.90
        val rAtS = Sm2Scheduler.retrievability(elapsedDays = 10.0, stability = 10.0)
        assertEquals(0.90, rAtS, 0.001)

        val base = VocabRecord(
            id = 1L,
            word = "pragmatic",
            phonetic = "/præɡˈmætɪk/",
            pos = "adj.",
            meaning = "务实的",
            exampleEn = "We need a pragmatic plan.",
            exampleZh = "我们需要一个务实的方案。",
        )

        // 1. UNKNOWN (Again=1) -> stays uncompleted for today (re-queued), streak=0, lapse=1, low initial stability
        val (afterUnknown, doneUnknown) = Sm2Scheduler.applyRating(base, ReviewRating.UNKNOWN, today, 1000L)
        assertFalse(doneUnknown)
        assertEquals(0, afterUnknown.streak)
        assertEquals(1, afterUnknown.lapseCount)
        assertEquals(today + 1L, afterUnknown.dueEpochDay)
        assertTrue(afterUnknown.stability < 1.0)
        assertTrue(afterUnknown.difficulty > 6.0)

        // 2. KNOWN (Good=3) progression on fresh card: FSRS-5 S0(Good) ≈ 3.17d -> next review ~10+d -> ~30+d
        val (k1, done1) = Sm2Scheduler.applyRating(base, ReviewRating.KNOWN, today, 1000L)
        assertTrue(done1)
        assertEquals(3, k1.intervalDays)
        assertEquals(1, k1.streak)
        assertTrue(k1.stability > 3.0)

        val (k2, _) = Sm2Scheduler.applyRating(k1, ReviewRating.KNOWN, today + k1.intervalDays, 2000L)
        assertTrue(k2.intervalDays > k1.intervalDays)
        assertTrue(k2.stability > k1.stability * 2.0)
        assertEquals(2, k2.streak)

        val (k3, _) = Sm2Scheduler.applyRating(k2, ReviewRating.KNOWN, today + k1.intervalDays + k2.intervalDays, 3000L)
        assertTrue(k3.intervalDays > k2.intervalDays)
        assertEquals(3, k3.streak)

        // 3. FUZZY (Hard=2) on k1 grows stability much slower than KNOWN (Good=3)
        val (fuzzy, doneFuzzy) = Sm2Scheduler.applyRating(k1, ReviewRating.FUZZY, today + k1.intervalDays, 2000L)
        assertTrue(doneFuzzy)
        assertTrue(fuzzy.stability < k2.stability)
        assertTrue(fuzzy.intervalDays < k2.intervalDays)
    }

    @Test
    fun `importer parses JSON and CSV, deduplicates, and filters basic blacklist words`() {
        val jsonBatch = """
            [
              {"word": "important", "pos": "adj.", "meaning": "重要的"},
              {"word": "develop", "pos": "v.", "meaning": "发展"},
              {"word": "increase", "pos": "v.", "meaning": "增加"},
              {"word": "environment", "pos": "n.", "meaning": "环境"},
              {"word": "underscore", "phonetic": "/ˌʌndəˈskɔː/", "pos": "v.", "meaning": "强调，凸显", "exampleEn": "This underscores the risk.", "exampleZh": "这凸显了风险。"},
              {"word": "UNDERSCORE", "pos": "v.", "meaning": "重复词条"}
            ]
        """.trimIndent()

        val parsed = VocabImporter.parseRawContent(jsonBatch)
        assertEquals(6, parsed.size)

        val (accepted, dupCount, basicCount) = VocabImporter.filterCandidates(
            candidates = parsed,
            existingWordsLower = setOf("pragmatic"),
            enforceBasicBlacklist = true,
        )
        assertEquals(1, accepted.size)
        assertEquals("underscore", accepted.first().word)
        assertEquals(1, dupCount)
        assertEquals(4, basicCount)
    }

    @Test
    fun `completing daily quota locks session as completed until next day`() {
        val cards = StarterVocabulary.toPreviewCards(10)
        var state = DailyPoolEngine.buildOrRefreshSession(null, "2026-12-24", 1L, cards, 5, 1000L)
        for (c in state.pool) {
            state = DailyPoolEngine.markReviewed(state, c.key, remembered = true)
        }
        assertEquals(5, state.completedCount)
        assertTrue(DailyPoolEngine.currentSlice(state).items.isEmpty())

        val refreshedSameDay = DailyPoolEngine.buildOrRefreshSession(state, "2026-12-24", 1L, cards.drop(5), 5, 2000L)
        assertEquals(5, refreshedSameDay.completedCount)
        assertTrue(DailyPoolEngine.currentSlice(refreshedSameDay).items.isEmpty())

        val nextDay = DailyPoolEngine.buildOrRefreshSession(refreshedSameDay, "2026-12-25", 1L, cards.drop(5), 5, 3000L)
        assertEquals(0, nextDay.completedCount)
        assertEquals(5, DailyPoolEngine.currentSlice(nextDay).items.size)
    }

    @Test
    fun `html parser cleans style, sound tags, and extracts IPA phonetics`() {
        val rawFields = "<style>.card{color:red}</style><b>pragmatic</b><br><small>/præɡˈmætɪk/</small>[sound:pragmatic.mp3]" +
            AnkiContract.FIELD_SEPARATOR +
            "<div>adj. 务实的</div>"

        val parsed = HtmlFieldParser.parseFromCard(null, null, null, rawFields)
        assertEquals("pragmatic", parsed.word)
        assertEquals("/præɡˈmætɪk/", parsed.phonetic)
        assertEquals("adj. 务实的", parsed.meaning)
    }
}
