package io.github.anki5widget.anki

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import io.github.anki5widget.data.CustomWordEntry
import io.github.anki5widget.data.DeckInfo
import io.github.anki5widget.data.StarterVocabulary
import io.github.anki5widget.data.WordCard
import org.json.JSONArray

sealed class AnkiResult<out T> {
    data class Success<T>(val data: T) : AnkiResult<T>()
    data class Error(val reason: AnkiErrorReason, val message: String) : AnkiResult<Nothing>()
}

enum class AnkiErrorReason {
    NOT_INSTALLED,
    NO_PERMISSION,
    STORAGE_NOT_READY,
    PROVIDER_ERROR,
}

class AnkiRepository(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun isAnkiInstalled(): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(AnkiContract.ANKI_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun hasApiPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            AnkiContract.PERMISSION_READ_WRITE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun listDecks(): AnkiResult<List<DeckInfo>> {
        if (!isAnkiInstalled()) {
            return AnkiResult.Error(AnkiErrorReason.NOT_INSTALLED, "未检测到 AnkiDroid，请先安装")
        }
        if (!hasApiPermission()) {
            return AnkiResult.Error(AnkiErrorReason.NO_PERMISSION, "尚未授予 AnkiDroid 数据库访问权限")
        }
        return runCatching {
            val decks = mutableListOf<DeckInfo>()
            resolver.query(
                AnkiContract.DECKS_URI,
                arrayOf(
                    AnkiContract.COL_DECK_ID,
                    AnkiContract.COL_DECK_NAME,
                    AnkiContract.COL_DECK_COUNTS
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(AnkiContract.COL_DECK_ID)
                val nameIdx = cursor.getColumnIndex(AnkiContract.COL_DECK_NAME)
                val countsIdx = cursor.getColumnIndex(AnkiContract.COL_DECK_COUNTS)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "Deck $id" else "Deck $id"
                    var learn = 0
                    var review = 0
                    var newCount = 0
                    if (countsIdx >= 0) {
                        val rawCounts = cursor.getString(countsIdx)
                        runCatching {
                            val arr = JSONArray(rawCounts)
                            if (arr.length() >= 3) {
                                learn = arr.optInt(0, 0)
                                review = arr.optInt(1, 0)
                                newCount = arr.optInt(2, 0)
                            }
                        }
                    }
                    decks.add(DeckInfo(id, name, newCount, learn, review))
                }
            }
            AnkiResult.Success(decks.sortedByDescending { it.totalDue })
        }.getOrElse { e ->
            classifyError(e)
        }
    }

    fun fetchScheduledCards(deckId: Long, limit: Int): AnkiResult<List<WordCard>> {
        if (!isAnkiInstalled()) {
            return AnkiResult.Error(AnkiErrorReason.NOT_INSTALLED, "未检测到 AnkiDroid")
        }
        if (!hasApiPermission()) {
            return AnkiResult.Error(AnkiErrorReason.NO_PERMISSION, "请先授权访问 AnkiDroid")
        }
        return runCatching {
            val selection = if (deckId > 0L) "limit=?,deckID=?" else "limit=?"
            val selectionArgs = if (deckId > 0L) {
                arrayOf(limit.toString(), deckId.toString())
            } else {
                arrayOf(limit.toString())
            }

            val scheduledMeta = mutableListOf<Triple<Long, Int, String>>()
            resolver.query(
                AnkiContract.SCHEDULE_URI,
                arrayOf(
                    AnkiContract.COL_NOTE_ID,
                    AnkiContract.COL_CARD_ORD,
                    AnkiContract.COL_NEXT_REVIEW_TIMES
                ),
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val noteIdx = cursor.getColumnIndex(AnkiContract.COL_NOTE_ID)
                val ordIdx = cursor.getColumnIndex(AnkiContract.COL_CARD_ORD)
                val timesIdx = cursor.getColumnIndex(AnkiContract.COL_NEXT_REVIEW_TIMES)
                while (cursor.moveToNext()) {
                    val noteId = if (noteIdx >= 0) cursor.getLong(noteIdx) else continue
                    val cardOrd = if (ordIdx >= 0) cursor.getInt(ordIdx) else 0
                    val goodInterval = parseGoodInterval(if (timesIdx >= 0) cursor.getString(timesIdx) else null)
                    scheduledMeta.add(Triple(noteId, cardOrd, goodInterval))
                }
            }

            val cards = mutableListOf<WordCard>()
            val seen = mutableSetOf<String>()
            for ((noteId, cardOrd, goodInterval) in scheduledMeta) {
                val key = "${noteId}_${cardOrd}"
                if (!seen.add(key)) continue
                val card = loadCardDetail(noteId, cardOrd, goodInterval)
                if (card != null) {
                    cards.add(card)
                }
            }
            AnkiResult.Success(cards)
        }.getOrElse { e ->
            classifyError(e)
        }
    }

    private fun loadCardDetail(noteId: Long, cardOrd: Int, goodInterval: String): WordCard? {
        var qSimple: String? = null
        var aPure: String? = null
        var aSimple: String? = null
        var ivl = 0

        resolver.query(
            AnkiContract.cardUri(noteId, cardOrd),
            arrayOf(
                AnkiContract.COL_QUESTION_SIMPLE,
                AnkiContract.COL_ANSWER_PURE,
                AnkiContract.COL_ANSWER_SIMPLE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                qSimple = cursor.getStringOrNull(AnkiContract.COL_QUESTION_SIMPLE)
                aPure = cursor.getStringOrNull(AnkiContract.COL_ANSWER_PURE)
                aSimple = cursor.getStringOrNull(AnkiContract.COL_ANSWER_SIMPLE)
            }
        }

        var rawFields: String? = null
        resolver.query(
            AnkiContract.noteUri(noteId),
            arrayOf(AnkiContract.COL_FLDS),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                rawFields = cursor.getStringOrNull(AnkiContract.COL_FLDS)
            }
        }

        if (qSimple.isNullOrBlank() && rawFields.isNullOrBlank()) return null

        val parsed = HtmlFieldParser.parseFromCard(
            questionSimple = qSimple,
            answerPure = aPure,
            answerSimple = aSimple,
            rawFields = rawFields,
        )
        return WordCard(
            noteId = noteId,
            cardOrd = cardOrd,
            word = parsed.word,
            phonetic = parsed.phonetic,
            meaning = parsed.meaning,
            nextGoodInterval = goodInterval,
            intervalDays = ivl,
            isPreview = false,
        )
    }

    fun submitReview(noteId: Long, cardOrd: Int, ease: Int, timeTakenMs: Long = 3500L): AnkiResult<Boolean> {
        if (noteId <= 0L) return AnkiResult.Success(false) // Preview card
        if (!isAnkiInstalled()) {
            return AnkiResult.Error(AnkiErrorReason.NOT_INSTALLED, "未安装 AnkiDroid")
        }
        if (!hasApiPermission()) {
            return AnkiResult.Error(AnkiErrorReason.NO_PERMISSION, "缺少 AnkiDroid 写权限")
        }
        return runCatching {
            val values = ContentValues().apply {
                put(AnkiContract.COL_NOTE_ID, noteId)
                put(AnkiContract.COL_CARD_ORD, cardOrd)
                put(AnkiContract.COL_ANSWER_EASE, ease)
                put(AnkiContract.COL_TIME_TAKEN, timeTakenMs.coerceIn(500L, 60000L))
            }
            val updated = resolver.update(AnkiContract.SCHEDULE_URI, values, null, null)
            AnkiResult.Success(updated > 0)
        }.getOrElse { e ->
            classifyError(e)
        }
    }

    /**
     * Creates a ready-to-use 50-word high-frequency vocabulary deck directly inside AnkiDroid
     * using AnkiDroid's Basic note type, so new users can test immediately with real FSRS/SM-2 scheduling.
     */
    fun importStarterDeck(): AnkiResult<DeckInfo> {
        if (!isAnkiInstalled()) {
            return AnkiResult.Error(AnkiErrorReason.NOT_INSTALLED, "请先安装 AnkiDroid")
        }
        if (!hasApiPermission()) {
            return AnkiResult.Error(AnkiErrorReason.NO_PERMISSION, "请先授予 AnkiDroid 读写权限")
        }
        return runCatching {
            // 1. Reuse existing starter deck or create it
            val existingDecks = when (val res = listDecks()) {
                is AnkiResult.Success -> res.data
                is AnkiResult.Error -> return res
            }
            val existing = existingDecks.firstOrNull { it.name == StarterVocabulary.STARTER_DECK_NAME }
            val deckId = existing?.id ?: run {
                val deckVals = ContentValues().apply {
                    put(AnkiContract.COL_DECK_NAME, StarterVocabulary.STARTER_DECK_NAME)
                    put(AnkiContract.COL_DECK_DESC, "由 Anki5Widget 自动导入的核心高频 50 词示例牌组")
                }
                val uri = resolver.insert(AnkiContract.DECKS_URI, deckVals)
                    ?: error("无法创建牌组")
                uri.lastPathSegment?.toLongOrNull() ?: error("无效的牌组 ID")
            }

            // 2. Select deck as active so new notes land in this deck
            resolver.update(
                AnkiContract.SELECTED_DECK_URI,
                ContentValues().apply { put(AnkiContract.COL_DECK_ID, deckId) },
                null,
                null
            )

            // 3. Find a compatible 2-field note type (Basic / 问答题)
            val modelId = findTwoFieldModelId() ?: error("未找到可用的基础笔记类型，请先打开一次 AnkiDroid 初始化牌组库")

            // 4. Clean up any misplaced starter notes outside the starter deck (safety net)
            cleanupMisplacedStarterNotes()

            // 5. Insert 50 curated words via bulkInsert(?deckId=...) if starter deck has no notes yet
            val existingNoteCount = countNotesInDeck(StarterVocabulary.STARTER_DECK_NAME)
            if (existingNoteCount == 0) {
                val valuesArr = StarterVocabulary.entries.map { entry ->
                    val front = "${entry.word}<br><small>${entry.phonetic}</small>"
                    val back = "${entry.pos} ${entry.meaning}<br><small>${entry.exampleEn}<br>${entry.exampleZh}</small>"
                    ContentValues().apply {
                        put(AnkiContract.COL_MID, modelId)
                        put(AnkiContract.COL_FLDS, "$front${AnkiContract.FIELD_SEPARATOR}$back")
                        put(AnkiContract.COL_TAGS, "anki5widget starter")
                    }
                }.toTypedArray()
                val inserted = resolver.bulkInsert(AnkiContract.notesForDeckUri(deckId), valuesArr)
                if (inserted <= 0) {
                    error("批量写入示例卡片失败")
                }
            }

            val refreshed = (listDecks() as? AnkiResult.Success)?.data
                ?.firstOrNull { it.id == deckId }
                ?: DeckInfo(deckId, StarterVocabulary.STARTER_DECK_NAME, StarterVocabulary.entries.size, 0, 0)
            AnkiResult.Success(refreshed)
        }.getOrElse { e ->
            classifyError(e)
        }
    }

    /**
     * Adds user-customized words directly into an existing or newly created AnkiDroid deck.
     */
    fun addCustomWords(
        deckNameInput: String,
        entries: List<CustomWordEntry>,
    ): AnkiResult<Pair<DeckInfo, Int>> {
        if (entries.isEmpty()) {
            return AnkiResult.Error(AnkiErrorReason.PROVIDER_ERROR, "请至少输入一个单词")
        }
        if (!isAnkiInstalled()) {
            return AnkiResult.Error(AnkiErrorReason.NOT_INSTALLED, "请先安装 AnkiDroid")
        }
        if (!hasApiPermission()) {
            return AnkiResult.Error(AnkiErrorReason.NO_PERMISSION, "请先授予 AnkiDroid 读写权限")
        }
        return runCatching {
            val cleanDeckName = deckNameInput.trim().ifBlank { "我的自定义词本" }
            val existingDecks = when (val res = listDecks()) {
                is AnkiResult.Success -> res.data
                is AnkiResult.Error -> return res
            }
            val existing = existingDecks.firstOrNull { it.name == cleanDeckName }
            val deckId = existing?.id ?: run {
                val deckVals = ContentValues().apply {
                    put(AnkiContract.COL_DECK_NAME, cleanDeckName)
                    put(AnkiContract.COL_DECK_DESC, "由 Anki5Widget 自定义创建的词本")
                }
                val uri = resolver.insert(AnkiContract.DECKS_URI, deckVals)
                    ?: error("无法创建牌组：$cleanDeckName")
                uri.lastPathSegment?.toLongOrNull() ?: error("无效的牌组 ID")
            }

            val modelId = findTwoFieldModelId() ?: error("未找到可用的基础笔记类型")
            val valuesArr = entries.map { entry ->
                val front = if (entry.phonetic.isNotBlank()) {
                    "${entry.word}<br><small>${entry.phonetic}</small>"
                } else {
                    entry.word
                }
                val back = entry.meaning.ifBlank { "自定义单词" }
                ContentValues().apply {
                    put(AnkiContract.COL_MID, modelId)
                    put(AnkiContract.COL_FLDS, "$front${AnkiContract.FIELD_SEPARATOR}$back")
                    put(AnkiContract.COL_TAGS, "anki5widget custom")
                }
            }.toTypedArray()

            val inserted = resolver.bulkInsert(AnkiContract.notesForDeckUri(deckId), valuesArr)
            if (inserted <= 0) {
                error("写入单词失败")
            }

            val refreshed = (listDecks() as? AnkiResult.Success)?.data
                ?.firstOrNull { it.id == deckId }
                ?: DeckInfo(deckId, cleanDeckName, inserted, 0, 0)
            AnkiResult.Success(refreshed to inserted)
        }.getOrElse { e ->
            classifyError(e)
        }
    }

    private fun countNotesInDeck(deckName: String): Int {
        return runCatching {
            resolver.query(
                AnkiContract.NOTES_URI,
                arrayOf(AnkiContract.COL_NOTE_PK),
                "deck:\"$deckName\"",
                null,
                null
            )?.use { it.count } ?: 0
        }.getOrDefault(0)
    }

    private fun cleanupMisplacedStarterNotes() {
        runCatching {
            val misplacedIds = mutableListOf<Long>()
            resolver.query(
                AnkiContract.NOTES_URI,
                arrayOf(AnkiContract.COL_NOTE_PK),
                "tag:anki5widget -deck:\"${StarterVocabulary.STARTER_DECK_NAME}\"",
                null,
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(AnkiContract.COL_NOTE_PK)
                while (cursor.moveToNext()) {
                    if (idx >= 0) misplacedIds.add(cursor.getLong(idx))
                }
            }
            for (nid in misplacedIds) {
                resolver.delete(AnkiContract.noteUri(nid), null, null)
            }
        }
    }

    private fun findTwoFieldModelId(): Long? {
        var fallbackId: Long? = null
        resolver.query(
            AnkiContract.MODELS_URI,
            arrayOf(AnkiContract.COL_MODEL_ID, AnkiContract.COL_MODEL_NAME, AnkiContract.COL_FIELD_NAMES),
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(AnkiContract.COL_MODEL_ID)
            val nameIdx = cursor.getColumnIndex(AnkiContract.COL_MODEL_NAME)
            val fieldsIdx = cursor.getColumnIndex(AnkiContract.COL_FIELD_NAMES)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                val fields = if (fieldsIdx >= 0) cursor.getString(fieldsIdx).orEmpty() else ""
                val count = fields.split(AnkiContract.FIELD_SEPARATOR).size
                if (count == 2) {
                    if (name.equals("Basic", ignoreCase = true) || name.contains("问答")) {
                        return id
                    }
                    if (fallbackId == null) fallbackId = id
                }
            }
        }
        return fallbackId
    }

    private fun parseGoodInterval(jsonRaw: String?): String {
        if (jsonRaw.isNullOrBlank()) return ""
        return runCatching {
            val arr = JSONArray(jsonRaw)
            // Standard 4-button Anki order: [Again, Hard, Good, Easy] -> index 2 is Good
            when {
                arr.length() >= 3 -> arr.optString(2, "")
                arr.length() >= 2 -> arr.optString(1, "")
                arr.length() == 1 -> arr.optString(0, "")
                else -> ""
            }.trim()
        }.getOrDefault("")
    }

    private fun classifyError(e: Throwable): AnkiResult.Error {
        val msg = e.message.orEmpty()
        return when {
            e is SecurityException -> AnkiResult.Error(AnkiErrorReason.NO_PERMISSION, "未授予 AnkiDroid 访问权限")
            msg.contains("storage is not configured", ignoreCase = true) ->
                AnkiResult.Error(AnkiErrorReason.STORAGE_NOT_READY, "请先打开一次 AnkiDroid 完成初始化")
            else -> AnkiResult.Error(AnkiErrorReason.PROVIDER_ERROR, msg.ifBlank { "连接 AnkiDroid 失败" })
        }
    }

    private fun android.database.Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else null
    }

    private fun android.database.Cursor.getIntOrZero(col: String): Int {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else 0
    }
}
