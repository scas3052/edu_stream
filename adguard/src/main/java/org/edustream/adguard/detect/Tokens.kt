package org.edustream.adguard.detect

import org.edustream.adguard.rules.TermSet

/** Splits identifiers such as "adBreaks", "x_pl", "VASTTagURL" or "creative_15s_001" into lower-case words. */
object Tokens {
    private val splitter =
        Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])|[^A-Za-z0-9]+")

    fun split(text: String): List<String> =
        text.split(splitter).filter { it.isNotEmpty() }.map { it.lowercase() }

    /** "thumbnail_url", "thumbnailUrl" and "Thumbnail-URL" all become "thumbnailurl". */
    fun normalizeKey(key: String): String = buildString(key.length) {
        for (c in key) if (c.isLetterOrDigit()) append(c.lowercaseChar())
    }
}

/**
 * Matches words against weighted vocabulary. Exact terms match whole words only ("ad" never matches "address");
 * prefix terms match the start of a word ("sponsor" matches "sponsored"). Adjacent words are also joined, so
 * "ad" + "breaks" is recognised as "adbreaks".
 */
class TermMatcher(set: TermSet) {
    private val exact: Map<String, Double> = set.exact.mapKeys { it.key.lowercase() }
    private val prefix: List<Pair<String, Double>> =
        set.prefix.entries.map { it.key.lowercase() to it.value }.sortedByDescending { it.first.length }

    data class Match(val weight: Double, val terms: List<String>)

    fun weightOf(token: String): Double {
        exact[token]?.let { return it }
        for ((p, w) in prefix) if (token.startsWith(p)) return w
        return 0.0
    }

    fun match(tokens: List<String>): Match {
        if (tokens.isEmpty()) return Match(0.0, emptyList())
        val candidates = ArrayList<String>(tokens.size * 2 + 1)
        candidates.addAll(tokens)
        for (i in 0 until tokens.size - 1) candidates.add(tokens[i] + tokens[i + 1])
        if (tokens.size > 2) candidates.add(tokens.joinToString(""))
        val hits = LinkedHashMap<String, Double>()
        for (c in candidates) {
            val w = weightOf(c)
            if (w > 0) hits[c] = maxOf(hits[c] ?: 0.0, w)
        }
        if (hits.isEmpty()) return Match(0.0, emptyList())
        val values = hits.values.sortedDescending()
        val bonus = minOf(0.3, 0.15 * (values.size - 1))
        return Match(values.first() + bonus, hits.keys.toList())
    }
}

/** Additive evidence with human-readable reasons (shown in the debug screen). */
class Evidence(score: Double = 0.0, reasons: List<String> = emptyList()) {
    var score: Double = score
        private set
    val reasons: MutableList<String> = reasons.toMutableList()

    fun add(weight: Double, reason: String): Evidence {
        if (weight != 0.0) {
            score += weight
            if (reason.isNotBlank()) reasons += reason
        }
        return this
    }

    fun merge(other: Evidence, factor: Double = 1.0): Evidence {
        if (other.score != 0.0) {
            score += other.score * factor
            reasons += other.reasons
        }
        return this
    }

    fun scale(factor: Double, reason: String) {
        score *= factor
        reasons += reason
    }

    fun clampAtZero(): Evidence {
        if (score < 0) score = 0.0
        return this
    }

    override fun toString() = "%.2f %s".format(score, reasons)
}
