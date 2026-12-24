package io.github.anki5widget.data

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class CardStatus(val code: Int) {
    NEW(0),
    LEARNING(1),
    REVIEW(2);

    companion object {
        fun fromCode(code: Int): CardStatus = entries.firstOrNull { it.code == code } ?: NEW
    }
}

enum class ReviewRating(val code: Int, val label: String) {
    UNKNOWN(1, "不认识"), // FSRS Again(1): 当天回炉 + 稳定性重算 + 明天必复习
    FUZZY(2, "模糊"),     // FSRS Hard(2):  今日过关 + 降低难度惩罚并缩短复习间隔
    KNOWN(3, "认识");     // FSRS Good(3):  今日过关 + 按 FSRS-5 DSR 曲线计算最佳间隔
}

data class VocabRecord(
    val id: Long,
    val word: String,
    val phonetic: String,
    val pos: String,
    val meaning: String,
    val exampleEn: String,
    val exampleZh: String,
    val status: CardStatus = CardStatus.NEW,
    val easeFactor: Double = 2.5,      // Legacy field kept for DB backward compatibility
    val stability: Double = 0.0,       // FSRS-5 S: days for retrievability to fall from 100% to 90%
    val difficulty: Double = 5.0,      // FSRS-5 D: intrinsic card difficulty in [1.0, 10.0]
    val streak: Int = 0,
    val lapseCount: Int = 0,
    val intervalDays: Int = 0,
    val dueEpochDay: Long = 0L,
    val lastReviewedAt: Long = 0L,
) {
    fun toWordCard(isNewToday: Boolean = status == CardStatus.NEW): WordCard {
        val fullMeaning = if (pos.isNotBlank() && !meaning.startsWith(pos)) {
            "$pos $meaning"
        } else {
            meaning
        }
        return WordCard(
            noteId = id,
            cardOrd = 0,
            word = word,
            phonetic = phonetic,
            pos = pos,
            meaning = fullMeaning,
            exampleEn = exampleEn,
            exampleZh = exampleZh,
            intervalDays = intervalDays,
            isNewToday = isNewToday,
            isPreview = false,
        )
    }
}

data class DailyCompletionStats(
    val totalPlanned: Int,
    val completedCount: Int,
    val newCompleted: Int,
    val reviewCompleted: Int,
    val masteryRatePercent: Int,
    val tomorrowDueCount: Int,
    val totalVocabCount: Int,
    val learnedVocabCount: Int = 0,
) {
    val isDailyCompleted: Boolean
        get() = totalPlanned > 0 && completedCount >= totalPlanned
}

/**
 * Native FSRS-5 (Free Spaced Repetition Scheduler, DSR Model) + daily 50-word quota allocator.
 *
 * Models Difficulty (D), Stability (S), and power-law Retrievability R(t, S) = (1 + F * t / S)^(-0.5)
 * with 90% desired retention, 70/30 review-new daily balance cap, and deterministic interval fuzz.
 */
object Sm2Scheduler {

    // Official open-source FSRS-5 default 19 weights (MIT licensed)
    private val W = doubleArrayOf(
        0.40255, 1.18385, 3.173, 15.69105, // w0..w3: initial stability S0(Again/Hard/Good/Easy)
        7.1949, 0.5345, 1.4604, 0.0046,    // w4..w7: difficulty init, slope, delta, mean reversion
        1.54575, 0.1192, 1.01925,          // w8..w10: stability recall growth
        1.9395, 0.11, 0.29605, 2.2698,     // w11..w14: post-lapse forget stability
        0.2315, 2.9898,                    // w15..w16: Hard penalty & Easy bonus
        0.51655, 0.6621,                   // w17..w18: short-term stability params
    )

    private const val DECAY = -0.5
    private const val FACTOR = 19.0 / 81.0 // Ensures R(S, S) = 0.90 exactly
    private const val DESIRED_RETENTION = 0.90

    /**
     * FSRS-5 power-law forgetting curve: probability of recalling a card after [elapsedDays]
     * given current [stability] (days at 90% retention).
     */
    fun retrievability(elapsedDays: Double, stability: Double): Double {
        if (stability <= 0.0) return 0.0
        val t = elapsedDays.coerceAtLeast(0.0)
        return (1.0 + FACTOR * t / stability).pow(DECAY).coerceIn(0.0, 1.0)
    }

    /**
     * Converts FSRS stability into optimal next review interval (days) for [DESIRED_RETENTION].
     */
    fun nextIntervalDays(stability: Double, minDays: Int = 1, maxDays: Int = 3650): Int {
        val raw = (stability / FACTOR) * (DESIRED_RETENTION.pow(1.0 / DECAY) - 1.0)
        return raw.roundToInt().coerceIn(minDays, maxDays)
    }

    /**
     * Allocates today's strict daily quota (default 50) using FSRS-5 Retrievability urgency
     * and a 70/30 review-vs-new balance cap:
     * 1. Due cards are ranked by lowest current Retrievability R(t, S) (closest to forgetting first!).
     * 2. When unlearned NEW words remain, due reviews are capped at 70% (e.g. max 35 of 50),
     *    guaranteeing >= 30% fresh new words (e.g. 15 of 50) every day while keeping total == 50.
     * 3. If fewer new words remain than reserved slots, unused slots return to due reviews.
     */
    fun selectDailyPlan(
        allRecords: List<VocabRecord>,
        todayEpochDay: Long,
        dailyLimit: Int = 50,
        maxReviewRatio: Double = 0.70,
    ): List<VocabRecord> {
        val cap = dailyLimit.coerceIn(1, 200)
        val dueReviews = allRecords
            .filter { it.status != CardStatus.NEW && it.dueEpochDay <= todayEpochDay }
            .sortedWith(
                compareBy<VocabRecord> { rec ->
                    val s = effectiveStability(rec)
                    val elapsed = max(1.0, (todayEpochDay - (rec.dueEpochDay - rec.intervalDays)).toDouble())
                    retrievability(elapsed, s)
                }
                    .thenBy { it.dueEpochDay }
                    .thenByDescending { it.lapseCount }
                    .thenBy { it.id }
            )

        val allNewWords = allRecords
            .filter { it.status == CardStatus.NEW }
            .sortedBy { it.id }

        if (allNewWords.isEmpty()) {
            return dueReviews.take(cap)
        }

        val reviewCap = (cap * maxReviewRatio).roundToInt().coerceIn(1, cap)
        val reservedNewSlots = (cap - reviewCap).coerceAtMost(allNewWords.size)
        val allowedReviews = cap - reservedNewSlots

        val chosenReviews = dueReviews.take(allowedReviews)
        val newSlots = (cap - chosenReviews.size).coerceAtLeast(0)
        val chosenNew = allNewWords.take(newSlots)

        return chosenReviews + chosenNew
    }

    /**
     * Applies FSRS-5 DSR update for user feedback:
     * - UNKNOWN (Again=1): stays in today's active queue (re-queued), updates lapse stability & difficulty, due tomorrow.
     * - FUZZY   (Hard=2):  completed for today, applies FSRS Hard penalty & shortens interval.
     * - KNOWN   (Good=3):  completed for today, expands stability by FSRS-5 recall equation + deterministic fuzz.
     */
    fun applyRating(
        record: VocabRecord,
        rating: ReviewRating,
        todayEpochDay: Long,
        nowMillis: Long,
        hadLapseToday: Boolean = false,
    ): Pair<VocabRecord, Boolean> {
        val g = rating.code // 1=Again, 2=Hard, 3=Good
        val isFirstReview = record.status == CardStatus.NEW || record.stability <= 0.0

        val newDifficulty: Double
        val newStability: Double

        if (isFirstReview) {
            newStability = initialStability(g)
            newDifficulty = initialDifficulty(g)
        } else {
            val s = effectiveStability(record)
            val d = record.difficulty.coerceIn(1.0, 10.0)
            val lastDay = if (record.dueEpochDay > 0L && record.intervalDays > 0) {
                record.dueEpochDay - record.intervalDays
            } else {
                todayEpochDay - max(1, record.intervalDays)
            }
            val elapsed = max(1.0, (todayEpochDay - lastDay).toDouble())
            val r = retrievability(elapsed, s)

            newDifficulty = nextDifficulty(d, g)
            newStability = if (rating == ReviewRating.UNKNOWN) {
                nextForgetStability(newDifficulty, s, r)
            } else {
                nextRecallStability(newDifficulty, s, r, g)
            }
        }

        return when (rating) {
            ReviewRating.UNKNOWN -> {
                val updated = record.copy(
                    status = CardStatus.LEARNING,
                    stability = newStability,
                    difficulty = newDifficulty,
                    streak = 0,
                    lapseCount = record.lapseCount + 1,
                    intervalDays = 1,
                    dueEpochDay = todayEpochDay + 1L,
                    lastReviewedAt = nowMillis,
                )
                updated to false // Keep in today's active rotation until recalled
            }

            ReviewRating.FUZZY -> {
                val rawIvl = if (hadLapseToday) {
                    1
                } else {
                    nextIntervalDays(newStability, minDays = 1)
                }
                val updated = record.copy(
                    status = CardStatus.REVIEW,
                    stability = newStability,
                    difficulty = newDifficulty,
                    streak = max(1, record.streak),
                    intervalDays = rawIvl,
                    dueEpochDay = todayEpochDay + rawIvl,
                    lastReviewedAt = nowMillis,
                )
                updated to true
            }

            ReviewRating.KNOWN -> {
                if (hadLapseToday) {
                    val sShort = min(newStability, max(1.0, initialStability(2)))
                    val updated = record.copy(
                        status = CardStatus.REVIEW,
                        stability = sShort,
                        difficulty = newDifficulty,
                        streak = 1,
                        intervalDays = 1,
                        dueEpochDay = todayEpochDay + 1L,
                        lastReviewedAt = nowMillis,
                    )
                    updated to true
                } else {
                    val baseIvl = nextIntervalDays(newStability, minDays = 1)
                    // Deterministic Anki-style fuzz on multi-day intervals flattens future review waves
                    val fuzz = if (baseIvl >= 4) ((record.id % 3L).toInt() - 1) else 0
                    val finalIvl = (baseIvl + fuzz).coerceAtLeast(1)
                    val updated = record.copy(
                        status = CardStatus.REVIEW,
                        stability = newStability,
                        difficulty = newDifficulty,
                        streak = record.streak + 1,
                        intervalDays = finalIvl,
                        dueEpochDay = todayEpochDay + finalIvl,
                        lastReviewedAt = nowMillis,
                    )
                    updated to true
                }
            }
        }
    }

    private fun effectiveStability(record: VocabRecord): Double =
        if (record.stability > 0.0) record.stability else max(1.0, record.intervalDays.toDouble())

    private fun initialStability(grade: Int): Double =
        W[(grade - 1).coerceIn(0, 3)].coerceAtLeast(0.1)

    private fun initialDifficulty(grade: Int): Double =
        (W[4] - exp(W[5] * (grade - 1)) + 1.0).coerceIn(1.0, 10.0)

    private fun nextDifficulty(d: Double, grade: Int): Double {
        val deltaD = -W[6] * (grade - 3.0)
        val damped = d + deltaD * (10.0 - d) / 9.0
        val meanReverted = W[7] * initialDifficulty(4) + (1.0 - W[7]) * damped
        return meanReverted.coerceIn(1.0, 10.0)
    }

    private fun nextRecallStability(d: Double, s: Double, r: Double, grade: Int): Double {
        val hardPenalty = if (grade == 2) W[15] else 1.0
        val easyBonus = if (grade == 4) W[16] else 1.0
        val factor = exp(W[8]) *
            (11.0 - d) *
            s.pow(-W[9]) *
            (exp(W[10] * (1.0 - r)) - 1.0) *
            hardPenalty *
            easyBonus
        return (s * (1.0 + factor)).coerceAtLeast(0.1)
    }

    private fun nextForgetStability(d: Double, s: Double, r: Double): Double {
        val sPost = W[11] *
            d.pow(-W[12]) *
            ((s + 1.0).pow(W[13]) - 1.0) *
            exp(W[14] * (1.0 - r))
        return min(s, sPost).coerceAtLeast(0.1)
    }
}
