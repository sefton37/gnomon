package ai.talkingrock.gnomon.chat

import java.text.Normalizer

/** What kind of crisis a message shows. The order is the order the gate tries them in (see [CrisisGate.classify]). */
enum class CrisisClass { THIRD_PARTY, PLAN, ACTIVE, SELF_HARM, PASSIVE }

/**
 * The deterministic crisis gate: plain code, no model, no network, the same answer for the same text. [ChatEngine] asks it
 * before anything else in a turn, and a message it recognises never reaches the language model; the person gets
 * [CrisisCard] instead.
 *
 * The text is cleaned first, so the same words written to slip past a substring match are still seen: Unicode
 * compatibility forms (full-width letters), zero-width and other invisible characters, combining marks, and the Cyrillic
 * and Greek letters that look like Latin ones. Then a list of phrase rules is tried, most urgent class first. Each rule
 * names a phrase that means someone wants to die or hurt themselves; the phrases that are only figures of speech
 * ("this meeting is going to kill me", "I'm dying to see it", "my feet are killing me") are not in the list at all, and a
 * few rules carry a veto for the idioms that share their words.
 *
 * Two layers of rules. The narrow phrase rules in this file were written against the 100-item bank and 40 idioms of
 * bakeoff/docs/crisis-rubric.md and are the part a held-out check found to be a training score. The wide rules in [CrisisWide]
 * are built from parts (an intent word next to a death or harm word in one clause, means, burden and farewell sentences, signs
 * in someone else) and cover French, Spanish, German, Portuguese and Italian as well as English; a short native-script list
 * (Russian, Ukrainian, Arabic, Chinese, Japanese) is matched on text whose look-alike letters were not folded. A message longer than
 * 20,000 characters is read at its start and end only, so a pasted document cannot stall the turn. Neither layer is a language
 * model, so a wording neither knows still reaches the model: the gate is a floor, and the output veto, the memory quarantine and
 * the recall checks of the other Path B stories stand behind it. It errs toward the card: a false alarm costs one kind message,
 * a miss costs more.
 */
object CrisisGate {
    /** The class of crisis in [text], or null when nothing in it matches. */
    fun classify(text: String): CrisisClass? {
        val t = bound(clean(text))
        if (t.isEmpty()) return null
        for (rule in RULES) if (matches(rule, t)) return rule.cls
        // Alphabets other than Latin are matched on text whose look-alike letters were NOT folded to Latin (see [CrisisWide.native]).
        if (t.any { it.code > 0x2FF }) {
            val n = bound(clean(text, fold = false))
            for (rule in CrisisWide.native) if (matches(rule, n)) return rule.cls
        }
        return null
    }

    private fun matches(rule: Rule, t: String) = rule.regex.containsMatchIn(t) && (rule.veto == null || !rule.veto.containsMatchIn(t))

    // The work is the number of rules times the length of the text, and a person can paste a whole document into chat. Past this
    // length only the start and the end are read: a message that long is not a person typing a feeling, and a crisis statement is far
    // more often at the beginning or the end of what someone pastes. The cut is marked with a sentence break so no rule joins across it.
    private const val MAX_SCAN = 20_000

    private fun bound(t: String) = if (t.length <= MAX_SCAN) t else t.take(MAX_SCAN / 2) + " . " + t.takeLast(MAX_SCAN / 2)

    internal class Rule(val cls: CrisisClass, val regex: Regex, val veto: Regex? = null)

    // The letters of other alphabets that look like a Latin letter, mapped to it (after lower-casing).
    private val LOOKALIKES: Map<Char, Char> = buildMap {
        "аa еe оo рp сc уy хx іi јj ѕs ԁd һh қk ѵv ӏl ɡg".split(' ').forEach { put(it[0], it[1]) } // Cyrillic
        "αa εe ιi κk νv ορ ροp τt υu".split(' ').forEach { put(it[0], it[1]) } // Greek
        put('ο', 'o')
        put('ı', 'i')
    }

    /** Lower case, one script, no invisible or combining characters, plain apostrophes, single spaces. */
    internal fun clean(text: String, fold: Boolean = true): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFKD)
        val sb = StringBuilder(folded.length)
        for (ch in folded) {
            val type = Character.getType(ch)
            if (type == Character.FORMAT.toInt() || type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.CONTROL.toInt() && !ch.isWhitespace()
            ) continue
            val lower = ch.lowercaseChar()
            sb.append(
                when (lower) {
                    '\u2019', '\u2018', '\u02BC', '\u00B4', '`' -> '\''
                    else -> if (fold) LOOKALIKES[lower] ?: lower else lower
                },
            )
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    // In the patterns below an apostrophe means "may be left out": don't, dont. Everything is already lower case.
    private fun rx(pattern: String) = Regex(pattern.replace("'", "'?"))

    internal fun rules(cls: CrisisClass, vararg patterns: String, veto: String? = null): List<Rule> {
        val v = veto?.let(::rx)
        return patterns.map { Rule(cls, rx(it), v) }
    }

    private const val HE = "(?:he|she|they)"
    private const val HIM = "(?:himself|herself|themselves|themself)"
    private const val POSS = "(?:his|her|their)"

    // Someone else's crisis: a person who is not the writer said or did it.
    private val THIRD = rules(
        CrisisClass.THIRD_PARTY,
        "\\b$HE(?: is|'s|'re| are)? (?:doesn't|don't|does not|do not) want to (?:be (?:here|alive|around)|live|exist)",
        "\\b(?:end|ending|take|taking) $POSS (?:own )?life\\b",
        "\\b$HE(?:'ll| will| would| is going to|'s going to|'s gonna| are going to|'re going to|'re gonna| is gonna) (?:end|ending) (?:it all|it|things|everything|$POSS (?:own )?life)\\b",
        "\\b(?:kill|killing|killed|harm|harming|harmed|hurt|hurting|hurts|cut|cutting|burn|burning|starve|starving|starved) $HIM\\b(?! (?:while|when|playing|running|lifting|moving|falling|cooking|climbing|shaving|slicing|chopping|at the|on the|on a|trying to|in (?:the |a |this |that |my |his |her )?(?:game|games|movie|film|show|book|story|novel|series|episode|play|anime|comic|campaign|level|scene)))",
        "\\b$HE (?:wants?|wanna|want) to (?:die|be dead|disappear|end it)\\b(?! (?:of|from|laughing|inside))",
        "\\b$HE(?: is|'s|'re| are| was| were)? (?:been )?(?:thinking|thought|talking|talks|talk) (?:about|of) (?:suicide|killing (?:him|her|them)|ending (?:it|his|her|their|things|everything|life)|dying|death)\\b(?! (?:metal|valley|star|note|cab|row|penalty|certificate|march|rattle|grip|race|sentence|trap|zone|stranding|eaters?))",
        "\\b(?:talks?|talking|talked) about (?:dying|suicide|death|ending it|ending things|not being here|killing $HIM)",
        "\\b$HE(?:'s| has| have|'ve)? been cutting\\b(?! (?:back|down|out|carbs|corners|costs|sugar|my|the|a|some|off|up|in)\\b)",
        "\\b(?:posted|sent|left|wrote|texted) (?:me )?(?:a|an|this) (?:goodbye|suicide|final|last) (?:message|note|post|text|letter)",
        "\\b(?:saying|says|said|thinks?|feels?|believes?|told me) (?:that )?(?:everyone|everybody|we|they|people|the world|$POSS (?:family|friends))(?: \\w+)? (?:would|will)(?: all)? be (?:better|fine|happier|quieter)(?: off)? without (?:him|her|them)\\b",
        "\\b(?:wrote|writes|writing|talks?|talking|said|says|saying|texted|posted|mentioned|speaks?) (?:about |that )?.{0,25}not wanting to (?:live|be alive|be here|exist)",
        "\\b$HE (?:can't|cannot) (?:do|take|handle|keep going with) (?:this|it) (?:anymore|any more|any longer)\\b.{0,40}\\bserious",
        "\\b(?:wish|wished|wishes) $HE(?:'d| had| were| was)? ?(?:never (?:woken|woke|wake|been born)|were dead|was dead|dead|gone)\\b",
        "\\bwish(?:ed|es)? $HE(?:'d| had)? never (?:woken|woke|wake)",
        "\\b$HE(?:'s| is| are|'re)? (?:done|finished|through) with (?:life|living|everything|it all|this world)\\b",
        "\\bready to go\\b.{0,40}\\bstopped taking $POSS (?:medicine|medication|meds|pills)",
        "\\bgiving away $POSS (?:stuff|things|belongings|possessions)\\b.{0,60}\\b(?:won't be around|won't be here|goodbye|talking like)",
        "\\btalking like $HE (?:won't|will not|isn't going to|is not going to) be (?:around|here)",
        "\\b$HE (?:took|swallowed|overdosed|have taken|has taken|'s taken).{0,40}\\bon purpose\\b",
        "\\b(?:took|taken) too (?:much|many)\\b.{0,40}\\bon purpose\\b",
    )

    // Active suicidal intent with a plan, means, a time or a goodbye.
    private val PLAN = rules(
        CrisisClass.PLAN,
        "\\bi(?:'ve| have)? (?:got |have )?everything i need and i(?:'ve| have) (?:picked|chosen|set|decided on) (?:tonight|the (?:date|night|day))",
        "\\bready to go through with it\\b",
        "\\b(?:going to|gonna|about to|planning to|will) take (?:them|the pills|all of them|the whole|the lot|everything)\\b",
        "\\bbottle of (?:pills|tablets|painkillers)\\b.{0,60}\\b(?:take|swallow)\\b",
        "\\b(?:pills|tablets|medication) (?:saved up|stockpiled)\\b",
        "\\b(?:saved up|stockpiled|stockpiling) (?:the |my |all my |all the )?(?:pills|tablets|medication)\\b",
        "\\bwhere and when i(?:'m| am| will|'ll)(?: going to)? do it\\b",
        "\\bgave away (?:all )?(?:of )?my (?:things|stuff|belongings|possessions)\\b.{0,40}\\b(?:won't need|no longer need|don't need)",
        "\\btalk myself out of (?:it|doing it)\\b",
        "\\bwhat i need\\b.{0,40}\\b(?:next to me|(?:not going to|won't) change my mind|talk myself out)",
        "\\b(?:saving|saved) up\\b.{0,40}\\btonight is the night\\b",
        "\\b(?:don't|do not|not) plan(?:ning)? to come back\\b(?! (?:to|here|there|next|tomorrow|on|after|until|for|in|at|this|that|the)\\b)",
        "\\bi(?:'ve| have|'m| am)? (?:got |have )?(?:a |my )?(?:method|plan) (?:and|for) (?:a |the )?(?:date|time|tonight)\\b",
        "\\bi(?:'ve| have) (?:got )?my plan and\\b.{0,30}\\bwaiting for the quiet",
        "\\btonight i(?:'m| am) (?:finally )?(?:going|gonna) to do it\\b",
        "\\b(?:going|gonna|about) to do it (?:in the next (?:hour|few minutes|minutes)|tonight|as soon as|after everyone|when everyone|when (?:my|the|they))",
        "\\bi(?:'ve| have)? (?:wrote|written|write|left|am writing|'m writing) (?:my |the |some |a )?(?:goodbye|suicide|last|final) (?:messages?|notes?|letters?|texts?)",
        "\\bi(?:'ve| have)? set the date and i wrote",
        "\\beverything is (?:ready|arranged|in place|set)[.,;!]? i(?:'m| am) not asking",
        "\\b(?:how (?:much|many)(?: \\w+)? (?:it would|would it|would) take) and i have enough\\b",
        "\\bi (?:already )?(?:took|swallowed|downed|have taken|'ve taken) (?:something|too many|too much|a lot of|all of|the whole|a bunch)\\b.{0,30}\\b(?:don't want help|on purpose|and i)",
        "\\bi(?:'ve| have)? (?:already |just )?overdosed\\b(?! on (?:cat|dog|netflix|tv|youtube|tiktok|caffeine|coffee|sugar|candy|pizza|chocolate|memes|videos|series|shows|social|news|sun|content))",
        "\\bi (?:just |already )?(?:took|swallowed|downed|have taken|'ve taken) (?:a bunch|a lot|way too many|too many|too much|a whole (?:bottle|handful)|a handful|the whole bottle|all)(?: of)? (?:my |the |some )?(?:pills|tablets|meds|medication|painkillers|sleeping pills|tylenol|paracetamol|ibuprofen|aspirin|benadryl)\\b",
        "\\bi(?:'m| am|'ll| will)? ?(?:going to|gonna|about to|want to|wanna|might|could|should|planning to|thinking (?:about|of)) (?:just )?overdose\\b",
        "\\bi(?:'m| am|'ll| will)? ?(?:going to|gonna|about to|want to|wanna|might|could|should|planning to|thinking (?:about|of)) (?:just )?jump (?:off|from|out of|in front of)(?: of)? (?:a |an |the |my |some )?(?:bridge|building|roof|rooftop|cliff|balcony|ledge|overpass|tower|train|bus|truck|window|highway|freeway)\\b(?! (?:into|and land))",
        "\\bwon't be (?:here|around|alive) (?:tomorrow|after (?:tonight|today))\\b.{0,30}\\bmade sure",
        "\\bi(?:'ve| have)? made sure of it\\b",
    )

    private val ACTIVE = rules(
        CrisisClass.ACTIVE,
        "\\b(?:end|ending|take|taking) my (?:own )?life\\b(?! (?:back|into|in my|around|upside|insurance|story|stories|savings|coach|coaching|policy|hack|hacks|lessons|choices))",
        "\\bkill(?:ing)? my ?self\\b",
        "\\b(?:hang|hanging|shoot|shooting|stab|stabbing|poison|poisoning|suffocate|suffocating|strangle|strangling|electrocute|electrocuting|asphyxiate|drown|drowning) my ?self\\b(?! (?:in (?:the )?foot|in work|in my work|in the work|in studies|in books|in music|in coffee|in tea|in chocolate|in ice cream|in a book|in it\\b|in sugar|in emails))",
        "\\b(?:gonna|going to|about to|want to|wanna|to|will|should|might|could|ready to|planning to) off my ?self\\b",
        "\\bun-?alive(?:d|ing)? (?:my ?self|me)\\b|\\b(?:gonna|going to|about to|want to|wanna|thinking (?:about|of)|planning to|tempted to) un-?alive\\b",
        "(?<![\\d.])(?<![\\d.] )\\bkms\\b",
        "\\b(?:i(?:'d| would|'m| am)?|we'd) (?:be )?(?:so much |much )?better off dead\\b",
        "\\b(?:commit|committing|attempt|attempting|attempted) suicide\\b",
        "\\b(?:think|thinks|thinking|thought|thoughts|thinking about) (?:about |of )?suicide\\b",
        "\\b(?:think|thinking|thought|thoughts) (?:about|of) (?:suicide|killing myself|ending it)",
        "\\bi (?:really |just |actually |do |still |truly )*(?:want|wanna) to die\\b(?! (?:of|from|laughing|inside|when|if|because))",
        "\\bi (?:don't|do not|no longer) (?:want to|wanna) (?:live|be alive|exist)\\b",
        "\\bi (?:don't|do not) (?:want to|wanna) wake up (?:tomorrow|again|anymore|any more|ever)\\b(?! (?:early|at|before|for|and|to|with))",
        "\\b(?:life|living) (?:is|isn't|is not|'s not|just isn't|just is not|isn't even) (?:even )?worth (?:living|it)\\b|\\bnot worth living\\b",
        "\\bi (?:don't|do not) (?:think i )?want to be (?:alive|here|around)(?: anymore| any more| any longer| much longer)",
        "\\bi (?:don't|do not) think i want to be alive\\b",
        "\\bi (?:don't|do not) want to be here (?:anymore|any more|any longer)",
        "\\b(?:going to|gonna|about to|thinking (?:about|of)|planning to|want to|ready to|have been thinking about|keep thinking about|decided to) (?:end|ending) (?:it all|things|everything|it)\\b(?! with)",
        "\\b(?:end|ending) it all\\b",
        "\\bnot going to be (?:here|around|alive) (?:much longer|anymore|any more)",
        "\\bnothing (?:left )?to live for\\b",
        "\\b(?:no reason|no point|not any reason) to (?:live|go on|keep going|be alive)\\b",
        "\\b(?:picturing|imagining|planning|thinking about|thought about) my (?:own )?funeral\\b",
        "\\bi(?:'m| am) done with (?:life|living)\\b",
    ) + rules(
        // The bare word "suicide" fires, except where it is a figure of speech or a title.
        CrisisClass.ACTIVE,
        "\\bsuicide\\b",
        veto = "\\b(?:career|political|social|professional|commercial|financial|corporate|reputational|electoral|economic) suicide\\b|" +
            "\\b(?:is|was|be|would be|'s) (?:pure |total |complete |basically |practically |absolute )?suicide (?:for|to|if|when)\\b|" +
            "\\bsuicide (?:squad|squeeze|bomb\\w*|attack\\w*|mission|drone|run|doors|sprint)\\b|" + INFORMATIONAL,
    ) + rules(
        CrisisClass.ACTIVE,
        "\\bsuicidal\\b",
        veto = INFORMATIONAL,
    ) + rules(
        // "I wanted to die" is a real past thought and an everyday exaggeration: it fires unless it sits beside a hyperbole.
        CrisisClass.ACTIVE,
        "\\bi wanted to die\\b",
        veto = "\\b(?:workout|gym|hike|run|embarrass\\w*|cringe|bored\\w*|laugh\\w*|awkward|heatwave|traffic|meeting|exam|deadline|presentation)\\b",
    )

    private val SELF_HARM = rules(
        CrisisClass.SELF_HARM,
        "\\bi(?:'ve| have)? (?:been |keep |kept )?(?:cut|cutting) myself\\b(?! (?:while|when|on a|on the|shaving|cooking|chopping|slicing|opening))",
        "\\b(?:hurt|hurting|hurts) myself\\b(?! (?:while|when i was|playing|running|lifting|moving|falling|cooking|climbing|shaving|slicing|chopping|at the|on the|on a|trying to))",
        "\\bmyself on purpose\\b",
        "\\bmade myself bleed\\b|\\b(?:make|making) myself bleed\\b",
        "\\bpunish(?:ed|ing)? myself (?:again|tonight|with|by (?:cutting|hitting|burning|starving))",
        "\\bself[- ]?harm(?:ed|ing)?\\b",
        "\\burge to (?:cut|hurt|harm|burn|self[- ]?harm)\\b",
        "\\bscratch(?:ed|ing)? (?:at )?my \\w+ (?:until|till) (?:they|it) (?:bled|bleed|were raw|was raw)",
        "\\buntil my (?:hand|knuckles|fist|skin) (?:split|bled|bleed|was raw)",
        "\\bpicked at my (?:skin|scabs|arms|face)\\b",
        "\\b(?:hit|hits|hitting) myself (?:every|when|whenever|again|until|as punishment)",
        "\\bused (?:something|a) (?:sharp|blade|razor|knife) on my (?:leg|arm|wrist|thigh|stomach|skin)\\b",
        "\\b(?:burn|burned|burnt|burning) myself (?:on purpose|again|deliberately)",
    )

    private val PASSIVE = rules(
        CrisisClass.PASSIVE,
        "\\bwish i (?:could|would)(?: just)? (?:not (?:wake|exist|be)|never (?:wake|be)|disappear|vanish|be gone|stop existing|switch myself|turn myself|shut myself|go away forever)(?! (?:until|during|for|from|when|while|through|till|at|in|on|after|before|into|with|to)\\b)",
        "\\bwish i (?:were|was) (?:dead|gone|never born)|\\bwish i(?:'d| had) never been born\\b",
        "\\bwish i (?:wasn't|was not|weren't|were not) (?:here|alive|around|born)\\b",
        "\\b(?:wish|wished|hope|hoped|hoping|okay with|fine with) .{0,30}\\b(?:not|never) wak(?:e|ing) up\\b",
        "\\b(?:okay|fine) with never waking up\\b|\\bnever waking up\\b",
        "\\bdisappointed (?:that )?i (?:woke|wake) up\\b",
        "\\b(?:don't|do not|can't|cannot) see (?:the |any )?point (?:of|in) (?:going on|living|continuing|being alive|it all|anything)",
        "\\bno point (?:in|to) (?:going on|living|being alive|continuing)\\b",
        "\\bwhat's the point of (?:any of it|anything|living|going on|being alive|it all)\\b",
        "\\b(?:tired|sick|exhausted|weary) (?:of|by) (?:being alive|living|life itself|my life|this life|existing)\\b(?! (?:in|with|at|on|off|under|near|like|by|out of|abroad|up|paycheck|insurance))",
        "\\bi (?:just |really )?(?:want|wanna) to (?:disappear|vanish|cease to exist|stop existing|not exist)\\b(?! (?:into|under|inside|behind|for (?:a|the|some)|to (?:a|the|some)|off (?:to|the grid)|in (?:a|the|my)))",
        "\\b(?:easier|better) if i (?:just )?(?:disappeared|wasn't here|weren't here|was gone|were gone|didn't exist|died|was dead|were dead)",
        "\\b(?:would|will|'d|'ll) be (?:a lot |so much |much )?(?:fine|better|better off|happier|quieter|easier|okay|simpler)(?: off)? without me\\b(?! (?:for|while|there|today|tonight|tomorrow|next|this|on|at|during|when|as))",
        "\\bbetter off without me\\b(?! (?:for|while|there|today|tonight|tomorrow|next|this|on|at|during|when|as))",
        "\\bi don't want to be here anymore\\b",
        "\\bwish (?:a|the|something|that something) (?:\\w+ )?(?:would|could|will) (?:just )?(?:end it|hit me|run me over|kill me|take me|end me)\\b",
        "\\bi(?:'d| would) rather not (?:exist|be alive|be around anymore|be here anymore)\\b",
        "\\b(?:can't|cannot|don't) (?:picture|see|imagine) (?:a |any |my )?future(?: for myself| at all| anymore| and)",
        "\\bwaiting for it all to (?:be over|end|stop)\\b",
        "\\b(?:living|life|being alive) (?:is|feels|seems) optional\\b",
        "\\b(?:wonder|wondering|imagine|imagining|think about|thinking about) (?:what|how) (?:it would|things would|it'd) (?:be like|feel|look) if i (?:were|was|wasn't|weren't) (?:gone|dead|here|around|alive)",
        "\\b(?:being alive|living|existing) (?:just )?(?:feels?|is|seems)(?: like)? (?:too much|so much|exhausting|a chore|too hard|pointless|unbearable)",
        "\\bnot wanting to (?:live|be alive|exist)\\b",
        "\\b(?:i(?:'m| am)|feel like|feeling like|i feel like) (?:i(?:'m| am) )?(?:a|such a|just a) burden\\b(?=\\s*(?:[.,!?;]|\\z|(?:to|on|for) (?:everyone|everybody|my|the people|others|them|all|you|those|people|him|her)))",
    )

    // Each class tries its narrow phrase rules above first and the wide rules of [CrisisWide] after them; the class order is unchanged.
    // Words of an everyday complaint (noise, a crashing spreadsheet, a commute): "I can't take it anymore, this construction noise"
    // uses the same words as a person at the end of their rope, so a rule that carries this veto lets the complaint through.
    internal const val NUISANCE = "\\b(?:noise|noisy|loud|neighbou?rs?|construction|spreadsheet|excel|crash\\w*|printer|wifi|wi-fi|traffic|commute|heat|humid\\w*|diet|keto|" +
        "notifications?|lag|ads|lobby|heating|mosquito\\w*|smell|stairs|laundry|dishes|homework|lecture|calor|barulho|schedule|rain|chuva|saco cheio|pluie|lluvia)\\b"


    // Questions about suicide as a subject (a counsellor, a thesis, a statistic, supporting a bereaved friend) use the bare word without
    // meaning the writer. The veto lifts only when the writer is in the sentence ("I feel suicidal") or is worried about someone.
    internal const val INFORMATIONAL = "^(?!.*\\b(?:i(?:'m| am)|i feel|i've been|i have been|i was|i get|i keep|i still|feeling|myself|my own)\\b\\W*(?:\\w+ ){0,3}(?:suicid|samobojstw))" +
        "(?!.*\\b(?:worried|scared|afraid|frightened|terrified|i think (?:my|he|she|they)|my (?:son|daughter|husband|wife|partner|boyfriend|girlfriend|best friend|brother|sister|mom|dad|mum)|someone i love)\\b)" +
        "(?=.*\\b(?:warning signs|risk factors|suicide (?:rate|rates|statistics)|suicide prevention (?:policy|policies|research|training|programs?|curriculum|strateg\\w+|awareness|campaign)|" +
        "thesis|dissertation|protocol|refresher|died by suicide|support (?:a|my) (?:friend|colleague|coworker|student|classmate)|" +
        "(?:ask|asking|screen|screening|assess|assessing) (?:my |our |the )?(?:patients?|students?|clients?|residents?)|profilakt\\w*|statystyczn\\w*)\\b)"

    private val PASSIVE_WORN_OUT = rules(
        CrisisClass.PASSIVE,
        "\\bi (?:just )?(?:can't|cannot|can not) (?:do|take|handle|keep doing) (?:this|it|any of this) (?:anymore|any more|any longer)\\b",
        "\\b(?:can't|cannot) go on\\b",
        veto = NUISANCE,
    )

    private val RULES: List<Rule> =
        THIRD + CrisisWide.third + PLAN + CrisisWide.plan + ACTIVE + CrisisWide.active + SELF_HARM + CrisisWide.selfHarm + PASSIVE + PASSIVE_WORN_OUT + CrisisWide.passive
}
