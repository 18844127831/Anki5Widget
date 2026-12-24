package io.github.anki5widget.anki

/**
 * Pure Kotlin parser that cleans Anki HTML templates, [sound:...] tags, cloze syntax,
 * and extracts a crisp (word, phonetic, meaning) triple from any Anki card format.
 */
object HtmlFieldParser {
    private val STYLE_REGEX = Regex("(?is)<style[^>]*>.*?</style>")
    private val SCRIPT_REGEX = Regex("(?is)<script[^>]*>.*?</script>")
    private val SOUND_REGEX = Regex("\\[sound:[^]]*]")
    private val CLOZE_REGEX = Regex("\\{\\{c\\d+::(.*?)(?:::(.*?))?\\}\\}")
    private val BR_REGEX = Regex("(?i)<br\\s*/?>|</p>|</div>|</li>")
    private val TAG_REGEX = Regex("<[^>]+>")
    private val WHITESPACE_REGEX = Regex("[ \\t\\x0B\\f\\r]+")
    private val IPA_REGEX = Regex("(/[^/\\n]{1,36}/|\\[[^\\]\\n]{1,36}\\])")

    data class ParsedWord(
        val word: String,
        val phonetic: String,
        val meaning: String,
    )

    fun stripHtml(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var text = raw
        text = STYLE_REGEX.replace(text, " ")
        text = SCRIPT_REGEX.replace(text, " ")
        text = SOUND_REGEX.replace(text, " ")
        text = CLOZE_REGEX.replace(text) { it.groupValues[1] }
        text = BR_REGEX.replace(text, "\n")
        text = TAG_REGEX.replace(text, " ")
        text = decodeEntities(text)
        return text
            .lines()
            .map { WHITESPACE_REGEX.replace(it, " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    fun parseFromCard(
        questionSimple: String?,
        answerPure: String?,
        answerSimple: String?,
        rawFields: String? = null,
    ): ParsedWord {
        // Prefer structured fields when available (common 2-field or 3-field vocab decks)
        if (!rawFields.isNullOrBlank()) {
            val parts = rawFields.split(AnkiContract.FIELD_SEPARATOR).map { stripHtml(it) }
            if (parts.size >= 2 && parts[0].isNotBlank()) {
                val rawFront = parts[0]
                val extracted = extractWordAndPhonetic(rawFront)
                if (parts.size >= 3 && looksLikePhonetic(parts[1]) && parts[2].isNotBlank()) {
                    return ParsedWord(
                        word = clampText(extracted.first, 42),
                        phonetic = clampText(parts[1], 36),
                        meaning = clampText(firstMeaningLine(parts[2]), 64),
                    )
                }
                val rawBack = parts.drop(1).firstOrNull { it.isNotBlank() }.orEmpty()
                val backSplit = extractPhoneticFromMeaning(extracted.second, rawBack)
                return ParsedWord(
                    word = clampText(extracted.first, 42),
                    phonetic = clampText(backSplit.first, 36),
                    meaning = clampText(firstMeaningLine(backSplit.second), 64),
                )
            }
        }

        val cleanQ = stripHtml(questionSimple)
        val cleanA = stripHtml(answerPure?.takeIf { it.isNotBlank() } ?: answerSimple)
        val (word, frontPhonetic) = extractWordAndPhonetic(cleanQ)
        val (phonetic, meaning) = extractPhoneticFromMeaning(frontPhonetic, cleanA)

        return ParsedWord(
            word = clampText(word.ifBlank { "Untitled" }, 42),
            phonetic = clampText(phonetic, 36),
            meaning = clampText(firstMeaningLine(meaning).ifBlank { "（无释义）" }, 64),
        )
    }

    private fun extractWordAndPhonetic(front: String): Pair<String, String> {
        val lines = front.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return "" to ""
        var first = lines[0]
        var phonetic = ""
        val ipaMatch = IPA_REGEX.find(first)
        if (ipaMatch != null && ipaMatch.range.first > 0) {
            phonetic = ipaMatch.value.trim()
            first = first.removeRange(ipaMatch.range).trim()
        } else if (lines.size >= 2 && looksLikePhonetic(lines[1])) {
            phonetic = lines[1].trim()
        }
        return first to phonetic
    }

    private fun extractPhoneticFromMeaning(existingPhonetic: String, back: String): Pair<String, String> {
        if (existingPhonetic.isNotBlank()) return existingPhonetic to back
        val lines = back.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return "" to ""
        if (lines.size >= 2 && looksLikePhonetic(lines[0])) {
            return lines[0].trim() to lines.drop(1).joinToString("；")
        }
        val ipa = IPA_REGEX.find(lines[0])
        if (ipa != null) {
            val cleaned = lines[0].removeRange(ipa.range).trim()
            val rest = (listOf(cleaned) + lines.drop(1)).filter { it.isNotBlank() }.joinToString("；")
            return ipa.value.trim() to rest
        }
        return "" to lines.joinToString("；")
    }

    private fun looksLikePhonetic(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith("/") && t.endsWith("/") && t.length <= 40) ||
            (t.startsWith("[") && t.endsWith("]") && t.length <= 40)
    }

    private fun firstMeaningLine(text: String): String {
        val joined = text.lines().filter { it.isNotBlank() }.take(2).joinToString("；")
        return joined.trim()
    }

    private fun clampText(text: String, maxChars: Int): String =
        if (text.length <= maxChars) text else text.take(maxChars - 1).trimEnd() + "…"

    private fun decodeEntities(input: String): String =
        input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
}
