package io.github.anki5widget.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

class WidgetPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun todayKey(): String = LocalDate.now().toString()

    fun todayEpochDay(): Long = LocalDate.now().toEpochDay()

    fun loadSettings(): WidgetSettings = WidgetSettings(
        sourceMode = DataSourceMode.fromId(prefs.getString(KEY_SOURCE_MODE, DataSourceMode.LOCAL_SM2.id)),
        deckId = prefs.getLong(KEY_DECK_ID, -1L),
        deckName = prefs.getString(KEY_DECK_NAME, StarterVocabulary.STARTER_DECK_NAME)
            ?: StarterVocabulary.STARTER_DECK_NAME,
        dailyLimit = prefs.getInt(KEY_DAILY_LIMIT, 50).coerceIn(5, 200),
        pageSize = prefs.getInt(KEY_PAGE_SIZE, 5).coerceIn(1, DailyPoolEngine.MAX_PAGE_SIZE),
        defaultHideMeaning = prefs.getBoolean(KEY_HIDE_MEANING, true),
        autoSpeakOnReveal = prefs.getBoolean(KEY_AUTO_SPEAK, true),
        accent = AccentPreset.fromId(prefs.getString(KEY_ACCENT, AccentPreset.US.id)),
        theme = WidgetTheme.fromId(prefs.getString(KEY_THEME, WidgetTheme.GLASS.id)),
        fontScale = FontScalePreset.fromId(prefs.getString(KEY_FONT_SCALE, FontScalePreset.STANDARD.id)),
    )

    fun saveSettings(settings: WidgetSettings) {
        prefs.edit()
            .putString(KEY_SOURCE_MODE, settings.sourceMode.id)
            .putLong(KEY_DECK_ID, settings.deckId)
            .putString(KEY_DECK_NAME, settings.deckName)
            .putInt(KEY_DAILY_LIMIT, settings.dailyLimit.coerceIn(5, 200))
            .putInt(KEY_PAGE_SIZE, settings.pageSize.coerceIn(1, DailyPoolEngine.MAX_PAGE_SIZE))
            .putBoolean(KEY_HIDE_MEANING, settings.defaultHideMeaning)
            .putBoolean(KEY_AUTO_SPEAK, settings.autoSpeakOnReveal)
            .putString(KEY_ACCENT, settings.accent.id)
            .putString(KEY_THEME, settings.theme.id)
            .putString(KEY_FONT_SCALE, settings.fontScale.id)
            .apply()
    }

    fun loadSession(): DailySessionState? {
        val raw = prefs.getString(KEY_SESSION_JSON, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val poolArr = obj.optJSONArray("pool") ?: JSONArray()
            val pool = buildList {
                for (i in 0 until poolArr.length()) {
                    val c = poolArr.getJSONObject(i)
                    add(
                        WordCard(
                            noteId = c.getLong("noteId"),
                            cardOrd = c.optInt("cardOrd", 0),
                            word = c.optString("word", ""),
                            phonetic = c.optString("phonetic", ""),
                            meaning = c.optString("meaning", ""),
                            pos = c.optString("pos", ""),
                            exampleEn = c.optString("exampleEn", ""),
                            exampleZh = c.optString("exampleZh", ""),
                            nextGoodInterval = c.optString("nextGoodInterval", ""),
                            intervalDays = c.optInt("intervalDays", 0),
                            isNewToday = c.optBoolean("isNewToday", true),
                            isPreview = c.optBoolean("isPreview", false),
                        )
                    )
                }
            }
            val statsObj = obj.optJSONObject("stats")
            val stats = statsObj?.let {
                DailyCompletionStats(
                    totalPlanned = it.optInt("totalPlanned", 0),
                    completedCount = it.optInt("completedCount", 0),
                    newCompleted = it.optInt("newCompleted", 0),
                    reviewCompleted = it.optInt("reviewCompleted", 0),
                    masteryRatePercent = it.optInt("masteryRatePercent", 100),
                    tomorrowDueCount = it.optInt("tomorrowDueCount", 0),
                    totalVocabCount = it.optInt("totalVocabCount", 50),
                    learnedVocabCount = it.optInt("learnedVocabCount", 0),
                )
            }
            DailySessionState(
                dateKey = obj.getString("dateKey"),
                deckId = obj.optLong("deckId", -1L),
                pool = pool,
                masteredKeys = jsonArrayToSet(obj.optJSONArray("masteredKeys")),
                againKeys = jsonArrayToSet(obj.optJSONArray("againKeys")),
                revealedKeys = jsonArrayToSet(obj.optJSONArray("revealedKeys")),
                batchIndex = obj.optInt("batchIndex", 0),
                revealAll = obj.optBoolean("revealAll", false),
                lastSyncMillis = obj.optLong("lastSyncMillis", 0L),
                lastFeedback = obj.optString("lastFeedback", ""),
                stats = stats,
            )
        }.getOrNull()
    }

    fun saveSession(state: DailySessionState) {
        val poolArr = JSONArray()
        for (card in state.pool) {
            poolArr.put(
                JSONObject()
                    .put("noteId", card.noteId)
                    .put("cardOrd", card.cardOrd)
                    .put("word", card.word)
                    .put("phonetic", card.phonetic)
                    .put("meaning", card.meaning)
                    .put("pos", card.pos)
                    .put("exampleEn", card.exampleEn)
                    .put("exampleZh", card.exampleZh)
                    .put("nextGoodInterval", card.nextGoodInterval)
                    .put("intervalDays", card.intervalDays)
                    .put("isNewToday", card.isNewToday)
                    .put("isPreview", card.isPreview)
            )
        }
        val obj = JSONObject()
            .put("dateKey", state.dateKey)
            .put("deckId", state.deckId)
            .put("pool", poolArr)
            .put("masteredKeys", setToJsonArray(state.masteredKeys))
            .put("againKeys", setToJsonArray(state.againKeys))
            .put("revealedKeys", setToJsonArray(state.revealedKeys))
            .put("batchIndex", state.batchIndex)
            .put("revealAll", state.revealAll)
            .put("lastSyncMillis", state.lastSyncMillis)
            .put("lastFeedback", state.lastFeedback)

        state.stats?.let { st ->
            obj.put(
                "stats",
                JSONObject()
                    .put("totalPlanned", st.totalPlanned)
                    .put("completedCount", st.completedCount)
                    .put("newCompleted", st.newCompleted)
                    .put("reviewCompleted", st.reviewCompleted)
                    .put("masteryRatePercent", st.masteryRatePercent)
                    .put("tomorrowDueCount", st.tomorrowDueCount)
                    .put("totalVocabCount", st.totalVocabCount)
                    .put("learnedVocabCount", st.learnedVocabCount)
            )
        }

        prefs.edit().putString(KEY_SESSION_JSON, obj.toString()).apply()
    }

    fun clearSession() {
        prefs.edit().remove(KEY_SESSION_JSON).apply()
    }

    fun saveUndo(snap: UndoSnapshot?) {
        if (snap == null) {
            prefs.edit().remove(KEY_UNDO_JSON).apply()
            return
        }
        val obj = JSONObject()
            .put("dateKey", snap.dateKey)
            .put("wordId", snap.wordId)
            .put("word", snap.word)
            .put("status", snap.statusCode)
            .put("easeFactor", snap.easeFactor)
            .put("stability", snap.stability)
            .put("difficulty", snap.difficulty)
            .put("streak", snap.streak)
            .put("lapseCount", snap.lapseCount)
            .put("intervalDays", snap.intervalDays)
            .put("dueEpochDay", snap.dueEpochDay)
            .put("lastReviewedAt", snap.lastReviewedAt)
            .put("planCompleted", snap.planCompleted)
            .put("planFirstRating", snap.planFirstRating)
            .put("planHadLapse", snap.planHadLapse)
            .put("planSortOrder", snap.planSortOrder)
        prefs.edit().putString(KEY_UNDO_JSON, obj.toString()).apply()
    }

    fun loadUndo(todayKey: String): UndoSnapshot? {
        val raw = prefs.getString(KEY_UNDO_JSON, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            if (o.optString("dateKey") != todayKey) return null
            UndoSnapshot(
                dateKey = o.getString("dateKey"),
                wordId = o.getLong("wordId"),
                word = o.optString("word", ""),
                statusCode = o.optInt("status", 0),
                easeFactor = o.optDouble("easeFactor", 2.5),
                stability = o.optDouble("stability", 0.0),
                difficulty = o.optDouble("difficulty", 5.0),
                streak = o.optInt("streak", 0),
                lapseCount = o.optInt("lapseCount", 0),
                intervalDays = o.optInt("intervalDays", 0),
                dueEpochDay = o.optLong("dueEpochDay", 0L),
                lastReviewedAt = o.optLong("lastReviewedAt", 0L),
                planCompleted = o.optInt("planCompleted", 0),
                planFirstRating = o.optInt("planFirstRating", 0),
                planHadLapse = o.optInt("planHadLapse", 0),
                planSortOrder = o.optInt("planSortOrder", 0),
            )
        }.getOrNull()
    }

    private fun jsonArrayToSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        return buildSet {
            for (i in 0 until arr.length()) {
                add(arr.optString(i))
            }
        }
    }

    private fun setToJsonArray(set: Set<String>): JSONArray {
        val arr = JSONArray()
        set.forEach { arr.put(it) }
        return arr
    }

    companion object {
        private const val PREFS_NAME = "anki5_widget_prefs"
        private const val KEY_SOURCE_MODE = "source_mode"
        private const val KEY_DECK_ID = "deck_id"
        private const val KEY_DECK_NAME = "deck_name"
        private const val KEY_DAILY_LIMIT = "daily_limit"
        private const val KEY_PAGE_SIZE = "page_size"
        private const val KEY_HIDE_MEANING = "hide_meaning"
        private const val KEY_AUTO_SPEAK = "auto_speak"
        private const val KEY_ACCENT = "accent"
        private const val KEY_THEME = "theme"
        private const val KEY_FONT_SCALE = "font_scale"
        private const val KEY_SESSION_JSON = "session_json"
        private const val KEY_UNDO_JSON = "undo_json"
    }
}
