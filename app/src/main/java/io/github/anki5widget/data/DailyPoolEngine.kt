package io.github.anki5widget.data

import kotlin.math.ceil

/**
 * Pure, deterministic state engine for the configurable daily cycling pool
 * (default 50 words/day, configurable 1–8 words per batch).
 */
object DailyPoolEngine {
    const val DEFAULT_PAGE_SIZE = 5
    const val MAX_PAGE_SIZE = 8

    data class PageSlice(
        val items: List<WordCard>,
        val currentBatch: Int, // 1-based for display
        val totalBatches: Int,
        val normalizedIndex: Int,
    )

    fun buildOrRefreshSession(
        existing: DailySessionState?,
        todayKey: String,
        deckId: Long,
        freshCards: List<WordCard>,
        dailyLimit: Int,
        nowMillis: Long,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): DailySessionState {
        val capped = freshCards.take(dailyLimit.coerceIn(5, 200))
        if (existing == null || existing.dateKey != todayKey || existing.deckId != deckId) {
            return DailySessionState(
                dateKey = todayKey,
                deckId = deckId,
                pool = capped,
                masteredKeys = emptySet(),
                againKeys = emptySet(),
                revealedKeys = emptySet(),
                batchIndex = 0,
                revealAll = false,
                lastSyncMillis = nowMillis,
            )
        }

        // Same day & same deck: once today's quota is reached, lock as completed until midnight
        if (existing.completedCount >= dailyLimit) {
            return existing.copy(
                lastSyncMillis = nowMillis,
                lastFeedback = "当日任务已完成",
            )
        }

        val existingByKey = existing.pool.associateBy { it.key }.toMutableMap()
        val merged = mutableListOf<WordCard>()
        val seen = mutableSetOf<String>()

        for (card in existing.pool) {
            if (card.key in existing.masteredKeys && seen.add(card.key)) {
                merged.add(card)
            }
        }
        for (card in capped) {
            if (merged.size >= dailyLimit) break
            if (seen.add(card.key)) {
                merged.add(card)
            }
        }
        for (card in existing.pool) {
            if (merged.size >= dailyLimit) break
            if (seen.add(card.key)) {
                merged.add(existingByKey[card.key] ?: card)
            }
        }

        val next = existing.copy(
            pool = merged,
            lastSyncMillis = nowMillis,
        )
        val totalBatches = totalBatchCount(next.activeCards.size, pageSize)
        val safeIdx = if (totalBatches == 0) 0 else next.batchIndex % totalBatches
        return next.copy(batchIndex = safeIdx)
    }

    fun totalBatchCount(activeCount: Int, pageSize: Int = DEFAULT_PAGE_SIZE): Int {
        if (activeCount <= 0) return 0
        val size = pageSize.coerceIn(1, MAX_PAGE_SIZE)
        return ceil(activeCount.toDouble() / size).toInt()
    }

    fun currentSlice(state: DailySessionState, pageSize: Int = DEFAULT_PAGE_SIZE): PageSlice {
        val size = pageSize.coerceIn(1, MAX_PAGE_SIZE)
        val active = state.activeCards
        val total = totalBatchCount(active.size, size)
        if (total == 0) {
            return PageSlice(emptyList(), currentBatch = 0, totalBatches = 0, normalizedIndex = 0)
        }
        val safeIdx = ((state.batchIndex % total) + total) % total
        val start = safeIdx * size
        val end = minOf(start + size, active.size)
        return PageSlice(
            items = active.subList(start, end),
            currentBatch = safeIdx + 1,
            totalBatches = total,
            normalizedIndex = safeIdx,
        )
    }

    fun nextBatch(state: DailySessionState, pageSize: Int = DEFAULT_PAGE_SIZE): DailySessionState {
        val total = totalBatchCount(state.activeCards.size, pageSize)
        if (total <= 1) return state.copy(revealedKeys = emptySet(), lastFeedback = "")
        val nextIdx = (state.batchIndex + 1) % total
        return state.copy(
            batchIndex = nextIdx,
            revealedKeys = emptySet(),
            lastFeedback = "",
        )
    }

    /**
     * Accordion reveal: tapping a word expands only that row (collapsing any previously
     * expanded one); tapping the same word again collapses it.
     */
    fun toggleReveal(state: DailySessionState, cardKey: String): DailySessionState {
        val updated = if (cardKey in state.revealedKeys) emptySet() else setOf(cardKey)
        return state.copy(revealedKeys = updated, revealAll = false)
    }

    fun toggleRevealAll(state: DailySessionState): DailySessionState =
        state.copy(revealAll = !state.revealAll, revealedKeys = emptySet())

    fun markReviewed(
        state: DailySessionState,
        cardKey: String,
        remembered: Boolean,
        feedback: String = "",
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): DailySessionState {
        val target = state.pool.firstOrNull { it.key == cardKey } ?: return state
        return if (remembered) {
            val newMastered = state.masteredKeys + cardKey
            val newAgain = state.againKeys - cardKey
            val newRevealed = state.revealedKeys - cardKey
            val remainingCount = state.pool.count { it.key !in newMastered }
            val newTotal = totalBatchCount(remainingCount, pageSize)
            val safeIdx = if (newTotal == 0) 0 else state.batchIndex.coerceAtMost(newTotal - 1)
            state.copy(
                masteredKeys = newMastered,
                againKeys = newAgain,
                revealedKeys = newRevealed,
                batchIndex = safeIdx,
                lastFeedback = feedback.ifBlank { "已记住 · ${target.word}" },
            )
        } else {
            val reordered = state.pool.filter { it.key != cardKey } + target
            val newAgain = state.againKeys + cardKey
            val newRevealed = state.revealedKeys - cardKey
            val remainingCount = reordered.count { it.key !in state.masteredKeys }
            val newTotal = totalBatchCount(remainingCount, pageSize)
            val safeIdx = if (newTotal == 0) 0 else state.batchIndex.coerceAtMost(newTotal - 1)
            state.copy(
                pool = reordered,
                againKeys = newAgain,
                revealedKeys = newRevealed,
                batchIndex = safeIdx,
                lastFeedback = feedback.ifBlank { "待巩固 · ${target.word}" },
            )
        }
    }

    /**
     * Parses multi-line user input into CustomWordEntry items.
     * Supports:
     *   word | /phonetic/ | meaning
     *   word | meaning
     *   word - meaning  /  word：meaning  /  word<TAB>meaning  /  word meaning
     */
    fun parseCustomWords(rawText: String): List<CustomWordEntry> {
        val results = mutableListOf<CustomWordEntry>()
        for (rawLine in rawText.lines()) {
            val line = rawLine.trim()
            if (line.isBlank()) continue

            if (line.contains("|") || line.contains("｜")) {
                val parts = line.split(Regex("[|｜]")).map { it.trim() }.filter { it.isNotEmpty() }
                when {
                    parts.size >= 3 -> results.add(CustomWordEntry(parts[0], parts[1], parts.drop(2).joinToString(" ")))
                    parts.size == 2 -> results.add(CustomWordEntry(parts[0], "", parts[1]))
                    parts.size == 1 -> results.add(CustomWordEntry(parts[0], "", "自定义单词"))
                }
                continue
            }

            if (line.contains("\t")) {
                val parts = line.split("\t").map { it.trim() }.filter { it.isNotEmpty() }
                when {
                    parts.size >= 3 -> results.add(CustomWordEntry(parts[0], parts[1], parts.drop(2).joinToString(" ")))
                    parts.size == 2 -> results.add(CustomWordEntry(parts[0], "", parts[1]))
                    parts.size == 1 -> results.add(CustomWordEntry(parts[0], "", "自定义单词"))
                }
                continue
            }

            val sepMatch = Regex("^([A-Za-z][A-Za-z0-9'\\-\\s]{0,40}?)\\s*[-—:：]\\s*(.+)$").find(line)
            if (sepMatch != null) {
                results.add(CustomWordEntry(sepMatch.groupValues[1].trim(), "", sepMatch.groupValues[2].trim()))
                continue
            }

            // Split English word/phrase from trailing Chinese/explanation by whitespace
            val spaceMatch = Regex("^([A-Za-z][A-Za-z0-9'\\-]*(?:\\s+[A-Za-z][A-Za-z0-9'\\-]*){0,2})\\s+(.+)$").find(line)
            if (spaceMatch != null) {
                results.add(CustomWordEntry(spaceMatch.groupValues[1].trim(), "", spaceMatch.groupValues[2].trim()))
            } else {
                results.add(CustomWordEntry(line, "", "自定义单词"))
            }
        }
        return results
    }
}
