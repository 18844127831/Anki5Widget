package io.github.anki5widget.data

data class DeckInfo(
    val id: Long,
    val name: String,
    val newCount: Int,
    val learnCount: Int,
    val reviewCount: Int,
) {
    val totalDue: Int get() = newCount + learnCount + reviewCount
}

data class WordCard(
    val noteId: Long,
    val cardOrd: Int,
    val word: String,
    val phonetic: String,
    val meaning: String,
    val pos: String = "",
    val exampleEn: String = "",
    val exampleZh: String = "",
    val nextGoodInterval: String = "",
    val intervalDays: Int = 0,
    val isNewToday: Boolean = true,
    val isPreview: Boolean = false,
) {
    val key: String get() = "${noteId}_${cardOrd}"
}

enum class DataSourceMode(val id: String, val label: String) {
    LOCAL_SM2("local_sm2", "内置 SM-2 记忆词库（推荐）"),
    ANKIDROID("ankidroid", "外部 AnkiDroid 牌组");

    companion object {
        fun fromId(id: String?): DataSourceMode =
            entries.firstOrNull { it.id == id } ?: LOCAL_SM2
    }
}

enum class WidgetTheme(val id: String, val label: String) {
    DARK_FROST("dark_frost", "深色磨砂"),
    PURE_BLACK("pure_black", "纯黑极简"),
    GLASS("glass", "半透明玻璃"),
    LIGHT("light", "浅色简约");

    companion object {
        fun fromId(id: String?): WidgetTheme =
            entries.firstOrNull { it.id == id } ?: GLASS
    }
}

enum class FontScalePreset(
    val id: String,
    val label: String,
    val wordSp: Float,
    val phoneticSp: Float,
    val meaningSp: Float,
    val exampleSp: Float,
) {
    COMPACT("compact", "紧凑", 16.5f, 12f, 13.5f, 12.5f),
    STANDARD("standard", "标准", 19f, 13f, 15f, 14f),
    LARGE("large", "大字", 21.5f, 14f, 16.5f, 15.5f);

    companion object {
        fun fromId(id: String?): FontScalePreset =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

enum class AccentPreset(val id: String, val label: String, val youdaoType: Int) {
    US("us", "美式发音 (US)", 2),
    UK("uk", "英式发音 (UK)", 1);

    companion object {
        fun fromId(id: String?): AccentPreset =
            entries.firstOrNull { it.id == id } ?: US
    }
}

data class CustomWordEntry(
    val word: String,
    val phonetic: String = "",
    val meaning: String = "",
)

data class WidgetSettings(
    val sourceMode: DataSourceMode = DataSourceMode.LOCAL_SM2,
    val deckId: Long = -1L,
    val deckName: String = StarterVocabulary.STARTER_DECK_NAME,
    val dailyLimit: Int = 50,
    val pageSize: Int = 5,
    val defaultHideMeaning: Boolean = true,
    val autoSpeakOnReveal: Boolean = true,
    val accent: AccentPreset = AccentPreset.US,
    val theme: WidgetTheme = WidgetTheme.GLASS,
    val fontScale: FontScalePreset = FontScalePreset.STANDARD,
)

data class DailySessionState(
    val dateKey: String,
    val deckId: Long,
    val pool: List<WordCard>,
    val masteredKeys: Set<String>,
    val againKeys: Set<String>,
    val revealedKeys: Set<String>,
    val batchIndex: Int,
    val revealAll: Boolean,
    val lastSyncMillis: Long,
    val lastFeedback: String = "",
    val stats: DailyCompletionStats? = null,
) {
    val activeCards: List<WordCard>
        get() = pool.filter { it.key !in masteredKeys }

    val totalPoolCount: Int get() = stats?.totalPlanned ?: pool.size
    val completedCount: Int get() = stats?.completedCount ?: masteredKeys.size
}
