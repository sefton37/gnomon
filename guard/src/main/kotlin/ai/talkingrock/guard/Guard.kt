package ai.talkingrock.guard

/**
 * The scam and spam guard. Build one per pattern pack ([pack] is the pack's JSON text, handed in by the host), then
 * call [assess] for each message. The engine reads no files, no clock and no network, uses no randomness, and gives
 * one answer for one input. It can only warn; it has no way to say a message is fine.
 */
class Guard(pack: String, private val classifier: Classifier? = null) {
    private val loaded: PackLoad = try {
        PackLoader.load(pack)
    } catch (e: RuntimeException) {
        PackLoad.Rejected("malformed")
    }
    private val pk: Pack? = (loaded as? PackLoad.Loaded)?.pack
    private val index: Matcher.Index? = pk?.let { Matcher.Index(it) }

    fun packStatus(): PackStatus = when (loaded) {
        is PackLoad.Loaded -> PackStatus.Valid(loaded.pack.version, loaded.pack.entryLanguages, loaded.pack.shipped)
        is PackLoad.Rejected -> PackStatus.Invalid(loaded.code)
    }

    /** Never throws. An invalid pack, an empty message and a hostile one all give [GuardResult.Silent]. */
    fun assess(input: GuardInput): GuardResult {
        val p = pk ?: return GuardResult.Silent
        val ix = index ?: return GuardResult.Silent
        // A pack that ships no language is fully silent: link checks are language-neutral, so they must not outlive the decision.
        if (p.shipped.isEmpty()) return GuardResult.Silent
        val body = input.text.take(MAX_INPUT_CHARS)
        val title = input.title?.take(MAX_TITLE_CHARS)
        val whole = if (title.isNullOrEmpty()) body else title + "\n" + body
        val signals = try {
            read(p, ix, whole, input.senderSavedContact)
        } catch (e: RuntimeException) {
            return GuardResult.Silent
        }
        val rules = decide(signals, p, input.senderSavedContact)
        if (rules.warning != null) return rules.warning
        return addFromClassifier(rules.weakCodes, body, p)
    }

    private fun read(p: Pack, ix: Matcher.Index, whole: String, saved: Boolean?): Signals {
        val found = Matcher.match(ix, Normalise.scan(Normalise.fold(whole)))
        val scores = HashMap(Matcher.score(found.filter { it.family != Family.PROMO }.toSet()))
        val promo = found.count { it.family == Family.PROMO }
        var link = LinkClass.NONE
        var shortener = false
        for ((host, userinfo) in Links.hosts(Normalise.basic(whole))) {
            val c = Links.classify(host, userinfo, p)
            if (c == LinkClass.SHORTENER) shortener = true else if (c > link) link = c
        }
        return Signals(scores, promo, link, shortener)
    }

    private class Verdict(val warning: GuardResult.Warning?, val weakCodes: List<ReasonCode>)

    private fun decide(s: Signals, p: Pack, saved: Boolean?): Verdict {
        val scores = HashMap(s.familyScore)
        // A saved contact asking for money is a person asking, so the payment signal alone is set aside. The host
        // flag never softens a lookalike link, an OTP-sharing ask or any other family.
        if (saved == true) scores.remove(Family.PAYMENT)
        val linkScore = when (s.link) {
            LinkClass.LOOKALIKE_STRONG -> 3
            LinkClass.LOOKALIKE_WEAK -> 2
            else -> 0
        }
        val shortScore = if (s.shortener) 2 else 0
        val unknown = if (saved == false) 1 else 0
        val total = scores.values.sum() + linkScore + shortScore + unknown
        val strong = (scores.values.maxOrNull() ?: 0) >= 3 || linkScore >= 3

        val codes = LinkedHashSet<ReasonCode>()
        for (f in Family.values()) if (scores.containsKey(f)) codes.add(f.code)
        if (linkScore > 0) codes.add(ReasonCode.LOOKALIKE_LINK)
        if (shortScore > 0) codes.add(ReasonCode.SHORTENED_LINK)

        if ((strong && total >= 3) || total >= 5) {
            if (unknown > 0) codes.add(ReasonCode.UNKNOWN_SENDER)
            return Verdict(GuardResult.Warning(Kind.SCAM, codes.sortedBy { it.ordinal }, p.version), emptyList())
        }
        if (s.promoCount >= PROMO_THRESHOLD && saved != true) {
            return Verdict(GuardResult.Warning(Kind.SPAM, listOf(ReasonCode.PROMO_BULK), p.version), emptyList())
        }
        if (unknown > 0) codes.add(ReasonCode.UNKNOWN_SENDER)
        if (s.promoCount > 0) codes.add(ReasonCode.PROMO_BULK)
        return Verdict(null, codes.sortedBy { it.ordinal })
    }

    /** The model slot: it may turn silence into a warning and nothing else. Any failure leaves the silence. */
    private fun addFromClassifier(weak: List<ReasonCode>, body: String, p: Pack): GuardResult {
        val c = classifier ?: return GuardResult.Silent
        val label = try {
            c.label(body, weak)
        } catch (e: Exception) {
            ModelLabel.NONE
        } catch (e: StackOverflowError) {
            ModelLabel.NONE
        } catch (e: OutOfMemoryError) {
            ModelLabel.NONE
        }
        return when (label) {
            ModelLabel.SCAM -> GuardResult.Warning(Kind.SCAM, listOf(ReasonCode.MODEL_FLAG), p.version)
            ModelLabel.SPAM -> GuardResult.Warning(Kind.SPAM, listOf(ReasonCode.MODEL_FLAG), p.version)
            ModelLabel.NONE -> GuardResult.Silent
        }
    }

    companion object {
        /** Text beyond this many characters is not read. */
        const val MAX_INPUT_CHARS = 4000
        private const val MAX_TITLE_CHARS = 200
        private const val PROMO_THRESHOLD = 3
    }
}
