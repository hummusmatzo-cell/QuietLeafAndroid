package com.quietleaf.android.model

/**
 * Pure-JVM codec for the structured Translation Glossary.
 * Supports both legacy `orig = trans` lines and categorized `[Имя] orig = trans` lines.
 */
object GlossaryCodec {
    private val categoryLineRegex = Regex("""^\[(Имя|Место|Термин|Character|Place|Term)]\s*(.+?)\s*=\s*(.+)$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): List<GlossaryEntry> {
        if (raw.isBlank()) return emptyList()
        val out = mutableListOf<GlossaryEntry>()
        val seen = linkedMapOf<String, Int>()
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val catMatch = categoryLineRegex.matchEntire(trimmed)
            val entry = if (catMatch != null) {
                val catLabel = catMatch.groupValues[1].lowercase()
                val category = when (catLabel) {
                    "имя", "character" -> GlossaryCategory.CHARACTER
                    "место", "place" -> GlossaryCategory.PLACE
                    else -> GlossaryCategory.TERM
                }
                val src = catMatch.groupValues[2].trim()
                val dst = catMatch.groupValues[3].trim()
                if (src.isEmpty() || dst.isEmpty()) null else GlossaryEntry(src, dst, category)
            } else {
                val eq = trimmed.indexOf('=')
                if (eq <= 0 || eq >= trimmed.lastIndex) null
                else {
                    val src = trimmed.substring(0, eq).trim()
                    val dst = trimmed.substring(eq + 1).trim()
                    if (src.isEmpty() || dst.isEmpty()) null else GlossaryEntry(src, dst, GlossaryCategory.TERM)
                }
            }
            if (entry != null) {
                val key = entry.source.lowercase()
                val existingIdx = seen[key]
                if (existingIdx != null) {
                    out[existingIdx] = entry
                } else {
                    seen[key] = out.size
                    out.add(entry)
                }
            }
        }
        return out
    }

    fun format(entries: List<GlossaryEntry>): String {
        return entries
            .map { it.copy(source = it.source.trim(), target = it.target.trim()) }
            .filter { it.source.isNotEmpty() && it.target.isNotEmpty() }
            .joinToString("\n") { e -> "[${e.category.label}] ${e.source} = ${e.target}" }
    }

    fun upsert(raw: String, entry: GlossaryEntry): String {
        val src = entry.source.replace('\n', ' ').trim()
        val dst = entry.target.replace('\n', ' ').trim()
        if (src.isEmpty() || dst.isEmpty()) return raw
        val cleaned = entry.copy(source = src, target = dst)
        val list = parse(raw).toMutableList()
        val idx = list.indexOfFirst { it.source.equals(src, ignoreCase = true) }
        if (idx >= 0) {
            list[idx] = cleaned
        } else {
            list.add(cleaned)
        }
        return format(list)
    }

    fun remove(raw: String, source: String): String {
        val target = source.trim()
        if (target.isEmpty()) return raw
        val kept = parse(raw).filterNot { it.source.equals(target, ignoreCase = true) }
        return format(kept)
    }
}
