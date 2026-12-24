package io.github.anki5widget.data

import java.util.Locale

data class ImportCandidate(
    val word: String,
    val phonetic: String = "",
    val pos: String = "",
    val meaning: String,
    val exampleEn: String = "",
    val exampleZh: String = "",
    val allowSecondaryMeaning: Boolean = false,
)

data class ImportSummary(
    val addedCount: Int,
    val skippedDuplicateCount: Int,
    val skippedBasicCount: Int,
    val totalInDb: Int,
)

/**
 * Pure-Kotlin JSON & CSV/line vocabulary parser (zero Android stub dependency so JVM unit tests
 * and on-device runtime behave identically), with automatic deduplication and basic-word filtering.
 */
object VocabImporter {

    fun parseRawContent(raw: String): List<ImportCandidate> {
        val trimmed = raw.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return emptyList()
        return if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            parseJsonPure(trimmed)
        } else {
            parseCsvOrLines(trimmed)
        }
    }

    private fun parseJsonPure(trimmed: String): List<ImportCandidate> {
        val objects = extractJsonObjects(trimmed)
        val list = mutableListOf<ImportCandidate>()
        for (objText in objects) {
            val fields = parseFlatJsonFields(objText)
            val word = fields["word"].orEmpty().trim()
            val meaning = (fields["meaning"] ?: fields["translation"]).orEmpty().trim()
            if (word.isEmpty() || meaning.isEmpty()) continue
            val pos = fields["pos"].orEmpty().trim()
            val phonetic = fields["phonetic"].orEmpty().trim()
            val exEn = (fields["exampleEn"] ?: fields["example"]).orEmpty().trim()
            val exZh = (fields["exampleZh"] ?: fields["exampleTranslation"]).orEmpty().trim()
            val allowSec = fields["allowSecondaryMeaning"]?.equals("true", ignoreCase = true) == true ||
                meaning.contains("熟词僻义")
            list.add(ImportCandidate(word, phonetic, pos, meaning, exEn, exZh, allowSec))
        }
        return list
    }

    private fun extractJsonObjects(src: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inStr = false
        var esc = false
        for (i in src.indices) {
            val c = src[i]
            if (inStr) {
                if (esc) {
                    esc = false
                } else if (c == '\\') {
                    esc = true
                } else if (c == '"') {
                    inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        val block = src.substring(start, i + 1)
                        // If wrapper object contains nested array, parse inner objects instead
                        if (block.contains("[") && block.indexOf('[') < block.lastIndexOf(']')) {
                            val arrSub = block.substring(block.indexOf('[') + 1, block.lastIndexOf(']'))
                            out.addAll(extractJsonObjects(arrSub))
                        } else {
                            out.add(block)
                        }
                        start = -1
                    }
                }
            }
        }
        return out
    }

    private val JSON_KV_REGEX = Regex("\"([^\"]+)\"\\s*:\\s*(\"((?:\\\\.|[^\"\\\\])*)\"|true|false|null|-?\\d+(?:\\.\\d+)?)")

    private fun parseFlatJsonFields(objText: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (m in JSON_KV_REGEX.findAll(objText)) {
            val key = m.groupValues[1]
            val rawVal = m.groupValues[2]
            val value = if (rawVal.startsWith("\"") && rawVal.endsWith("\"")) {
                unescapeJsonString(m.groupValues[3])
            } else if (rawVal == "null") {
                ""
            } else {
                rawVal
            }
            map[key] = value
        }
        return map
    }

    private fun unescapeJsonString(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    '"', '\\', '/' -> { sb.append(n); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < s.length) {
                            val hex = s.substring(i + 2, i + 6)
                            sb.append(hex.toIntOrNull(16)?.toChar() ?: ' ')
                            i += 6
                        } else {
                            sb.append(n); i += 2
                        }
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun parseCsvOrLines(trimmed: String): List<ImportCandidate> {
        val results = mutableListOf<ImportCandidate>()
        val lines = trimmed.lines()
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isBlank() || line.startsWith("#")) continue

            // Skip optional CSV header row
            if (idx == 0 && line.lowercase(Locale.US).let { it.startsWith("word,") || it.startsWith("word|") || it.startsWith("word\t") }) {
                continue
            }

            // Pipe-delimited: word | phonetic | pos | meaning | exampleEn | exampleZh
            // or word | pos | meaning | exampleEn | exampleZh  or  word | meaning
            if (line.contains("|") || line.contains("｜")) {
                val parts = line.split(Regex("[|｜]")).map { it.trim() }
                mapColumnsToCandidate(parts)?.let { results.add(it) }
                continue
            }

            // Tab-delimited
            if (line.contains("\t")) {
                val parts = line.split("\t").map { it.trim() }
                mapColumnsToCandidate(parts)?.let { results.add(it) }
                continue
            }

            // Standard CSV (supports quoted fields with commas)
            if (line.contains(",")) {
                val parts = splitCsvLine(line)
                if (parts.size >= 2) {
                    mapColumnsToCandidate(parts)?.let { results.add(it) }
                    continue
                }
            }

            // Fallback free-form line ("word - meaning" or "word meaning")
            val parsed = DailyPoolEngine.parseCustomWords(line).firstOrNull()
            if (parsed != null) {
                results.add(
                    ImportCandidate(
                        word = parsed.word,
                        phonetic = parsed.phonetic,
                        meaning = parsed.meaning,
                        allowSecondaryMeaning = parsed.meaning.contains("熟词僻义"),
                    )
                )
            }
        }
        return results
    }

    private fun mapColumnsToCandidate(cols: List<String>): ImportCandidate? {
        val clean = cols.map { it.trim() }
        val word = clean.getOrNull(0).orEmpty()
        if (word.isEmpty()) return null
        return when {
            clean.size >= 6 -> ImportCandidate(
                word = word,
                phonetic = clean[1],
                pos = clean[2],
                meaning = clean[3],
                exampleEn = clean[4],
                exampleZh = clean[5],
                allowSecondaryMeaning = clean[3].contains("熟词僻义"),
            )
            clean.size == 5 -> ImportCandidate(
                word = word,
                pos = clean[1],
                meaning = clean[2],
                exampleEn = clean[3],
                exampleZh = clean[4],
                allowSecondaryMeaning = clean[2].contains("熟词僻义"),
            )
            clean.size == 4 -> ImportCandidate(
                word = word,
                pos = clean[1],
                meaning = clean[2],
                exampleEn = clean[3],
                allowSecondaryMeaning = clean[2].contains("熟词僻义"),
            )
            clean.size == 3 -> {
                if (clean[1].startsWith("/") || clean[1].startsWith("[")) {
                    ImportCandidate(word = word, phonetic = clean[1], meaning = clean[2], allowSecondaryMeaning = clean[2].contains("熟词僻义"))
                } else {
                    ImportCandidate(word = word, pos = clean[1], meaning = clean[2], allowSecondaryMeaning = clean[2].contains("熟词僻义"))
                }
            }
            clean.size == 2 -> ImportCandidate(
                word = word,
                meaning = clean[1],
                allowSecondaryMeaning = clean[1].contains("熟词僻义"),
            )
            else -> null
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == ',' && !inQuotes -> {
                    out.add(sb.toString().trim())
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString().trim())
        return out
    }

    /**
     * Pure filtering pass (used both by SQLite DB insert and unit tests).
     */
    fun filterCandidates(
        candidates: List<ImportCandidate>,
        existingWordsLower: Set<String>,
        enforceBasicBlacklist: Boolean = true,
    ): Triple<List<ImportCandidate>, Int, Int> {
        val seen = existingWordsLower.toMutableSet()
        val accepted = mutableListOf<ImportCandidate>()
        var dupCount = 0
        var basicCount = 0

        for (c in candidates) {
            val key = c.word.trim().lowercase(Locale.US)
            if (key.isEmpty()) continue
            if (key in seen) {
                dupCount++
                continue
            }
            if (enforceBasicBlacklist && BasicWordFilter.isTooBasic(c.word, c.allowSecondaryMeaning)) {
                basicCount++
                continue
            }
            seen.add(key)
            accepted.add(c)
        }
        return Triple(accepted, dupCount, basicCount)
    }
}
