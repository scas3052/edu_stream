package org.edustream.adguard.net

import okhttp3.HttpUrl
import org.edustream.adguard.detect.Tokens
import org.edustream.adguard.detect.UrlScorer
import org.edustream.adguard.learn.AdKnowledge
import org.edustream.adguard.rules.CompiledRules
import org.edustream.adguard.trust.TrustRegistry

/**
 * Layer 2 - decides whether an outgoing request may leave the app.
 * The app's own API calls and the selected lesson's stream are always allowed; anything else is allowed unless
 * its URL carries enough ad / tracking evidence (or comes from a source learned earlier).
 */
class RequestFilter(
    private val rules: () -> CompiledRules,
    private val scorer: UrlScorer,
    private val knowledge: AdKnowledge,
    private val trust: TrustRegistry,
) {
    enum class BlockKind { AD_MARKUP, TRACKER, AD_MEDIA }

    sealed class Decision {
        data class Allow(val score: Double, val reasons: List<String>) : Decision()
        data class Block(val kind: BlockKind, val score: Double, val reasons: List<String>) : Decision()
    }

    fun decide(url: HttpUrl, purpose: RequestPurpose): Decision {
        if (purpose == RequestPurpose.API || purpose == RequestPurpose.RULES_UPDATE) {
            return Decision.Allow(0.0, listOf("the app's own API call"))
        }
        val isPlayer = purpose == RequestPurpose.PLAYER || purpose == RequestPurpose.PLAYER_PREVIEW
        if (isPlayer && trust.scopeFor(url) != null) return Decision.Allow(0.0, listOf("part of the selected lesson's stream"))
        if (isPlayer && trust.bypassVideoId != null) return Decision.Allow(0.0, listOf("fail-safe: lesson playing without cleaning"))
        val r = rules()
        val ev = scorer.score(url)
        val threshold = if (isPlayer) r.t.blockPlayerMedia else r.t.blockRequest
        if (ev.score < threshold) return Decision.Allow(ev.score, ev.reasons)
        val words = (Tokens.split(url.encodedPath) + Tokens.split(url.encodedQuery.orEmpty())).toSet()
        val kind = when {
            words.any { it == "vast" || it == "vmap" || it == "vpaid" } -> BlockKind.AD_MARKUP
            isPlayer -> BlockKind.AD_MEDIA
            else -> BlockKind.TRACKER
        }
        if (ev.score >= r.t.learn) knowledge.learnHost(url.host, "blocked ad/tracking request")
        return Decision.Block(kind, ev.score, ev.reasons)
    }
}
