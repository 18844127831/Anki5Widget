package io.github.anki5widget.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.roundToInt

data class UndoSnapshot(
    val dateKey: String,
    val wordId: Long,
    val word: String,
    val statusCode: Int,
    val easeFactor: Double,
    val stability: Double,
    val difficulty: Double,
    val streak: Int,
    val lapseCount: Int,
    val intervalDays: Int,
    val dueEpochDay: Long,
    val lastReviewedAt: Long,
    val planCompleted: Int,
    val planFirstRating: Int,
    val planHadLapse: Int,
    val planSortOrder: Int,
)

/**
 * Local SQLite persistence for vocabulary items, FSRS-5 memory parameters,
 * and daily 50-word schedules (survives app restarts and device reboots).
 */
class LocalVocabDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE vocab (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                word TEXT NOT NULL UNIQUE COLLATE NOCASE,
                phonetic TEXT NOT NULL DEFAULT '',
                pos TEXT NOT NULL DEFAULT '',
                meaning TEXT NOT NULL,
                example_en TEXT NOT NULL DEFAULT '',
                example_zh TEXT NOT NULL DEFAULT '',
                status INTEGER NOT NULL DEFAULT 0,
                ease_factor REAL NOT NULL DEFAULT 2.5,
                stability REAL NOT NULL DEFAULT 0.0,
                difficulty REAL NOT NULL DEFAULT 5.0,
                streak INTEGER NOT NULL DEFAULT 0,
                lapse_count INTEGER NOT NULL DEFAULT 0,
                interval_days INTEGER NOT NULL DEFAULT 0,
                due_epoch_day INTEGER NOT NULL DEFAULT 0,
                last_reviewed_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE daily_plan (
                date_key TEXT NOT NULL,
                word_id INTEGER NOT NULL,
                was_new INTEGER NOT NULL DEFAULT 1,
                completed INTEGER NOT NULL DEFAULT 0,
                first_rating INTEGER NOT NULL DEFAULT 0,
                had_lapse INTEGER NOT NULL DEFAULT 0,
                sort_order INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (date_key, word_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_vocab_due ON vocab(status, due_epoch_day)")
        seedInitial50(db)
        seedBundled8000(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            seedBundled8000(db)
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE vocab ADD COLUMN stability REAL NOT NULL DEFAULT 0.0") }
            runCatching { db.execSQL("ALTER TABLE vocab ADD COLUMN difficulty REAL NOT NULL DEFAULT 5.0") }
            // Smoothly seed FSRS stability/difficulty for any cards already reviewed under SM-2
            db.execSQL(
                """
                UPDATE vocab
                SET stability = CASE WHEN interval_days > 0 THEN interval_days * 1.0 ELSE 1.0 END,
                    difficulty = 5.0
                WHERE status != 0 AND stability <= 0.0
                """.trimIndent()
            )
        }
    }

    private fun seedBundled8000(db: SQLiteDatabase) {
        try {
            appContext.assets.open(BUNDLED_ASSET_NAME).use { rawStream ->
                BufferedReader(InputStreamReader(rawStream, Charsets.UTF_8)).use { reader ->
                    val stmt = db.compileStatement(
                        """
                        INSERT OR IGNORE INTO vocab
                        (word, phonetic, pos, meaning, example_en, example_zh, status, ease_factor, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at)
                        VALUES (?, ?, ?, ?, '', '', 0, 2.5, 0, 0, 0, 0, 0)
                        """.trimIndent()
                    )
                    db.beginTransaction()
                    try {
                        var line = reader.readLine()
                        while (line != null) {
                            val parts = line.split('\t')
                            if (parts.size >= 4) {
                                val word = parts[0].trim()
                                val meaning = parts[3].trim()
                                if (word.isNotEmpty() && meaning.isNotEmpty()) {
                                    stmt.clearBindings()
                                    stmt.bindString(1, word)
                                    stmt.bindString(2, parts[1].trim())
                                    stmt.bindString(3, parts[2].trim())
                                    stmt.bindString(4, meaning)
                                    stmt.executeInsert()
                                }
                            }
                            line = reader.readLine()
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                        stmt.close()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e("LocalVocabDatabase", "Failed to seed bundled 8000 vocab", t)
        }
    }

    private fun seedInitial50(db: SQLiteDatabase) {
        db.beginTransaction()
        try {
            for (seed in StarterVocabulary.entries) {
                val cv = ContentValues().apply {
                    put("word", seed.word)
                    put("phonetic", seed.phonetic)
                    put("pos", seed.pos)
                    put("meaning", seed.meaning)
                    put("example_en", seed.exampleEn)
                    put("example_zh", seed.exampleZh)
                    put("status", CardStatus.NEW.code)
                    put("ease_factor", 2.5)
                    put("streak", 0)
                    put("lapse_count", 0)
                    put("interval_days", 0)
                    put("due_epoch_day", 0L)
                    put("last_reviewed_at", 0L)
                }
                db.insertWithOnConflict("vocab", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    data class TodaySnapshot(
        val allPlannedCards: List<WordCard>,
        val masteredKeys: Set<String>,
        val againKeys: Set<String>,
        val stats: DailyCompletionStats,
    )

    /**
     * Ensures today's plan exists (strictly capped at [dailyLimit], reviews prioritized over new words),
     * and returns the current live snapshot + daily statistics.
     */
    @Synchronized
    fun loadOrCreateTodaySnapshot(
        dateKey: String,
        todayEpochDay: Long,
        dailyLimit: Int,
    ): TodaySnapshot {
        val db = writableDatabase
        val existingCount = countDailyPlan(db, dateKey)
        if (existingCount == 0) {
            val allRecords = queryAllVocab(db)
            val selected = Sm2Scheduler.selectDailyPlan(allRecords, todayEpochDay, dailyLimit)
            db.beginTransaction()
            try {
                selected.forEachIndexed { idx, rec ->
                    val cv = ContentValues().apply {
                        put("date_key", dateKey)
                        put("word_id", rec.id)
                        put("was_new", if (rec.status == CardStatus.NEW) 1 else 0)
                        put("completed", 0)
                        put("first_rating", 0)
                        put("had_lapse", 0)
                        put("sort_order", idx)
                    }
                    db.insertWithOnConflict("daily_plan", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } else {
            // If user increased dailyLimit BEFORE finishing today, top up only when not yet completed
            val completedSoFar = countCompletedInPlan(db, dateKey)
            if (existingCount < dailyLimit && completedSoFar < existingCount) {
                topUpDailyPlan(db, dateKey, todayEpochDay, dailyLimit - existingCount)
            }
        }

        return readSnapshot(db, dateKey, todayEpochDay)
    }

    /**
     * Appends one manual extra-practice batch (e.g. +5 words) ONLY when explicitly requested by user.
     */
    @Synchronized
    fun addExtraPracticeBatch(
        dateKey: String,
        todayEpochDay: Long,
        batchSize: Int,
    ): Int {
        val db = writableDatabase
        return topUpDailyPlan(db, dateKey, todayEpochDay, batchSize.coerceIn(1, 20))
    }

    private fun topUpDailyPlan(
        db: SQLiteDatabase,
        dateKey: String,
        todayEpochDay: Long,
        extraSlots: Int,
    ): Int {
        if (extraSlots <= 0) return 0
        val alreadyPlannedIds = mutableSetOf<Long>()
        var maxOrder = 0
        db.rawQuery(
            "SELECT word_id, sort_order FROM daily_plan WHERE date_key = ?",
            arrayOf(dateKey)
        ).use { c ->
            while (c.moveToNext()) {
                alreadyPlannedIds.add(c.getLong(0))
                maxOrder = maxOf(maxOrder, c.getInt(1))
            }
        }

        val candidates = queryAllVocab(db).filter { it.id !in alreadyPlannedIds }
        val additions = Sm2Scheduler.selectDailyPlan(candidates, todayEpochDay, extraSlots)
        if (additions.isEmpty()) return 0

        db.beginTransaction()
        try {
            additions.forEachIndexed { idx, rec ->
                val cv = ContentValues().apply {
                    put("date_key", dateKey)
                    put("word_id", rec.id)
                    put("was_new", if (rec.status == CardStatus.NEW) 1 else 0)
                    put("completed", 0)
                    put("first_rating", 0)
                    put("had_lapse", 0)
                    put("sort_order", maxOrder + 1 + idx)
                }
                db.insertWithOnConflict("daily_plan", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return additions.size
    }

    /**
     * Records user feedback (UNKNOWN / FUZZY / KNOWN), updates FSRS-5 memory state,
     * and returns a feedback label + UndoSnapshot for instant 1-tap regret recovery.
     */
    @Synchronized
    fun submitRatingWithUndo(
        dateKey: String,
        todayEpochDay: Long,
        wordId: Long,
        rating: ReviewRating,
        nowMillis: Long = System.currentTimeMillis(),
    ): Pair<String, UndoSnapshot?> {
        val db = writableDatabase
        val record = queryVocabById(db, wordId) ?: return ("词条不存在" to null)

        var prevCompleted = 0
        var firstRating = 0
        var hadLapse = false
        var prevSortOrder = 0
        var maxOrder = 0

        db.rawQuery(
            "SELECT completed, first_rating, had_lapse, sort_order FROM daily_plan WHERE date_key = ? AND word_id = ?",
            arrayOf(dateKey, wordId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                prevCompleted = c.getInt(0)
                firstRating = c.getInt(1)
                hadLapse = c.getInt(2) == 1
                prevSortOrder = c.getInt(3)
            }
        }
        db.rawQuery(
            "SELECT COALESCE(MAX(sort_order), 0) FROM daily_plan WHERE date_key = ?",
            arrayOf(dateKey)
        ).use { c ->
            if (c.moveToFirst()) maxOrder = c.getInt(0)
        }

        val undo = UndoSnapshot(
            dateKey = dateKey,
            wordId = record.id,
            word = record.word,
            statusCode = record.status.code,
            easeFactor = record.easeFactor,
            stability = record.stability,
            difficulty = record.difficulty,
            streak = record.streak,
            lapseCount = record.lapseCount,
            intervalDays = record.intervalDays,
            dueEpochDay = record.dueEpochDay,
            lastReviewedAt = record.lastReviewedAt,
            planCompleted = prevCompleted,
            planFirstRating = firstRating,
            planHadLapse = if (hadLapse) 1 else 0,
            planSortOrder = prevSortOrder,
        )

        val (updatedRecord, _) = Sm2Scheduler.applyRating(
            record = record,
            rating = rating,
            todayEpochDay = todayEpochDay,
            nowMillis = nowMillis,
            hadLapseToday = hadLapse,
        )

        db.beginTransaction()
        try {
            val vocabCv = ContentValues().apply {
                put("status", updatedRecord.status.code)
                put("ease_factor", updatedRecord.easeFactor)
                put("stability", updatedRecord.stability)
                put("difficulty", updatedRecord.difficulty)
                put("streak", updatedRecord.streak)
                put("lapse_count", updatedRecord.lapseCount)
                put("interval_days", updatedRecord.intervalDays)
                put("due_epoch_day", updatedRecord.dueEpochDay)
                put("last_reviewed_at", updatedRecord.lastReviewedAt)
            }
            db.update("vocab", vocabCv, "id = ?", arrayOf(wordId.toString()))

            val planCv = ContentValues().apply {
                if (firstRating == 0) {
                    put("first_rating", rating.code)
                }
                if (rating == ReviewRating.UNKNOWN) {
                    put("had_lapse", 1)
                    put("completed", 0)
                    put("sort_order", maxOrder + 1)
                } else {
                    put("completed", 1)
                }
            }
            db.update(
                "daily_plan",
                planCv,
                "date_key = ? AND word_id = ?",
                arrayOf(dateKey, wordId.toString())
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        val msg = when (rating) {
            ReviewRating.UNKNOWN -> "不认识 · 今日回炉：${record.word}"
            ReviewRating.FUZZY -> "模糊 · ${updatedRecord.intervalDays} 天后复习：${record.word}"
            ReviewRating.KNOWN -> "认识 · ${updatedRecord.intervalDays} 天后复习：${record.word}"
        }
        return msg to undo
    }

    /**
     * Restores exact pre-rating FSRS-5 memory record & daily_plan row when user taps Undo.
     */
    @Synchronized
    fun restoreUndo(snap: UndoSnapshot): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val vocabCv = ContentValues().apply {
                put("status", snap.statusCode)
                put("ease_factor", snap.easeFactor)
                put("stability", snap.stability)
                put("difficulty", snap.difficulty)
                put("streak", snap.streak)
                put("lapse_count", snap.lapseCount)
                put("interval_days", snap.intervalDays)
                put("due_epoch_day", snap.dueEpochDay)
                put("last_reviewed_at", snap.lastReviewedAt)
            }
            db.update("vocab", vocabCv, "id = ?", arrayOf(snap.wordId.toString()))

            val planCv = ContentValues().apply {
                put("completed", snap.planCompleted)
                put("first_rating", snap.planFirstRating)
                put("had_lapse", snap.planHadLapse)
                put("sort_order", snap.planSortOrder)
            }
            db.update(
                "daily_plan",
                planCv,
                "date_key = ? AND word_id = ?",
                arrayOf(snap.dateKey, snap.wordId.toString())
            )
            db.setTransactionSuccessful()
            return true
        } catch (t: Throwable) {
            Log.e("LocalVocabDatabase", "Failed to restore undo", t)
            return false
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Queries user's Mistake / Difficult deck for standalone flashcard practice:
     * Priority: words with lapses (lapse_count > 0), LEARNING status, or high FSRS difficulty (>= 5.5).
     * Falls back to recently studied words if no mistakes exist yet.
     * Returns Pair<Cards, IsGenuineMistakes>.
     */
    @Synchronized
    fun queryMistakeDeckForPractice(limit: Int = 50): Pair<List<VocabRecord>, Boolean> {
        val db = readableDatabase
        val hard = mutableListOf<VocabRecord>()
        db.rawQuery(
            """
            SELECT id, word, phonetic, pos, meaning, example_en, example_zh,
                   status, ease_factor, stability, difficulty, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at
            FROM vocab
            WHERE status != 0 AND (lapse_count > 0 OR status = 1 OR difficulty >= 5.5)
            ORDER BY lapse_count DESC, difficulty DESC, last_reviewed_at ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) hard.add(readVocabRow(c))
        }
        if (hard.isNotEmpty()) return hard to true

        val studied = mutableListOf<VocabRecord>()
        db.rawQuery(
            """
            SELECT id, word, phonetic, pos, meaning, example_en, example_zh,
                   status, ease_factor, stability, difficulty, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at
            FROM vocab
            WHERE status != 0
            ORDER BY difficulty DESC, last_reviewed_at ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) studied.add(readVocabRow(c))
        }
        return studied to false
    }

    /**
     * Updates FSRS-5 memory parameters from standalone Mistake Flashcard practice
     * WITHOUT modifying today's daily_plan (never consumes the daily 50-word quota).
     */
    @Synchronized
    fun applyMistakePracticeRating(
        wordId: Long,
        remembered: Boolean,
        todayEpochDay: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): VocabRecord? {
        val db = writableDatabase
        val record = queryVocabById(db, wordId) ?: return null
        val rating = if (remembered) ReviewRating.KNOWN else ReviewRating.UNKNOWN
        val (updated, _) = Sm2Scheduler.applyRating(
            record = record,
            rating = rating,
            todayEpochDay = todayEpochDay,
            nowMillis = nowMillis,
            hadLapseToday = !remembered,
        )
        val cv = ContentValues().apply {
            put("status", updated.status.code)
            put("ease_factor", updated.easeFactor)
            put("stability", updated.stability)
            put("difficulty", updated.difficulty)
            put("streak", updated.streak)
            put("lapse_count", updated.lapseCount)
            put("interval_days", updated.intervalDays)
            put("due_epoch_day", updated.dueEpochDay)
            put("last_reviewed_at", updated.lastReviewedAt)
        }
        db.update("vocab", cv, "id = ?", arrayOf(wordId.toString()))
        return updated
    }

    /**
     * Searches across all 8,000+ words (when [query] is non-blank), or lists user's most
     * difficult / lapsed / recently reviewed words (when [query] is blank).
     */
    @Synchronized
    fun searchOrListDifficult(query: String, limit: Int = 40): List<VocabRecord> {
        val db = readableDatabase
        val q = query.trim()
        val list = mutableListOf<VocabRecord>()
        val cursor = if (q.isEmpty()) {
            db.rawQuery(
                """
                SELECT id, word, phonetic, pos, meaning, example_en, example_zh,
                       status, ease_factor, stability, difficulty, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at
                FROM vocab
                WHERE status != 0
                ORDER BY lapse_count DESC, difficulty DESC, last_reviewed_at DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(limit.toString())
            )
        } else {
            val pattern = "%$q%"
            db.rawQuery(
                """
                SELECT id, word, phonetic, pos, meaning, example_en, example_zh,
                       status, ease_factor, stability, difficulty, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at
                FROM vocab
                WHERE word LIKE ? OR meaning LIKE ?
                ORDER BY CASE WHEN lower(word) = lower(?) THEN 0 WHEN lower(word) LIKE lower(?) THEN 1 ELSE 2 END, id ASC
                LIMIT ?
                """.trimIndent(),
                arrayOf(pattern, pattern, q, "$q%", limit.toString())
            )
        }
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(readVocabRow(c))
            }
        }
        return list
    }

    /**
     * Imports JSON or CSV vocabulary batches with automatic case-insensitive deduplication
     * and elementary basic-word blacklist filtering.
     */
    @Synchronized
    fun importRawVocabulary(
        rawContent: String,
        enforceBasicBlacklist: Boolean = true,
        dateKey: String? = null,
        todayEpochDay: Long = 0L,
        dailyLimit: Int = 50,
    ): ImportSummary {
        val db = writableDatabase
        val parsed = VocabImporter.parseRawContent(rawContent)
        val existingLower = mutableSetOf<String>()
        db.rawQuery("SELECT word FROM vocab", null).use { c ->
            while (c.moveToNext()) {
                existingLower.add(c.getString(0).trim().lowercase(Locale.US))
            }
        }

        val (accepted, dupCount, basicCount) = VocabImporter.filterCandidates(
            candidates = parsed,
            existingWordsLower = existingLower,
            enforceBasicBlacklist = enforceBasicBlacklist,
        )

        var inserted = 0
        if (accepted.isNotEmpty()) {
            db.beginTransaction()
            try {
                for (item in accepted) {
                    val cv = ContentValues().apply {
                        put("word", item.word.trim())
                        put("phonetic", item.phonetic.trim())
                        put("pos", item.pos.trim())
                        put("meaning", item.meaning.trim())
                        put("example_en", item.exampleEn.trim())
                        put("example_zh", item.exampleZh.trim())
                        put("status", CardStatus.NEW.code)
                        put("ease_factor", 2.5)
                        put("streak", 0)
                        put("lapse_count", 0)
                        put("interval_days", 0)
                        put("due_epoch_day", 0L)
                        put("last_reviewed_at", 0L)
                    }
                    val rowId = db.insertWithOnConflict("vocab", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                    if (rowId > 0L) inserted++
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        if (dateKey != null && inserted > 0) {
            val currentPlanned = countDailyPlan(db, dateKey)
            val completed = countCompletedInPlan(db, dateKey)
            if (currentPlanned in 1 until dailyLimit && completed < currentPlanned) {
                topUpDailyPlan(db, dateKey, todayEpochDay, dailyLimit - currentPlanned)
            }
        }

        val total = countTotalVocab(db)
        return ImportSummary(
            addedCount = inserted,
            skippedDuplicateCount = dupCount,
            skippedBasicCount = basicCount,
            totalInDb = total,
        )
    }

    @Synchronized
    fun totalVocabCount(): Int = countTotalVocab(readableDatabase)

    private fun readSnapshot(
        db: SQLiteDatabase,
        dateKey: String,
        todayEpochDay: Long,
    ): TodaySnapshot {
        val cards = mutableListOf<WordCard>()
        val mastered = mutableSetOf<String>()
        val again = mutableSetOf<String>()

        var totalPlanned = 0
        var completedCount = 0
        var newCompleted = 0
        var reviewCompleted = 0
        var smoothMasteredCount = 0

        val sql = """
            SELECT v.id, v.word, v.phonetic, v.pos, v.meaning, v.example_en, v.example_zh,
                   v.interval_days, dp.was_new, dp.completed, dp.first_rating, dp.had_lapse
            FROM daily_plan dp
            JOIN vocab v ON v.id = dp.word_id
            WHERE dp.date_key = ?
            ORDER BY dp.sort_order ASC
        """.trimIndent()

        db.rawQuery(sql, arrayOf(dateKey)).use { c ->
            while (c.moveToNext()) {
                totalPlanned++
                val id = c.getLong(0)
                val word = c.getString(1)
                val phonetic = c.getString(2)
                val pos = c.getString(3)
                val rawMeaning = c.getString(4)
                val exEn = c.getString(5)
                val exZh = c.getString(6)
                val ivl = c.getInt(7)
                val wasNew = c.getInt(8) == 1
                val isDone = c.getInt(9) == 1
                val firstRating = c.getInt(10)
                val hadLapse = c.getInt(11) == 1

                val fullMeaning = if (pos.isNotBlank() && !rawMeaning.startsWith(pos)) {
                    "$pos $rawMeaning"
                } else {
                    rawMeaning
                }
                val card = WordCard(
                    noteId = id,
                    cardOrd = 0,
                    word = word,
                    phonetic = phonetic,
                    pos = pos,
                    meaning = fullMeaning,
                    exampleEn = exEn,
                    exampleZh = exZh,
                    intervalDays = ivl,
                    isNewToday = wasNew,
                    isPreview = false,
                )
                cards.add(card)
                if (isDone) {
                    mastered.add(card.key)
                    completedCount++
                    if (wasNew) newCompleted++ else reviewCompleted++
                    if (!hadLapse && firstRating != ReviewRating.UNKNOWN.code) {
                        smoothMasteredCount++
                    }
                } else if (hadLapse) {
                    again.add(card.key)
                }
            }
        }

        val masteryPct = if (completedCount > 0) {
            ((smoothMasteredCount * 100.0) / completedCount).roundToInt().coerceIn(0, 100)
        } else {
            100
        }

        var tomorrowDue = 0
        db.rawQuery(
            "SELECT COUNT(*) FROM vocab WHERE status != 0 AND due_epoch_day <= ?",
            arrayOf((todayEpochDay + 1L).toString())
        ).use { c ->
            if (c.moveToFirst()) tomorrowDue = c.getInt(0)
        }

        val totalVocab = countTotalVocab(db)
        var learnedVocab = 0
        db.rawQuery("SELECT COUNT(*) FROM vocab WHERE status != 0", null).use { c ->
            if (c.moveToFirst()) learnedVocab = c.getInt(0)
        }

        return TodaySnapshot(
            allPlannedCards = cards,
            masteredKeys = mastered,
            againKeys = again,
            stats = DailyCompletionStats(
                totalPlanned = totalPlanned,
                completedCount = completedCount,
                newCompleted = newCompleted,
                reviewCompleted = reviewCompleted,
                masteryRatePercent = masteryPct,
                tomorrowDueCount = tomorrowDue,
                totalVocabCount = totalVocab,
                learnedVocabCount = learnedVocab,
            ),
        )
    }

    private fun countDailyPlan(db: SQLiteDatabase, dateKey: String): Int {
        db.rawQuery("SELECT COUNT(*) FROM daily_plan WHERE date_key = ?", arrayOf(dateKey)).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun countCompletedInPlan(db: SQLiteDatabase, dateKey: String): Int {
        db.rawQuery(
            "SELECT COUNT(*) FROM daily_plan WHERE date_key = ? AND completed = 1",
            arrayOf(dateKey)
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun countTotalVocab(db: SQLiteDatabase): Int {
        db.rawQuery("SELECT COUNT(*) FROM vocab", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun queryVocabById(db: SQLiteDatabase, id: Long): VocabRecord? {
        db.rawQuery(
            """
            SELECT id, word, phonetic, pos, meaning, example_en, example_zh,
                   status, ease_factor, stability, difficulty, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at
            FROM vocab WHERE id = ?
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            return if (c.moveToFirst()) readVocabRow(c) else null
        }
    }

    private fun queryAllVocab(db: SQLiteDatabase): List<VocabRecord> {
        val list = mutableListOf<VocabRecord>()
        db.rawQuery(
            """
            SELECT id, word, phonetic, pos, meaning, example_en, example_zh,
                   status, ease_factor, stability, difficulty, streak, lapse_count, interval_days, due_epoch_day, last_reviewed_at
            FROM vocab ORDER BY id ASC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(readVocabRow(c))
            }
        }
        return list
    }

    private fun readVocabRow(c: android.database.Cursor): VocabRecord = VocabRecord(
        id = c.getLong(0),
        word = c.getString(1),
        phonetic = c.getString(2),
        pos = c.getString(3),
        meaning = c.getString(4),
        exampleEn = c.getString(5),
        exampleZh = c.getString(6),
        status = CardStatus.fromCode(c.getInt(7)),
        easeFactor = c.getDouble(8),
        stability = c.getDouble(9),
        difficulty = c.getDouble(10),
        streak = c.getInt(11),
        lapseCount = c.getInt(12),
        intervalDays = c.getInt(13),
        dueEpochDay = c.getLong(14),
        lastReviewedAt = c.getLong(15),
    )

    companion object {
        private const val DB_NAME = "anki5_vocab.db"
        private const val DB_VERSION = 4
        private const val BUNDLED_ASSET_NAME = "vocab_8000.tsv"

        @Volatile
        private var instance: LocalVocabDatabase? = null

        fun getInstance(context: Context): LocalVocabDatabase =
            instance ?: synchronized(this) {
                instance ?: LocalVocabDatabase(context).also { instance = it }
            }
    }
}
