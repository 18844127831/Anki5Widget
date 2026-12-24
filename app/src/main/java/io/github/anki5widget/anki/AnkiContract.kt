package io.github.anki5widget.anki

import android.net.Uri

/**
 * Contract matching AnkiDroid's official FlashCardsContract / CardContentProvider (v2.25+).
 */
object AnkiContract {
    const val ANKI_PACKAGE = "com.ichi2.anki"
    const val PERMISSION_READ_WRITE = "com.ichi2.anki.permission.READ_WRITE_DATABASE"
    const val AUTHORITY = "com.ichi2.anki.flashcards"

    val AUTHORITY_URI: Uri = Uri.parse("content://$AUTHORITY")
    val DECKS_URI: Uri = Uri.withAppendedPath(AUTHORITY_URI, "decks")
    val SELECTED_DECK_URI: Uri = Uri.withAppendedPath(AUTHORITY_URI, "selected_deck")
    val SCHEDULE_URI: Uri = Uri.withAppendedPath(AUTHORITY_URI, "schedule")
    val NOTES_URI: Uri = Uri.withAppendedPath(AUTHORITY_URI, "notes")
    val MODELS_URI: Uri = Uri.withAppendedPath(AUTHORITY_URI, "models")

    fun noteUri(noteId: Long): Uri = Uri.withAppendedPath(NOTES_URI, noteId.toString())

    fun cardUri(noteId: Long, cardOrd: Int): Uri =
        NOTES_URI.buildUpon()
            .appendPath(noteId.toString())
            .appendPath("cards")
            .appendPath(cardOrd.toString())
            .build()

    // Deck columns
    const val COL_DECK_ID = "deck_id"
    const val COL_DECK_NAME = "deck_name"
    const val COL_DECK_COUNTS = "deck_count"
    const val COL_DECK_DESC = "deck_desc"

    // Schedule / ReviewInfo columns
    const val COL_NOTE_ID = "note_id"
    const val COL_CARD_ORD = "ord"
    const val COL_BUTTON_COUNT = "button_count"
    const val COL_NEXT_REVIEW_TIMES = "next_review_times"
    const val COL_ANSWER_EASE = "answer_ease"
    const val COL_TIME_TAKEN = "time_taken"

    // Note columns
    const val COL_NOTE_PK = "_id"
    const val COL_MID = "mid"
    const val COL_FLDS = "flds"
    const val COL_TAGS = "tags"
    const val PARAM_DECK_ID = "deckId"

    fun notesForDeckUri(deckId: Long): Uri =
        NOTES_URI.buildUpon()
            .appendQueryParameter(PARAM_DECK_ID, deckId.toString())
            .build()

    // Card columns
    const val COL_QUESTION_SIMPLE = "question_simple"
    const val COL_ANSWER_PURE = "answer_pure"
    const val COL_ANSWER_SIMPLE = "answer_simple"
    const val COL_INTERVAL = "ivl"
    const val COL_REPS = "reps"

    // Model columns
    const val COL_MODEL_ID = "_id"
    const val COL_MODEL_NAME = "name"
    const val COL_FIELD_NAMES = "field_names"

    // Ease ratings (AnkiDroid Ease enum)
    const val EASE_AGAIN = 1
    const val EASE_HARD = 2
    const val EASE_GOOD = 3
    const val EASE_EASY = 4

    const val FIELD_SEPARATOR = "\u001f"
}
