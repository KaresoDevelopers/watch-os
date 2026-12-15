package com.kareso.jarvis.gateway.memory

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Memory side of "Ask Compadre":
 *  - picks the saved entries most related to a question and builds the Gemini prompt.
 */
internal object MemoryAssistant {
    /** Most related entries, plus the latest few so follow-up questions work. Oldest first. */
    fun related(store: MemoryStore, question: String): List<MemoryStore.Entry> {
        val all = store.recent(SCAN_LIMIT)
        if (all.isEmpty()) return emptyList()
        val words = keywords(question)
        val scored = all.mapIndexedNotNull { index, entry ->
            val text = (entry.text + " " + entry.answer.orEmpty()).lowercase(Locale.ROOT)
            val hits = words.count { it in text }
            if (hits == 0) null else Triple(entry, hits, index)
        }.sortedWith(compareByDescending<Triple<MemoryStore.Entry, Int, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
            .take(MAX_RELATED)
        val latest = all.take(ALWAYS_INCLUDE_LATEST)
        return (scored + latest).distinctBy { it.id }.sortedBy { it.time }
    }

    fun buildPrompt(question: String, memories: List<MemoryStore.Entry>, webSearch: Boolean): String = buildString {
        appendLine("You are Compadre, a friendly voice assistant the user talks to through their smartwatch.")
        appendLine("Current date and time on the user's phone: " + SimpleDateFormat("EEEE d MMMM yyyy, HH:mm zzz", Locale.ENGLISH).format(Date()) + ".")
        if (webSearch) appendLine("Use Google Search for anything about people, news, places, prices, sports, weather or other facts that may have changed, and give the current answer.")
        appendLine("Answer in at most 3 short sentences: the reply is shown on a small watch screen and spoken aloud.")
        appendLine("Use plain text, no markdown or lists.")
        if (memories.isNotEmpty()) {
            appendLine()
            appendLine("Notes from the user's earlier conversations with you, oldest first.")
            appendLine("Use them only if they help answer the question. Never invent memories; if the notes don't contain the answer, say so or answer normally.")
            var used = 0
            for (m in memories) {
                val line = format(m)
                if (used + line.length > MAX_CONTEXT_CHARS) break
                appendLine(line)
                used += line.length
            }
        }
        appendLine()
        append("User: ").append(question)
    }

    fun describeForMock(memories: List<MemoryStore.Entry>): String =
        if (memories.isEmpty()) {
            "No saved memories matched."
        } else {
            "Memories that would go with this question: " +
                memories.takeLast(3).joinToString(" | ") { it.text.take(60) }
        }

    private fun format(m: MemoryStore.Entry): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(m.time))
        return when (m.kind) {
            MemoryStore.Kind.NOTE -> "[$time] Note: ${m.text}"
            MemoryStore.Kind.EXCHANGE -> "[$time] User asked: ${m.text} / Compadre answered: ${m.answer.orEmpty()}"
        }
    }

    private fun keywords(text: String): Set<String> =
        text.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && it !in STOPWORDS }
            .toSet()

    private const val SCAN_LIMIT = 1_000
    private const val MAX_RELATED = 12
    private const val ALWAYS_INCLUDE_LATEST = 4
    private const val MAX_CONTEXT_CHARS = 6_000

    private val STOPWORDS = setOf(
        "the", "and", "for", "are", "was", "were", "what", "when", "where", "who", "why", "how", "did",
        "does", "you", "your", "she", "her", "his", "him", "they", "them", "that", "this", "with", "about",
        "from", "have", "has", "had", "can", "could", "would", "should", "will", "tell", "say", "said",
        "want", "wanted", "please", "compadre", "hey", "remember", "there", "their", "which", "into",
    )
}
