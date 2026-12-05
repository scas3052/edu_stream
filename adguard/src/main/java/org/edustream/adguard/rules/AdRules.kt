package org.edustream.adguard.rules

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.edustream.adguard.detect.TermMatcher

/**
 * The detection rules, loaded from JSON (assets/adguard/rules.json, or a newer file an admin downloads at runtime).
 *
 * They contain only generic ad-industry vocabulary and URL/markup shapes - never a list of ad servers - and are
 * applied as additive evidence. Changing them does not require a new app build.
 */
@Serializable
data class AdRules(
    val version: Int = 1,
    val updated: String = "",
    val description: String = "",
    val thresholds: Thresholds = Thresholds(),
    val keyTerms: TermSet = TermSet(),
    val protectiveKeyTerms: List<String> = emptyList(),
    val protectedKeys: List<String> = emptyList(),
    val contentFields: ContentFields = ContentFields(),
    val typeKeys: List<String> = emptyList(),
    val adTypeValues: List<String> = emptyList(),
    val vastSchemaKeys: List<String> = emptyList(),
    val scheduleTimeKeys: List<String> = emptyList(),
    val scheduleDurationKeys: List<String> = emptyList(),
    val url: UrlRules = UrlRules(),
    val markup: MarkupRules = MarkupRules(),
    val hls: HlsRules = HlsRules(),
    val dash: DashRules = DashRules(),
    val learning: LearningRules = LearningRules(),
)

@Serializable
data class Thresholds(
    val removeMember: Double = 1.0,
    val removeContentItem: Double = 1.3,
    val blockRequest: Double = 1.2,
    val blockPlayerMedia: Double = 2.5,
    val learn: Double = 1.8,
    val streamRemove: Double = 1.0,
    val maxStreamRemovalFraction: Double = 0.6,
    val durationToleranceSeconds: Double = 2.5,
    val durationTolerancePercent: Double = 3.0,
)

@Serializable
data class TermSet(
    val exact: Map<String, Double> = emptyMap(),
    val prefix: Map<String, Double> = emptyMap(),
)

@Serializable
data class ContentFields(
    val id: List<String> = emptyList(),
    val title: List<String> = emptyList(),
    val media: List<String> = emptyList(),
    val thumbnail: List<String> = emptyList(),
    val duration: List<String> = emptyList(),
    val core: List<String> = emptyList(),
    val containers: List<String> = emptyList(),
)

@Serializable
data class UrlRules(
    val hostTerms: TermSet = TermSet(),
    val hostIgnore: List<String> = emptyList(),
    val pathTerms: TermSet = TermSet(),
    val fileNamePatterns: List<String> = emptyList(),
    val fileNameWeight: Double = 0.8,
    val queryKeys: Map<String, Double> = emptyMap(),
    val queryValueTerms: Map<String, Double> = emptyMap(),
    val macroPatterns: List<String> = emptyList(),
    val macroWeight: Double = 1.0,
    val foreignOriginWeight: Double = 0.15,
    val trustedOriginWeight: Double = -0.6,
    val learnedHostWeight: Double = 2.0,
    val learnedPathWeight: Double = 1.5,
)

@Serializable
data class MarkupRules(
    val adMarkupPatterns: List<String> = emptyList(),
    val adMarkupWeight: Double = 1.5,
    val htmlAdHints: List<String> = emptyList(),
    val htmlAdHintWeight: Double = 0.6,
)

@Serializable
data class HlsRules(
    val cueOutPrefixes: List<String> = listOf("#EXT-X-CUE-OUT"),
    val cueOutContPrefixes: List<String> = listOf("#EXT-X-CUE-OUT-CONT"),
    val cueInPrefixes: List<String> = listOf("#EXT-X-CUE-IN"),
    val spliceTagPrefixes: List<String> = emptyList(),
    val markerOnlyPrefixes: List<String> = emptyList(),
    val interstitialClasses: List<String> = emptyList(),
    val strongDateRangeTerms: List<String> = emptyList(),
    val weakDateRangeTerms: List<String> = emptyList(),
    val markerWeight: Double = 1.5,
    val foreignHostWeight: Double = 0.4,
    val foreignPathWeight: Double = 0.25,
    val namingOutlierWeight: Double = 0.15,
    val typicalAdDurationWeight: Double = 0.1,
    val maxTypicalAdSeconds: Double = 120.0,
)

@Serializable
data class DashRules(
    val scte35Schemes: List<String> = emptyList(),
    val adPeriodTerms: List<String> = emptyList(),
)

@Serializable
data class LearningRules(
    val enabled: Boolean = true,
    val maxEntries: Int = 500,
    val expireDays: Int = 60,
    val neverLearnKeys: List<String> = emptyList(),
)

/** Rules pre-processed for fast matching (sets, compiled regexes). Immutable and thread-safe. */
class CompiledRules(val raw: AdRules) {
    val t = raw.thresholds
    val keyMatcher = TermMatcher(raw.keyTerms)
    val protective: Set<String> = raw.protectiveKeyTerms.map { it.lowercase() }.toSet()
    val protectedKeys: Set<String> = raw.protectedKeys.map { it.lowercase() }.toSet()
    val contentId: List<String> = raw.contentFields.id
    val contentTitle: List<String> = raw.contentFields.title
    val contentMedia: List<String> = raw.contentFields.media
    val contentThumb: List<String> = raw.contentFields.thumbnail
    val contentDuration: List<String> = raw.contentFields.duration
    val contentCore: Set<String> = (raw.contentFields.core + contentId + contentTitle + contentMedia + contentThumb + contentDuration).toSet()
    val contentContainers: Set<String> = raw.contentFields.containers.toSet()
    val typeKeys: Set<String> = raw.typeKeys.toSet()
    val adTypeValues: Set<String> = raw.adTypeValues.toSet()
    val vastKeys: Set<String> = raw.vastSchemaKeys.toSet()
    val scheduleTimeKeys: Set<String> = raw.scheduleTimeKeys.toSet()
    val scheduleDurationKeys: Set<String> = raw.scheduleDurationKeys.toSet()
    val hostMatcher = TermMatcher(raw.url.hostTerms)
    val hostIgnore: Set<String> = raw.url.hostIgnore.toSet()
    val pathMatcher = TermMatcher(raw.url.pathTerms)
    val fileNameRegexes: List<Regex> = raw.url.fileNamePatterns.map { Regex(it, RegexOption.IGNORE_CASE) }
    val queryKeys: Map<String, Double> = raw.url.queryKeys.mapKeys { it.key.lowercase() }
    val queryValues: Map<String, Double> = raw.url.queryValueTerms.mapKeys { it.key.lowercase() }
    val macroRegexes: List<Regex> = raw.url.macroPatterns.map { Regex(it) }
    val markupRegexes: List<Regex> = raw.markup.adMarkupPatterns.map { Regex(it, RegexOption.IGNORE_CASE) }
    val htmlHintRegexes: List<Regex> = raw.markup.htmlAdHints.map { Regex(it, RegexOption.IGNORE_CASE) }
    val hls = raw.hls
    val strongDateRangeTerms: Set<String> = raw.hls.strongDateRangeTerms.toSet()
    val weakDateRangeTerms: Set<String> = raw.hls.weakDateRangeTerms.toSet()
    val dashAdTerms: Set<String> = raw.dash.adPeriodTerms.toSet()
    val neverLearnKeys: Set<String> = raw.learning.neverLearnKeys.toSet()
}

object AdRulesParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Parses and fully validates a rules file; throws IllegalArgumentException with a readable message. */
    fun parse(text: String): CompiledRules {
        val raw = try {
            json.decodeFromString(AdRules.serializer(), text)
        } catch (e: Exception) {
            throw IllegalArgumentException("Not a valid rules file: ${e.message}")
        }
        require(raw.version > 0) { "Rules file has no version" }
        require(raw.keyTerms.exact.isNotEmpty() || raw.keyTerms.prefix.isNotEmpty()) { "Rules file has no keyTerms" }
        require(raw.contentFields.id.isNotEmpty() && raw.contentFields.title.isNotEmpty()) { "Rules file has no contentFields" }
        return try {
            CompiledRules(raw)
        } catch (e: Exception) {
            throw IllegalArgumentException("A pattern in the rules file is invalid: ${e.message}")
        }
    }
}
