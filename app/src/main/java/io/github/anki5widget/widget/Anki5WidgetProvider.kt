package io.github.anki5widget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.github.anki5widget.R
import io.github.anki5widget.anki.AnkiContract
import io.github.anki5widget.anki.AnkiRepository
import io.github.anki5widget.anki.AnkiResult
import io.github.anki5widget.audio.WordSpeaker
import io.github.anki5widget.data.DailyPoolEngine
import io.github.anki5widget.data.DailySessionState
import io.github.anki5widget.data.DataSourceMode
import io.github.anki5widget.data.LocalVocabDatabase
import io.github.anki5widget.data.ReviewRating
import io.github.anki5widget.data.StarterVocabulary
import io.github.anki5widget.data.WidgetPreferences
import io.github.anki5widget.data.WidgetSettings
import io.github.anki5widget.data.WidgetTheme
import io.github.anki5widget.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class Anki5WidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val session = syncAndLoadSession(context, forceFetch = true)
                renderAll(context, appWidgetManager, appWidgetIds, session)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action !in CUSTOM_ACTIONS) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = WidgetPreferences(context)
                val repo = AnkiRepository(context)
                val localDb = LocalVocabDatabase.getInstance(context)
                val settings = prefs.loadSettings()
                val today = prefs.todayKey()
                val todayEpoch = prefs.todayEpochDay()

                var session = prefs.loadSession()
                    ?: syncAndLoadSession(context, forceFetch = true)

                if (session.dateKey != today) {
                    session = syncAndLoadSession(context, forceFetch = true)
                }

                when (action) {
                    ACTION_NEXT_BATCH -> {
                        prefs.saveUndo(null)
                        session = DailyPoolEngine.nextBatch(session, settings.pageSize)
                        prefs.saveSession(session)
                    }

                    ACTION_TOGGLE_REVEAL -> {
                        val key = intent.getStringExtra(EXTRA_CARD_KEY)
                        if (!key.isNullOrBlank()) {
                            val wasRevealed = !settings.defaultHideMeaning || session.revealAll || (key in session.revealedKeys)
                            val targetCard = session.pool.firstOrNull { it.key == key }
                            session = DailyPoolEngine.toggleReveal(session, key)
                            prefs.saveSession(session)

                            if (settings.autoSpeakOnReveal && targetCard != null && (!wasRevealed || !settings.defaultHideMeaning)) {
                                WordSpeaker.speak(context, targetCard.word, settings.accent)
                            }
                        }
                    }

                    ACTION_TOGGLE_ALL -> {
                        session = DailyPoolEngine.toggleRevealAll(session)
                        prefs.saveSession(session)
                    }

                    ACTION_SPEAK_WORD -> {
                        val key = intent.getStringExtra(EXTRA_CARD_KEY)
                        val targetCard = session.pool.firstOrNull { it.key == key }
                        if (targetCard != null) {
                            WordSpeaker.speak(context, targetCard.word, settings.accent, forceReplay = true)
                        }
                        return@launch // Replay audio only — keep expanded state & UI untouched
                    }

                    ACTION_UNDO -> {
                        if (settings.sourceMode == DataSourceMode.LOCAL_SM2) {
                            val undo = prefs.loadUndo(today)
                            if (undo != null && localDb.restoreUndo(undo)) {
                                prefs.saveUndo(null)
                                session = buildLocalSession(
                                    localDb = localDb,
                                    existing = session,
                                    today = today,
                                    todayEpoch = todayEpoch,
                                    settings = settings,
                                    feedback = "已撤回 · ${undo.word}",
                                )
                                prefs.saveSession(session)
                            }
                        }
                    }

                    ACTION_RATE_AGAIN, ACTION_RATE_FUZZY, ACTION_RATE_GOOD -> {
                        val key = intent.getStringExtra(EXTRA_CARD_KEY)
                        val rating = when (action) {
                            ACTION_RATE_AGAIN -> ReviewRating.UNKNOWN
                            ACTION_RATE_FUZZY -> ReviewRating.FUZZY
                            else -> ReviewRating.KNOWN
                        }
                        val target = session.pool.firstOrNull { it.key == key }
                        if (target != null) {
                            if (settings.sourceMode == DataSourceMode.LOCAL_SM2) {
                                val (feedback, undoSnap) = localDb.submitRatingWithUndo(
                                    dateKey = today,
                                    todayEpochDay = todayEpoch,
                                    wordId = target.noteId,
                                    rating = rating,
                                )
                                prefs.saveUndo(undoSnap)
                                session = buildLocalSession(
                                    localDb = localDb,
                                    existing = session.copy(revealedKeys = session.revealedKeys - target.key),
                                    today = today,
                                    todayEpoch = todayEpoch,
                                    settings = settings,
                                    feedback = feedback,
                                )
                                prefs.saveSession(session)
                            } else {
                                val remembered = rating != ReviewRating.UNKNOWN
                                val feedback = if (!target.isPreview) {
                                    val ease = when (rating) {
                                        ReviewRating.UNKNOWN -> AnkiContract.EASE_AGAIN
                                        ReviewRating.FUZZY -> AnkiContract.EASE_HARD
                                        ReviewRating.KNOWN -> AnkiContract.EASE_GOOD
                                    }
                                    when (val res = repo.submitReview(target.noteId, target.cardOrd, ease)) {
                                        is AnkiResult.Success -> "${rating.label} · ${target.word}"
                                        is AnkiResult.Error -> "回写失败：${res.message}"
                                    }
                                } else {
                                    "${rating.label} · ${target.word}"
                                }
                                session = DailyPoolEngine.markReviewed(
                                    state = session,
                                    cardKey = target.key,
                                    remembered = remembered,
                                    feedback = feedback,
                                    pageSize = settings.pageSize,
                                )
                                prefs.saveSession(session)
                            }
                        }
                    }

                    ACTION_EXTRA_PRACTICE -> {
                        if (settings.sourceMode == DataSourceMode.LOCAL_SM2) {
                            val added = localDb.addExtraPracticeBatch(today, todayEpoch, settings.pageSize)
                            val msg = if (added > 0) "已加练 $added 词" else "词库暂无更多未学新词，可导入下一批词库"
                            session = buildLocalSession(
                                localDb = localDb,
                                existing = session,
                                today = today,
                                todayEpoch = todayEpoch,
                                settings = settings,
                                feedback = msg,
                            )
                            prefs.saveSession(session)
                        }
                    }

                    ACTION_SYNC -> {
                        session = syncAndLoadSession(context, forceFetch = true)
                    }
                }

                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, Anki5WidgetProvider::class.java))
                renderAll(context, mgr, ids, session, settings)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_NEXT_BATCH = "io.github.anki5widget.ACTION_NEXT_BATCH"
        const val ACTION_TOGGLE_REVEAL = "io.github.anki5widget.ACTION_TOGGLE_REVEAL"
        const val ACTION_TOGGLE_ALL = "io.github.anki5widget.ACTION_TOGGLE_ALL"
        const val ACTION_SPEAK_WORD = "io.github.anki5widget.ACTION_SPEAK_WORD"
        const val ACTION_UNDO = "io.github.anki5widget.ACTION_UNDO"
        const val ACTION_RATE_GOOD = "io.github.anki5widget.ACTION_RATE_GOOD"
        const val ACTION_RATE_FUZZY = "io.github.anki5widget.ACTION_RATE_FUZZY"
        const val ACTION_RATE_AGAIN = "io.github.anki5widget.ACTION_RATE_AGAIN"
        const val ACTION_EXTRA_PRACTICE = "io.github.anki5widget.ACTION_EXTRA_PRACTICE"
        const val ACTION_SYNC = "io.github.anki5widget.ACTION_SYNC"

        private const val LOCAL_SM2_DECK_ID = -9001L
        private const val EXTRA_CARD_KEY = "extra_card_key"

        private val CUSTOM_ACTIONS = setOf(
            ACTION_NEXT_BATCH,
            ACTION_TOGGLE_REVEAL,
            ACTION_TOGGLE_ALL,
            ACTION_SPEAK_WORD,
            ACTION_UNDO,
            ACTION_RATE_GOOD,
            ACTION_RATE_FUZZY,
            ACTION_RATE_AGAIN,
            ACTION_EXTRA_PRACTICE,
            ACTION_SYNC,
        )

        private val ROW_IDS = intArrayOf(
            R.id.row_0, R.id.row_1, R.id.row_2, R.id.row_3,
            R.id.row_4, R.id.row_5, R.id.row_6, R.id.row_7,
        )
        private val ROW_TEXT_IDS = intArrayOf(
            R.id.row_text_0, R.id.row_text_1, R.id.row_text_2, R.id.row_text_3,
            R.id.row_text_4, R.id.row_text_5, R.id.row_text_6, R.id.row_text_7,
        )
        private val WORD_IDS = intArrayOf(
            R.id.word_0, R.id.word_1, R.id.word_2, R.id.word_3,
            R.id.word_4, R.id.word_5, R.id.word_6, R.id.word_7,
        )
        private val PHONETIC_IDS = intArrayOf(
            R.id.phonetic_0, R.id.phonetic_1, R.id.phonetic_2, R.id.phonetic_3,
            R.id.phonetic_4, R.id.phonetic_5, R.id.phonetic_6, R.id.phonetic_7,
        )
        private val SPEAK_ICON_IDS = intArrayOf(
            R.id.ic_speak_0, R.id.ic_speak_1, R.id.ic_speak_2, R.id.ic_speak_3,
            R.id.ic_speak_4, R.id.ic_speak_5, R.id.ic_speak_6, R.id.ic_speak_7,
        )
        private val DOT_IDS = intArrayOf(
            R.id.dot_status_0, R.id.dot_status_1, R.id.dot_status_2, R.id.dot_status_3,
            R.id.dot_status_4, R.id.dot_status_5, R.id.dot_status_6, R.id.dot_status_7,
        )
        private val DIVIDER_IDS = intArrayOf(
            R.id.divider_0, R.id.divider_1, R.id.divider_2, R.id.divider_3,
            R.id.divider_4, R.id.divider_5, R.id.divider_6, R.id.divider_7,
        )
        private val MEANING_IDS = intArrayOf(
            R.id.meaning_0, R.id.meaning_1, R.id.meaning_2, R.id.meaning_3,
            R.id.meaning_4, R.id.meaning_5, R.id.meaning_6, R.id.meaning_7,
        )
        private val EXAMPLE_EN_IDS = intArrayOf(
            R.id.example_en_0, R.id.example_en_1, R.id.example_en_2, R.id.example_en_3,
            R.id.example_en_4, R.id.example_en_5, R.id.example_en_6, R.id.example_en_7,
        )
        private val EXAMPLE_ZH_IDS = intArrayOf(
            R.id.example_zh_0, R.id.example_zh_1, R.id.example_zh_2, R.id.example_zh_3,
            R.id.example_zh_4, R.id.example_zh_5, R.id.example_zh_6, R.id.example_zh_7,
        )
        private val AGAIN_IDS = intArrayOf(
            R.id.btn_again_0, R.id.btn_again_1, R.id.btn_again_2, R.id.btn_again_3,
            R.id.btn_again_4, R.id.btn_again_5, R.id.btn_again_6, R.id.btn_again_7,
        )
        private val FUZZY_IDS = intArrayOf(
            R.id.btn_fuzzy_0, R.id.btn_fuzzy_1, R.id.btn_fuzzy_2, R.id.btn_fuzzy_3,
            R.id.btn_fuzzy_4, R.id.btn_fuzzy_5, R.id.btn_fuzzy_6, R.id.btn_fuzzy_7,
        )
        private val GOOD_IDS = intArrayOf(
            R.id.btn_good_0, R.id.btn_good_1, R.id.btn_good_2, R.id.btn_good_3,
            R.id.btn_good_4, R.id.btn_good_5, R.id.btn_good_6, R.id.btn_good_7,
        )

        fun triggerRefresh(context: Context, forceFetch: Boolean = true) {
            CoroutineScope(Dispatchers.IO).launch {
                val session = syncAndLoadSession(context, forceFetch = forceFetch)
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, Anki5WidgetProvider::class.java))
                if (ids.isNotEmpty()) {
                    renderAll(context, mgr, ids, session)
                }
            }
        }

        private fun buildLocalSession(
            localDb: LocalVocabDatabase,
            existing: DailySessionState?,
            today: String,
            todayEpoch: Long,
            settings: WidgetSettings,
            feedback: String,
        ): DailySessionState {
            val snap = localDb.loadOrCreateTodaySnapshot(today, todayEpoch, settings.dailyLimit)
            val activeCount = snap.allPlannedCards.count { it.key !in snap.masteredKeys }
            val totalBatches = DailyPoolEngine.totalBatchCount(activeCount, settings.pageSize)
            val prevBatch = if (existing != null && existing.dateKey == today && existing.deckId == LOCAL_SM2_DECK_ID) {
                existing.batchIndex
            } else {
                0
            }
            val safeBatch = if (totalBatches == 0) 0 else prevBatch.coerceIn(0, totalBatches - 1)
            val prevRevealed = if (existing != null && existing.dateKey == today && existing.deckId == LOCAL_SM2_DECK_ID) {
                existing.revealedKeys - snap.masteredKeys
            } else {
                emptySet()
            }
            val prevRevealAll = if (existing != null && existing.dateKey == today && existing.deckId == LOCAL_SM2_DECK_ID) {
                existing.revealAll
            } else {
                false
            }
            return DailySessionState(
                dateKey = today,
                deckId = LOCAL_SM2_DECK_ID,
                pool = snap.allPlannedCards,
                masteredKeys = snap.masteredKeys,
                againKeys = snap.againKeys,
                revealedKeys = prevRevealed,
                batchIndex = safeBatch,
                revealAll = prevRevealAll,
                lastSyncMillis = System.currentTimeMillis(),
                lastFeedback = feedback,
                stats = snap.stats,
            )
        }

        fun syncAndLoadSession(context: Context, forceFetch: Boolean): DailySessionState {
            val prefs = WidgetPreferences(context)
            var settings = prefs.loadSettings()
            val existing = prefs.loadSession()
            val today = prefs.todayKey()
            val todayEpoch = prefs.todayEpochDay()

            if (settings.sourceMode == DataSourceMode.LOCAL_SM2) {
                val localDb = LocalVocabDatabase.getInstance(context)
                val updated = buildLocalSession(
                    localDb = localDb,
                    existing = existing,
                    today = today,
                    todayEpoch = todayEpoch,
                    settings = settings,
                    feedback = existing?.takeIf { it.dateKey == today && it.deckId == LOCAL_SM2_DECK_ID }?.lastFeedback.orEmpty(),
                )
                prefs.saveSession(updated)
                return updated
            }

            // External AnkiDroid mode
            val repo = AnkiRepository(context)
            if (!forceFetch && existing != null && existing.dateKey == today && existing.deckId == settings.deckId) {
                return existing
            }

            if (settings.deckId <= 0L && repo.isAnkiInstalled() && repo.hasApiPermission()) {
                val decks = (repo.listDecks() as? AnkiResult.Success)?.data.orEmpty()
                val preferred = decks.firstOrNull { it.totalDue > 0 } ?: decks.firstOrNull()
                if (preferred != null) {
                    settings = settings.copy(deckId = preferred.id, deckName = preferred.name)
                    prefs.saveSettings(settings)
                }
            }

            val fetchResult = repo.fetchScheduledCards(settings.deckId, settings.dailyLimit)
            val (freshCards, feedback) = when (fetchResult) {
                is AnkiResult.Success -> {
                    if (fetchResult.data.isNotEmpty()) {
                        fetchResult.data to "AnkiDroid 已同步"
                    } else if (existing != null && existing.dateKey == today && existing.deckId == settings.deckId && existing.completedCount > 0) {
                        emptyList<io.github.anki5widget.data.WordCard>() to "当日任务已完成"
                    } else {
                        StarterVocabulary.toPreviewCards(settings.dailyLimit) to "内置示例预览"
                    }
                }

                is AnkiResult.Error -> {
                    StarterVocabulary.toPreviewCards(settings.dailyLimit) to "预览模式 · ${fetchResult.message}"
                }
            }

            val updated = DailyPoolEngine.buildOrRefreshSession(
                existing = existing,
                todayKey = today,
                deckId = settings.deckId,
                freshCards = freshCards,
                dailyLimit = settings.dailyLimit,
                nowMillis = System.currentTimeMillis(),
                pageSize = settings.pageSize,
            ).copy(lastFeedback = feedback, stats = null)
            prefs.saveSession(updated)
            return updated
        }

        private fun renderAll(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray,
            session: DailySessionState,
            settingsOverride: WidgetSettings? = null,
        ) {
            val settings = settingsOverride ?: WidgetPreferences(context).loadSettings()
            val isLight = settings.theme == WidgetTheme.LIGHT
            val pageSize = settings.pageSize.coerceIn(1, DailyPoolEngine.MAX_PAGE_SIZE)
            val slice = DailyPoolEngine.currentSlice(session, pageSize)

            if (settings.autoSpeakOnReveal && slice.items.isNotEmpty()) {
                WordSpeaker.prefetch(context, slice.items.map { it.word }, settings.accent)
            }

            val rootBgRes = when (settings.theme) {
                WidgetTheme.DARK_FROST -> R.drawable.widget_bg_dark_frost
                WidgetTheme.PURE_BLACK -> R.drawable.widget_bg_pure_black
                WidgetTheme.GLASS -> R.drawable.widget_bg_glass
                WidgetTheme.LIGHT -> R.drawable.widget_bg_light
            }
            val rowBgRes = if (isLight) R.drawable.widget_row_bg_light else R.drawable.widget_row_bg_dark
            val expandedRowBgRes = if (isLight) R.drawable.widget_row_bg_expanded_light else R.drawable.widget_row_bg_expanded_dark
            val secBtnBgRes = if (isLight) R.drawable.bg_btn_secondary_light else R.drawable.bg_btn_secondary_dark
            val primaryTextColor = Color.parseColor(if (isLight) "#0F172A" else "#F8FAFC")
            val meaningTextColor = Color.parseColor(if (isLight) "#1E293B" else "#E0F2FE")
            val secondaryTextColor = Color.parseColor(if (isLight) "#334155" else "#CBD5E1")
            val phoneticTextColor = Color.parseColor(if (isLight) "#64748B" else "#7B8DA6")
            val mutedTextColor = Color.parseColor(if (isLight) "#64748B" else "#94A3B8")

            val goal = session.stats?.totalPlanned?.takeIf { it > 0 }
                ?: maxOf(session.totalPoolCount, settings.dailyLimit)

            for (appWidgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_anki5)
                views.setInt(R.id.widget_root, "setBackgroundResource", rootBgRes)

                // Clean minimal header title
                views.setTextViewText(R.id.tv_deck_title, "Anki")
                views.setTextColor(R.id.tv_deck_title, primaryTextColor)

                val isDailyDone = slice.items.isEmpty() && session.completedCount > 0
                val unifiedPill = when {
                    isDailyDone -> "已完成 · ${session.completedCount}/$goal"
                    slice.totalBatches > 0 -> "${slice.currentBatch}/${slice.totalBatches} 组 · ${session.completedCount}/$goal"
                    else -> "${session.completedCount}/$goal"
                }
                views.setTextViewText(R.id.tv_batch_badge, unifiedPill)

                views.setOnClickPendingIntent(R.id.tv_deck_title, openSettingsPendingIntent(context))
                views.setOnClickPendingIntent(R.id.btn_sync, broadcastIntent(context, ACTION_SYNC, 1001))
                views.setOnClickPendingIntent(R.id.btn_settings, openSettingsPendingIntent(context))

                if (isDailyDone) {
                    views.setViewVisibility(R.id.layout_rows, View.GONE)
                    views.setViewVisibility(R.id.layout_empty, View.VISIBLE)
                    views.setTextViewText(R.id.tv_empty_title, "✓ 当日任务已完成")
                    val st = session.stats
                    if (st != null) {
                        views.setViewVisibility(R.id.tv_empty_stats, View.VISIBLE)
                        views.setTextViewText(
                            R.id.tv_empty_stats,
                            "新学 ${st.newCompleted} · 复习 ${st.reviewCompleted} · 掌握率 ${st.masteryRatePercent}% · 明日待复习 ${st.tomorrowDueCount}"
                        )
                    } else {
                        views.setViewVisibility(R.id.tv_empty_stats, View.VISIBLE)
                        views.setTextViewText(R.id.tv_empty_stats, "今日已完成 ${session.completedCount} / $goal 词")
                    }
                    views.setTextViewText(
                        R.id.tv_empty_sub,
                        "记忆进度已本地持久化保存，明日零点自动开启新任务"
                    )
                    views.setTextColor(R.id.tv_empty_sub, mutedTextColor)

                    if (settings.sourceMode == DataSourceMode.LOCAL_SM2) {
                        views.setViewVisibility(R.id.btn_extra_practice, View.VISIBLE)
                        views.setInt(R.id.btn_extra_practice, "setBackgroundResource", secBtnBgRes)
                        views.setOnClickPendingIntent(
                            R.id.btn_extra_practice,
                            broadcastIntent(context, ACTION_EXTRA_PRACTICE, 1005)
                        )
                    } else {
                        views.setViewVisibility(R.id.btn_extra_practice, View.GONE)
                    }

                    views.setViewVisibility(R.id.layout_footer, View.GONE)
                } else if (slice.items.isEmpty()) {
                    views.setViewVisibility(R.id.layout_rows, View.GONE)
                    views.setViewVisibility(R.id.layout_empty, View.VISIBLE)
                    views.setTextViewText(R.id.tv_empty_title, "词库已全部学完")
                    views.setViewVisibility(R.id.tv_empty_stats, View.GONE)
                    views.setTextViewText(R.id.tv_empty_sub, "点右上角设置可导入下一批 CSV / JSON 词库")
                    views.setTextColor(R.id.tv_empty_sub, mutedTextColor)
                    views.setViewVisibility(R.id.btn_extra_practice, View.GONE)
                    views.setViewVisibility(R.id.layout_footer, View.GONE)
                } else {
                    views.setViewVisibility(R.id.layout_rows, View.VISIBLE)
                    views.setViewVisibility(R.id.layout_empty, View.GONE)
                    views.setViewVisibility(R.id.layout_footer, View.VISIBLE)

                    for (i in 0 until DailyPoolEngine.MAX_PAGE_SIZE) {
                        if (i >= pageSize) {
                            views.setViewVisibility(ROW_IDS[i], View.GONE)
                            continue
                        }
                        val card = slice.items.getOrNull(i)
                        if (card == null) {
                            views.setViewVisibility(ROW_IDS[i], View.INVISIBLE)
                            continue
                        }
                        val isRevealed = !settings.defaultHideMeaning || session.revealAll || (card.key in session.revealedKeys)
                        // Accordion: only the single tapped row expands with luminous highlight + full example
                        val isFocused = !session.revealAll && card.key in session.revealedKeys
                        views.setViewVisibility(ROW_IDS[i], View.VISIBLE)
                        views.setInt(ROW_IDS[i], "setBackgroundResource", if (isFocused) expandedRowBgRes else rowBgRes)

                        // Subtle 6dp status dot: soft rose if re-queued today, soft violet if FSRS due review, hidden for fresh new words
                        when {
                            card.key in session.againKeys -> {
                                views.setViewVisibility(DOT_IDS[i], View.VISIBLE)
                                views.setImageViewResource(DOT_IDS[i], R.drawable.dot_lapse)
                            }
                            !card.isNewToday -> {
                                views.setViewVisibility(DOT_IDS[i], View.VISIBLE)
                                views.setImageViewResource(DOT_IDS[i], R.drawable.dot_review)
                            }
                            else -> {
                                views.setViewVisibility(DOT_IDS[i], View.GONE)
                            }
                        }

                        views.setTextViewText(WORD_IDS[i], card.word)
                        views.setTextColor(WORD_IDS[i], primaryTextColor)
                        views.setTextViewTextSize(WORD_IDS[i], TypedValue.COMPLEX_UNIT_SP, settings.fontScale.wordSp)

                        if (card.phonetic.isNotBlank()) {
                            views.setViewVisibility(PHONETIC_IDS[i], View.VISIBLE)
                            views.setTextViewText(PHONETIC_IDS[i], card.phonetic)
                            views.setTextColor(PHONETIC_IDS[i], phoneticTextColor)
                            views.setTextViewTextSize(PHONETIC_IDS[i], TypedValue.COMPLEX_UNIT_SP, settings.fontScale.phoneticSp)
                        } else {
                            views.setViewVisibility(PHONETIC_IDS[i], View.GONE)
                        }

                        views.setViewVisibility(
                            SPEAK_ICON_IDS[i],
                            if (isFocused && settings.autoSpeakOnReveal) View.VISIBLE else View.GONE
                        )

                        if (isRevealed) {
                            // Only show the feathered divider on the single focused accordion card;
                            // in Reveal-All mode (5 rows showing translations simultaneously), omit
                            // the divider and use a slightly tighter meaning size so all 5 rows never clip.
                            views.setViewVisibility(DIVIDER_IDS[i], if (isFocused) View.VISIBLE else View.GONE)
                            views.setViewVisibility(MEANING_IDS[i], View.VISIBLE)
                            views.setTextViewText(MEANING_IDS[i], card.meaning)
                            views.setTextColor(MEANING_IDS[i], meaningTextColor)
                            val meaningSize = if (session.revealAll || !settings.defaultHideMeaning) {
                                (settings.fontScale.meaningSp - 1.5f).coerceAtLeast(12.5f)
                            } else {
                                settings.fontScale.meaningSp
                            }
                            views.setTextViewTextSize(MEANING_IDS[i], TypedValue.COMPLEX_UNIT_SP, meaningSize)
                        } else {
                            views.setViewVisibility(DIVIDER_IDS[i], View.GONE)
                            views.setViewVisibility(MEANING_IDS[i], View.GONE)
                        }

                        if (isFocused && card.exampleEn.isNotBlank()) {
                            views.setViewVisibility(EXAMPLE_EN_IDS[i], View.VISIBLE)
                            views.setTextViewText(EXAMPLE_EN_IDS[i], card.exampleEn)
                            views.setTextColor(EXAMPLE_EN_IDS[i], secondaryTextColor)
                            views.setTextViewTextSize(EXAMPLE_EN_IDS[i], TypedValue.COMPLEX_UNIT_SP, settings.fontScale.exampleSp)
                            if (card.exampleZh.isNotBlank()) {
                                views.setViewVisibility(EXAMPLE_ZH_IDS[i], View.VISIBLE)
                                views.setTextViewText(EXAMPLE_ZH_IDS[i], card.exampleZh)
                                views.setTextColor(EXAMPLE_ZH_IDS[i], mutedTextColor)
                                views.setTextViewTextSize(EXAMPLE_ZH_IDS[i], TypedValue.COMPLEX_UNIT_SP, settings.fontScale.exampleSp - 0.5f)
                            } else {
                                views.setViewVisibility(EXAMPLE_ZH_IDS[i], View.GONE)
                            }
                        } else {
                            views.setViewVisibility(EXAMPLE_EN_IDS[i], View.GONE)
                            views.setViewVisibility(EXAMPLE_ZH_IDS[i], View.GONE)
                        }

                        views.setOnClickPendingIntent(
                            ROW_TEXT_IDS[i],
                            broadcastIntent(context, ACTION_TOGGLE_REVEAL, 2000 + i, card.key)
                        )
                        views.setOnClickPendingIntent(
                            SPEAK_ICON_IDS[i],
                            broadcastIntent(context, ACTION_SPEAK_WORD, 5000 + i, card.key)
                        )
                        views.setOnClickPendingIntent(
                            AGAIN_IDS[i],
                            broadcastIntent(context, ACTION_RATE_AGAIN, 3000 + i, card.key)
                        )
                        views.setOnClickPendingIntent(
                            FUZZY_IDS[i],
                            broadcastIntent(context, ACTION_RATE_FUZZY, 3500 + i, card.key)
                        )
                        views.setOnClickPendingIntent(
                            GOOD_IDS[i],
                            broadcastIntent(context, ACTION_RATE_GOOD, 4000 + i, card.key)
                        )
                    }
                }

                // Progress & Minimal Footer
                views.setProgressBar(
                    R.id.progress_daily,
                    goal.coerceAtLeast(1),
                    session.completedCount.coerceAtMost(goal),
                    false
                )

                views.setInt(R.id.btn_toggle_all, "setBackgroundResource", secBtnBgRes)
                views.setTextColor(R.id.btn_toggle_all, secondaryTextColor)
                views.setTextViewText(R.id.btn_toggle_all, if (session.revealAll) "隐藏释义" else "显/隐释义")

                val canUndo = settings.sourceMode == DataSourceMode.LOCAL_SM2 &&
                    WidgetPreferences(context).loadUndo(session.dateKey) != null
                if (canUndo) {
                    views.setViewVisibility(R.id.btn_undo, View.VISIBLE)
                    views.setInt(R.id.btn_undo, "setBackgroundResource", secBtnBgRes)
                    views.setOnClickPendingIntent(R.id.btn_undo, broadcastIntent(context, ACTION_UNDO, 1004))
                } else {
                    views.setViewVisibility(R.id.btn_undo, View.GONE)
                }

                views.setOnClickPendingIntent(R.id.btn_toggle_all, broadcastIntent(context, ACTION_TOGGLE_ALL, 1002))
                views.setOnClickPendingIntent(R.id.btn_next_batch, broadcastIntent(context, ACTION_NEXT_BATCH, 1003))

                manager.updateAppWidget(appWidgetId, views)
            }
        }

        private fun broadcastIntent(
            context: Context,
            action: String,
            requestCode: Int,
            cardKey: String? = null,
        ): PendingIntent {
            val intent = Intent(context, Anki5WidgetProvider::class.java).apply {
                this.action = action
                if (cardKey != null) putExtra(EXTRA_CARD_KEY, cardKey)
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun openSettingsPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                1010,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
