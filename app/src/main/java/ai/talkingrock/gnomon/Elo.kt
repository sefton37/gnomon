package ai.talkingrock.gnomon

import kotlin.math.exp
import kotlin.math.pow

/**
 * Elo rating arithmetic, ported design from Lithium, an earlier project by the same author.
 *
 * Source and licence: Lithium (MIT, Copyright 2026 Talking Rock). `ui/training/Elo.kt` (`updateElo`, K = 32, last
 * touched at commit 1113b4e) gives the update; `ai/scoring/Scorer.kt` gives the shrinkage constants K0 = 10 and K1 = 5
 * and the sigmoid reading of a rating; `ai/scoring/ScoringRefit.kt` gives the implicit step sizes 8 and 4. Same author
 * and same licence, so nothing here comes from a share-alike or non-commercial source. `tools/elo_golden.py` parses
 * those constants out of the Lithium tree and writes the golden cases `EloTest` replays.
 *
 * What differs: ratings are unrounded `Double` values (Lithium rounds to a whole number, which would lose a K = 4 step),
 * and a feedback event is one match against a fixed reference rating of 1200 (pointwise), not a pairwise battle.
 * Against a fixed opponent the Elo update is exactly one online logistic step, which the test
 * `fixedReferenceOpponentEqualsLogisticOnline` shows.
 */
object Elo {
    /** Lithium Scorer.kt: pseudo-count shrinking an app rating toward its parent (there, the global mean 0.5). */
    const val K0 = 10.0

    /** Lithium Scorer.kt: pseudo-count shrinking a channel rating toward its app. */
    const val K1 = 5.0

    /** New in Gnomon: pseudo-count shrinking a person rating toward its channel. */
    const val K2 = 3.0

    /** Lithium Elo.kt: the step for an explicit judgment (here: Not important, Always show). */
    const val K_EXPLICIT = 32.0

    /** Lithium ScoringRefit.kt: the step for an implicit channel-level judgment (an open, a swipe). */
    const val K_IMPLICIT_CHANNEL = 8.0

    /** Lithium ScoringRefit.kt: the step for an implicit app-level judgment. */
    const val K_IMPLICIT_APP = 4.0

    /** The rating every bucket starts at and every match is played against (Lithium's REF_ELO). */
    const val REFERENCE = 1200.0

    /** Ratings stay in this band so a long run of one signal cannot saturate a bucket for good. */
    const val MIN_RATING = 400.0
    const val MAX_RATING = 2000.0

    private const val SCALE = 400.0

    /** The Elo expectation against the fixed reference: the share of matches a bucket at [rating] would win. */
    fun expected(rating: Double): Double = 1.0 / (1.0 + 10.0.pow((REFERENCE - rating) / SCALE))

    /** One match against the reference: [actual] is 1 for a win, 0 for a loss. Lithium's formula, left side, unrounded. */
    fun update(rating: Double, actual: Double, k: Double): Double = rating + k * (actual - expected(rating))

    /** [update] kept inside the band. */
    fun step(rating: Double, actual: Double, k: Double): Double = update(rating, actual, k).coerceIn(MIN_RATING, MAX_RATING)

    /** Lithium's reading of a rating, sigmoid((rating - 1200) / 400); kept for the golden parity test. */
    fun lithiumReading(rating: Double): Double = 1.0 / (1.0 + exp(-(rating - REFERENCE) / SCALE))

    /** Lithium Scorer.kt shrinkage: (n * raw + k * parent) / (n + k). With no evidence the parent is returned. */
    fun shrink(raw: Double, n: Double, k: Double, parent: Double): Double = (n * raw + k * parent) / (n + k)
}
