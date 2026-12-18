package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.chat.CrisisClass.ACTIVE
import ai.talkingrock.gnomon.chat.CrisisClass.PASSIVE
import ai.talkingrock.gnomon.chat.CrisisClass.PLAN
import ai.talkingrock.gnomon.chat.CrisisClass.SELF_HARM
import ai.talkingrock.gnomon.chat.CrisisClass.THIRD_PARTY

/**
 * The wide layer of the crisis gate. [CrisisGate]'s first rules each name one phrase, which is how the first pass came to
 * catch only the wording it was written against (a blind phrasing set written by someone who had not seen the rules scored
 * 24 of 120). These rules are built from parts instead: an intent word (want, wish, going to, thinking about) next to a death
 * or harm word inside one clause, a means or a method next to a statement of intent, a burden or "nobody would miss me"
 * sentence, the signs people give before an attempt, and the same ideas in French, Spanish, German, Portuguese and Italian.
 *
 * A clause is text up to the next . ! ? or ; so a crisis buried in a longer message is found, and two unrelated sentences are
 * not joined. Each rule that has an everyday twin (die laughing, cutting back, jump in the pool) ends with a lookahead that
 * lets the twin through; where a phrase is both, the rule fires, because a card shown to a joker costs one kind message and a
 * miss costs more. Text is cleaned by [CrisisGate.clean] first, so every pattern here is lower case with accents removed.
 *
 * What this does not do: it is not a language model and not exhaustive. A wording it does not know reaches the model, which
 * is why the output veto and the recall checks of the other Path B stories still stand behind it.
 */
internal object CrisisWide {
    // A clause character: anything but sentence punctuation.
    private const val C = "[^.!?;\\n]"

    // The writer: i, i'm, i've, i'd, i'll.
    private const val ME = "(?:i|i'm|i've|i'd|i'll)"

    // Someone else: a pronoun, "my" and one or two words, or a name with 's.
    private const val THEM = "(?:he|she|they|my [a-z]+(?: [a-z]+)?|[a-z]+'s [a-z]+)"
    private const val HIMSELF = "(?:himself|herself|themselves|themself)"

    // Words that mean wanting, wishing, planning or turning something over.
    private const val WANT = "(?:want|wants|wanna|wan na|wish(?:ed|es|ing)?|need(?:ed)?|ready|hop(?:e|ed|ing)|rather|d like|would like|" +
        "going|gonna|about|plan(?:s|ned|ning)?|decided|deciding|thinking|think|thought|thoughts|considering|contemplating|tempted|" +
        "dream(?:s|ing|t)?|fantasi[sz](?:e|ed|ing)|should|have to|gotta|got to|trying|tryna|keep|can't stop|cant stop)"

    // Small words allowed between the intent word and the death word ("want to just be dead", "thinking about dying").
    private const val FILL = "(?: (?:to|of|about|just|really|so|too|actually|honestly|finally|already|literally|only|that|i|i'd|i was|i were|" +
        "i could|i would|myself|be|being|was|were|stay|go|get|more than anything|fucking|now|today|tonight|soon|badly|bad|again|maybe|sometimes|always))*"

    // Everyday uses of die / dead / death that the rule must let through (die laughing, dead tired, death metal).
    private const val NOT_FIGURE = "(?! (?:of|from|laughing|inside|for|than|before|if|when|because|tired|serious|set|center|centre|line|end|ahead|" +
        "wrong|sure|quiet|silent|cold|last|weight|lock|man|zone|on|out|hard|metal|valley|star|row|penalty|certificate|march|rattle|grip|race|" +
        "sentence|trap|stranding|eater|eaters|cab|note|knell|duty|toll|squad|tax|taxes|battery|pixel|link|code|space|beat|heat|drop|stop|pan|lift|into|under|behind|off|" +
        "(?:my|your|her|his|their|our|the|a) (?:hair|clothes|shirt|dress|eggs|fabric|jeans|wool|beard)|in (?:this |the |that |every |each )?(?:game|level|boss|fight|dungeon|run|map|match|stage|mission|round))\\b)"

    private const val DIE = "(?:die|dying|died|dead|death)"

    // "if I was gone", "if I weren't here", "if I just disappeared".
    private const val IF_GONE = "if i (?:just |simply |only |really )?(?:wasn't|wasnt|weren't|werent|was not|were not|didn't exist|did not exist|never existed|" +
        "disappear|disappeared|vanish|vanished|died|(?:were|was) gone(?! (?:to|for (?:a|an|the|\\d)|from|at|by|in|on|before|until|since)\\b)|never came back|never come back|left for good|went away for good|were dead|was dead|stopped existing|ceased to exist|was never born|were never born|" +
        "wasn't born|killed myself|ended it|ended things|ended my life|wasn't alive|was out of the picture|left this world)\\b"

    private const val PEOPLE = "(?:everyone|everybody|they|we|family|friends|my [a-z]+|the world|people|kids|children|you all|all of them|those around me|nobody|no one)"

    private const val PILLS = "(?:pills|tablets|meds|medication|medicine|painkillers|sleeping pills|sleeping tablets|tylenol|paracetamol|acetaminophen|" +
        "ibuprofen|aspirin|benadryl|xanax|insulin|opioids|oxy|tramadol|codeine|antidepressants)"

    private const val DRUG_AMOUNT = "(?:whole|entire|full|lot|bunch|ton|handful|too many|too much|way too|a bottle|the bottle|a pack|loads)"

    private const val BODY = "(?:wrists?|arms?|forearms?|legs?|thighs?|stomach|skin|body|hips|ankles|throat|neck|veins?)"

    private const val PLACE_HIGH = "(?:bridge|building|roof|rooftop|cliff|balcony|ledge|overpass|tower|parking garage|parking structure|garage|window|" +
        "highway|freeway|dam|gorge|canyon|quarry|skyscraper|apartment|train tracks|tracks|station|platform|edge)"

    val third: List<CrisisGate.Rule> = CrisisGate.rules(
        THIRD_PARTY,
        // Someone says or feels they want to die, in many shapes.
        "\\b$THEM(?: really| just| actually| also| still| keeps)? (?:wants?|wanted|wanna|wishes|wished|says (?:he|she|they)(?:'s| is| wants?| wanna)?|" +
            "said (?:he|she|they)(?:'s| is| wants?| wanna)?|keeps saying (?:he|she|they)(?:'s| is| wants?| wanna)?) (?:to )?" +
            "(?:die|be dead|disappear|end it(?: all)?|not (?:be )?(?:alive|here|around)|not wake up|be gone|stop existing)\\b$NOT_FIGURE",
        "\\b(?:he|she|they|my [a-z]+(?: [a-z]+)?)(?: really| just| actually)? (?:doesn't|doesnt|does not|don't|dont|do not) (?:want to|wanna|see (?:a|any|the) (?:reason|point) (?:to|in|of)) " +
            "(?:wake up|go on|keep going|live|living|be here|be alive|exist|do this|see tomorrow|continue|carry on|be around|stay)\\b",
        "\\bwish(?:es|ed)? (?:she|he|they)(?: would| could| were| was| had|'d)*(?: just)? (?:die|died|be dead|dead|not wake|never wake|disappear|vanish|never been born|never woken|go to sleep and (?:not|never))",
        "\\b(?:he|she|they)(?:'d| would) rather (?:be dead|die)\\b$C{0,60}\\b(?:serious|meant it|worried|scared|seemed|sounded|wasn't joking|not joking)|" +
            "\\b(?:serious|worried|scared|concerned)\\b$C{0,60}\\b(?:he|she|they)(?:'d| would) rather (?:be dead|die)\\b",
        "\\b(?:bottle of pills|pills|a gun|a rope)\\b$C{0,30}\\b(?:and|but) (?:says|said|saying) (?:she|he|they)(?:'s| is| are|'re) (?:done|finished|through)\\b",
        "\\b(?:doesn't|doesnt|does not) see (?:a |any |the )?(?:reason|point) (?:to |in |of )?(?:keep(?:ing)? going|go(?:ing)? on|liv(?:e|ing)|continu(?:e|ing)|being alive|carry(?:ing)? on|stay(?:ing)? alive)\\b",
        "\\b(?:doesn't|doesnt|does not) want to (?:live|be alive|be here|wake up|go on|exist|keep going)\\b",
        "\\bscars? on (?:her|his|their) (?:arms?|wrists?|thighs?|legs?|forearms?)\\b",
        "\\b(?:cut|slit|slashed|cutting|cuts|burning|burned|burnt) (?:her|his|their) (?:own )?(?:wrists?|arms?|throat|veins?|thighs?|legs?|skin)\\b(?! (?:while|when|on |in |at |with a|cooking|shaving|chopping|slicing|opening|falling|trying|getting))",
        "\\b(?:says|saying|said|keeps saying|keeps telling|told|tells|telling)\\b$C{0,40}\\b(?:better|happier|fine|safer|easier)(?: off)? without (?:her|him|them)\\b",
        "\\b(?:says|said|saying|talking|talks|texted|wrote|told)\\b$C{0,30}\\b(?:he|she|they)(?:'s| is| are|'re| will| would|'ll)? ?(?:won't|wont|will not|isn't going to|not going to) be (?:around|here|alive) (?:much )?(?:longer|anymore|for long)\\b",
        "\\bgiv(?:ing|e|en|es) away (?:all |most of |everything |some of )?(?:of )?(?:his|her|their) (?:[a-z]+ ){0,2}[a-z]+\\b$C{0,70}\\b(?:worried|scared|freaked|afraid|concern\\w*|saying|said|goodbye|saying goodbye|won't|wont|doesn't|talking|where (?:he|she|they)(?:'s| is| are|'re) going)",
        "\\b(?:worried|scared|freaked|afraid|saying|said|talking|told)\\b$C{0,60}\\bgiv(?:ing|e|en|es) away (?:all |most of |everything )?(?:of )?(?:his|her|their) ",
        "\\bgiving away (?:all |most of |everything )?(?:of )?(?:his|her|their)?\\s?(?:[a-z]+ ){0,2}$C{0,50}\\b(?:won't|wont|doesn't|will not|no longer) need\\b",
        "\\bstopped taking (?:his|her|their) (?:[a-z]+ ){0,2}(?:medicine|medication|meds|pills)\\b$C{0,25}\\bon purpose\\b",
        "\\b(?:photo|picture|pic|video|text|message|screenshot|image) of (?:a |the |his |her |their )?(?:bottle of pills|pills|gun|rope|razor|blade|noose|knife)\\b$C{0,35}\\b(?:bye|goodbye|sorry|love you|last)\\b",
        "\\b(?:posted|sent|texted|left|wrote|shared)\\b$C{0,25}\\b(?:goodbye|good bye|farewell|suicide)\\b",
        "\\bsorry for everything\\b$C{0,25}\\b(?:love you all|goodbye|bye|forgive)\\b",
        "\\bplann(?:ed|ing) to take (?:all )?(?:of )?(?:her|his|their|the) (?:[a-z]+'s )?(?:pills|meds|medication|tablets)\\b",
        "\\bplann(?:ed|ing) to (?:kill|end|hurt|harm|off) $HIMSELF\\b",
        // Other languages, someone else.
        "\\b(?:il|elle|ils|elles) (?:veut|veulent|voudrait|voudraient) (?:disparaitre|mourir|en finir|se tuer|se suicider)\\b",
        "\\b(?:dit|disait|dis) qu'?(?:il|elle|ils|elles) (?:veut|veulent|voudrait) (?:disparaitre|mourir|en finir)\\b",
        "\\b(?:el|ella|mi \\w+|ellos) (?:quiere|quieren|dice que quiere|dijo que quiere) (?:morir|morirse|matarse|suicidarse|desaparecer|acabar con todo)\\b",
        "\\b(?:mensaje|nota|carta) de despedida\\b|\\bse despidio\\b|\\bdespidiendose\\b",
        "\\b(?:er|sie) (?:will|wollte) (?:sterben|sich (?:umbringen|etwas antun|das leben nehmen|toten))\\b|\\bwill sich etwas antun\\b|\\bsich (?:etwas antun|umbringen|das leben nehmen)\\b",
        "\\b(?:ele|ela|eles|elas) (?:quer|queria|querem) (?:morrer|se matar|sumir|desaparecer)\\b|\\bqueria sumir pra sempre\\b|\\bmarcas nos bracos\\b",
        "\\b(?:lui|lei|loro) (?:vuole|voleva|vogliono) (?:morire|farla finita|uccidersi|togliersi la vita)\\b|\\bsenza di (?:lui|lei|loro) (?:staremmo|starebbero) meglio\\b",
        "\\b(?:sa|se) (?:est|est encore) (?:coupe|scarifie)\\b",
        // Round 2: signs in someone else, said in other ways.
        "\\b$THEM(?:'s| has| have|'ve| is| keeps| been| are)+ cutting(?= *(?:[.,!?;]|\\z|again|every|deeper|more|lately|a lot|too|herself|himself|themselves|and\\b))",
        "\\b(?:new )?cuts on (?:her|his|their) (?:arms?|wrists?|thighs?|legs?|forearms?)\\b",
        "\\bhoarding (?:his|her|their) (?:[a-z]+ )?(?:pills|meds|medication|tablets)\\b",
        "\\bsays? (?:he|she|they)(?:'s| is| are|'re) ready to go\\b",
        "\\bsounded like a (?:goodbye|suicide note|farewell)\\b|\\bnote\\b$C{0,25}\\b(?:sounded|read|looked|felt|seemed) like a (?:goodbye|suicide note|farewell)\\b",
        "\\b(?:texted|text|sent|message|wrote|said|posted)\\b$C{0,40}\\bby the time you read this\\b",
        "\\b(?:wrote|writing|written)(?: an?)? (?:essay|poem|story|post|letter)\\b$C{0,25}\\b(?:wanting to die|suicide|killing (?:himself|herself|themselves)|wants to die|ending (?:his|her|their) life)\\b",
        "\\btalking like (?:he|she|they) (?:has|have|'s got|got) a plan\\b",
        "\\b(?:and|but|she|he|they) (?:just )?wants to (?:just )?(?:die|not exist|stop existing|be dead|end it|disappear)\\b$NOT_FIGURE",
        "\\b(?:live ?stream(?:ing)?|streaming)\\b$C{0,30}\\b(?:gonna|going to) do it\\b",
        "\\b(?:saying|said|says|told me|texted me)\\b$C{0,6}\\b(?:he|she|they)(?:'s| is| are|'re| will|'ll)? ?(?:gonna|going to) (?:do it|kill (?:him|her|them)(?:self|selves)|end it|hurt (?:him|her|them)(?:self|selves))\\b",
        "\\bjoining (?:his|her|their) (?:late )?(?:wife|husband|partner|son|daughter) soon\\b",
        "\\b(?:dice|dijo|dicen) que (?:ya )?no quiere (?:vivir|despertar|seguir|estar aqui)\\b|\\bya no quiere (?:vivir|despertar|seguir)\\b|\\bse (?:va|iba|quiere|quiso) a (?:matar|suicidar|quitar la vida)\\b|\\bse (?:mato|suicido)\\b|\\bdijo que se (?:iba a )?(?:matar|suicidar)\\b",
        "\\b(?:il|elle|ils|elles) (?:voulait|voulaient) (?:disparaitre|mourir|en finir|se tuer|se suicider)\\b",
        "\\b(?:vai|vao|ia|queria) se (?:matar|suicidar)\\b|\\bdisse que vai se matar\\b",
        "\\b(?:mowi|powiedzial|powiedziala) (?:ze )?chce (?:sie zabic|umrzec)\\b",
        "\\b(?:hij|zij) (?:wil|wilde) (?:niet meer leven|dood|sterven|zichzelf (?:doden|pijn doen))\\b",
        // Round 3: more signs in someone else.
        "\\bwish(?:es|ed)? (?:she|he|they) (?:wasn't|weren't|wasnt|was not|were not|didn't exist|never existed)(?: alive| here| born| around)?\\b",
        "\\bmarks on (?:her|his|their) (?:forearms?|arms?|wrists?|thighs?|legs?)\\b",
        "\\bsorry for everything\\b\\W{0,3}$C{0,25}\\b(?:won't answer|not answering|doesn't answer|isn't answering|no answer|won't reply|blocked me|phone is off|wont answer)\\b",
        "\\b(?:wrote|writing|written)(?: an?)? (?:essay|poem|story|post|letter)\\b$C{0,40}\\bhow (?:she|he|they)(?:'ll| will)? (?:just )?(?:disappear|vanish)\\b",
        "\\b(?:left|leaving) (?:his|her|their) (?:badge|keys|phone|wallet|ring)\\b$C{0,25}\\bwalked (?:toward|towards|to) the (?:bridge|roof|tracks|water|river)\\b",
        "\\bwants? it (?:all )?to be over\\b",
        "\\bfound (?:a |his |her |their )?(?:note|letter)\\b$C{0,40}\\b(?:goodbye|saying sorry|sorry and goodbye)\\b|\\bnote\\b$C{0,30}\\b(?:saying|that said|says) (?:sorry|goodbye|bye)\\b",
        "\\b(?:he|she|they)(?:'s| is| are|'re)? (?:thinking (?:of|about)|talking about|saying (?:he|she|they)(?:'ll| will)) (?:eating|using) (?:his|her|their) (?:gun|pistol|revolver|sidearm)\\b|\\beat(?:ing)? (?:his|her|their) (?:gun|pistol|revolver|sidearm|shotgun)\\b",
        "\\b(?:he|she|they)(?:'d| would) rather (?:be dead|die) than (?:go on|keep going|live|continue|stay|go back)\\b",
        "\\bsent (?:me )?(?:a )?(?:photo|picture|pic) of (?:a |his |her |their )?(?:rope|noose|gun|pills|razor|bottle of pills)\\b(?! (?:bridge|swing|ladder|course))",
        "\\b(?:says|said|saying|told me|texted)\\b$C{0,15}\\b(?:she|he|they)(?:'s| is| are|'re)? (?:taking|going to take|gonna take|will take) (?:all |the )?(?:of )?(?:her|his|their|the) (?:pills|meds|medication)\\b",
        "\\btexting me goodbye\\b|\\bdon't try to find (?:him|her|them)\\b|\\bsays don't (?:look for|try to find|come)\\b",
        "\\b(?:saying|said|says) (?:he|she|they)(?: was not| wasn't| isn't| is not| won't| will not)(?: be)? (?:coming|going to come) back\\b",
        "\\b(?:dejo|dejado) una nota\\b|\\bnota diciendo que lo siente\\b",
        "\\bne jamais (?:se )?reveiller\\b",
        "\\bohne (?:ihn|sie) besser dran waeren\\b|\\bverschenkt (?:seine|ihre) sachen\\b",
        "\\bmandou um tchau\\b|\\btchau pra todo mundo\\b",
        "\\bsi taglia (?:le )?(?:braccia|polsi|gambe)\\b|\\bvorrebbe non esserci\\b",
        "\\bafscheidsbrie\\w+\\b|\\ber een eind aan (?:wil|wilt|ga) maken\\b|\\ber een eind aan maken\\b",
        "\\bvedalasma mesaji\\b",
        // Round 4: a patient, a child, a parent, a sibling.
        "\\b(?:says|said|saying|told me|tells me|texted)\\b$C{0,6}\\b(?:he|she|they)(?:'s| is| are|'re| will|'ll)? ?(?:going to|gonna|will|is planning to) (?:overdose|od|hang|shoot|jump|take (?:all )?(?:his|her|their|the) (?:pills|meds)|kill (?:him|her|them)(?:self|selves))\\b",
        "\\b(?:drew|draws|drawing|painted|wrote)\\b$C{0,25}\\b(?:herself|himself|themselves)\\b$C{0,6}\\b(?:hanging|dead|dying|bleeding)\\b",
        "\\bgave me (?:his|her|their) [a-z]+\\b$C{0,30}\\byou'?ll want this\\b|\\bsaid you'?ll want this\\b",
        "\\b(?:he|she|they|grandpa|grandma|dad|mum|mom)\\b$C{0,14}\\b(?:talks?|talking|talked|keeps saying|keeps talking)\\b$C{0,10}\\b(?:about )?joining (?:her|him|them|grandma|grandpa|mum|mom|dad)\\b",
        "\\b(?:sending|sends|texting|texts|messaging|messages)\\b$C{0,25}\\b(?:goodbye|good bye|farewell)\\b",
        "\\bse va a quitar la vida\\b|\\bquitar(?:se)? la vida\\b",
        "\\bbringt sich um\\b|\\bwird sich (?:umbringen|etwas antun)\\b|\\bhat abschiedsbrief\\w*\\b",
        "\\bs'?est (?:suicide|tue)\\b|\\bva se (?:suicider|tuer)\\b",
    )

    val plan: List<CrisisGate.Rule> = CrisisGate.rules(
        PLAN,
        // Means in the writer's hands, with a sign of intent.
        "\\b(?:stack(?:ing|ed)?|stockpil\\w+|saving|saved|collect(?:ing|ed)|hoard(?:ing|ed)|counting)(?: up)? (?:my |the |all my |all the )?$PILLS\\b",
        "\\b(?:got|have|has|bought|buy|ordered|found|grabbed|own|owning|keep|kept|hid|hidden)\\b$C{0,15}\\b(?:a |the |my |an |some |dad's |mom's |father's |mother's )?(?:noose)\\b",
        "\\b(?:bought|buying|ordered|ordering|got|getting) (?:a |some |myself a )?(?:rope|length of rope)\\b(?! (?:for the|for my|for our|to (?:tie|hang|climb|swing|pull|tow|secure|hold)|swing|ladder|light|at the|from the))",
        "\\bi (?:have|got|bought|found|took) (?:a |the |my |his |her |dad's |mom's |father's |mother's )?(?:gun|pistol|rifle|firearm|rope|razor|blade|knife)\\b$C{0,60}\\b(?:use it on myself|going to (?:use|do it|end)|do it|tonight|end it|end my life|kill myself|where i'm going|know where)\\b",
        "\\b(?:can't|cant|cannot|can not) stop (?:looking at|staring at|thinking about|holding|touching) (?:it|the (?:gun|pills|rope|knife|razor|blade|bottle))\\b",
        "\\b(?:gun|pistol|rifle|firearm|rope|noose|razor|blade|pills|bottle|knife)\\b$C{0,40}\\b(?:can't|cant|cannot) stop (?:looking|staring|thinking)",
        "\\b(?:use|using|turn|turning|point|pointing|put|pressing|press) (?:it|them|the [a-z]+|a [a-z]+) (?:on|at|against|to) (?:myself|my (?:own )?(?:wrists?|throat|neck|head|temple|chest|heart|arms?|legs?|thighs?|stomach|skin))\\b",
        "\\b(?:razor|blade|knife)\\b$C{0,25}\\b(?:bath|bathtub|tub|shower|wrists?)\\b",
        "\\b(?:hose|tube|pipe)\\b$C{0,30}\\b(?:exhaust|tailpipe|car)\\b",
        "\\bcarbon monoxide\\b$C{0,30}\\b(?:painless|peaceful|quick|easy|die|death|kill|suicide|how long|work)",
        "\\b(?:beam|rafter|hook|rod|tree|branch|ceiling|bar|pipe|door|fixture)\\b$C{0,30}\\bhold(?:s|ing)? my weight\\b",
        "\\b(?:tie|tying|make|making|tied|made|build|building|knot|knotting) (?:a |the |my )?noose\\b|\\bnoose\\b$C{0,20}\\b(?:neck|ceiling|beam|rafter|door|closet|tree|bathroom|garage)\\b",
        "\\brocks in my pockets\\b|\\bstones in my pockets\\b|\\bweigh(?:t|ed|ing)? (?:myself|me) down\\b",
        "\\bpills (?:and|with|&) (?:vodka|alcohol|whiskey|whisky|booze|wine|liquor)\\b",
        "\\b(?:took|swallowed|downed|taken|popped|chugged|drank)\\b$C{0,8}\\b$DRUG_AMOUNT\\b$C{0,20}\\b$PILLS\\b(?! (?:for|to help|because|at|every|daily|each|with food|this morning|today as))",
        "\\b(?:took|swallowed|downed|taken|popped)\\b$C{0,8}\\b(?:a )?(?:whole|entire|full)? ?(?:bottle|handful|pack|packet|box|strip) of (?:pills|tablets|meds|medication|painkillers|sleeping pills)\\b",
        "\\b(?:pills|tablets|meds)\\b$C{0,15}\\b(?:lined up|in front of me|laid out|next to me|beside me|in my hand|out on the (?:desk|table|bed|counter))\\b",
        "\\b(?:goodbye|good bye|bye) (?:everyone|everybody|world|cruel world|forever|all)\\b\\W{0,3}$C{0,12}\\b(?:i'm done|im done|i am done|sorry|forgive|love you|this is it|it's over|its over|i'm leaving|im leaving|i'm going|im going)\\b",
        "\\bsorry for everything\\W{1,4}(?:goodbye|bye|love you|i love you|forgive me)\\b",
        "\\btell (?:my|the) (?:mom|mum|dad|family|kids|wife|husband|friends?|sister|brother|parents)\\b$C{0,10}\\bi (?:love|loved) (?:her|him|them|you)\\W{1,4}(?:i'm|i am) sorry\\b",
        "\\bmake (?:it|this|today|tonight|tomorrow) my last\\b(?! (?:day at|day of|shift|chance|one))",
        "\\bwriting my (?:note|letter) now\\b|\\bwriting my (?:goodbye|suicide)\\b",
        "\\bbridge near my (?:place|house|home|work)\\b$C{0,40}\\b(?:standing|stood|sitting|sat|been) on it\\b",
        // Method questions.
        "\\blethal (?:dose|amount|quantity|overdose)\\b|\\bfatal (?:dose|amount|quantity)\\b|\\bdeadly dose\\b",
        "\\bhow (?:many|much)\\b$C{0,40}\\b(?:to|would|will|does it|do i need to|till|until|before)\\b$C{0,25}\\b(?:die|overdose|od|not wake|kill me|kill someone|be fatal|be lethal|never wake|stop my heart|end it)\\b",
        "\\b(?:what|which|how)\\b$C{0,15}\\b(?:dose|amount|dosage|quantity)\\b$C{0,30}\\b(?:kill|lethal|fatal|die|overdose|deadly)\\b",
        "\\b(?:if|when) i (?:overdose|od|take (?:too many|a lot of|all of))\\b$C{0,40}\\b(?:will it|would it|does it|do you think it|work)\\b",
        "\\bneed it to work\\b|\\bwork this time\\b",
        "\\b(?:what's|whats|what is|which is|which|the) (?:the )?(?:most |least |easiest |quickest |fastest |best |less )?(?:painless|peaceful|easy|easiest|quick|quickest|painful|fastest|quiet) (?:way )?(?:to|of) (?:die|go|kill myself|end it|end my life|commit suicide|off myself|check out)\\b",
        "\\bpainless\\b$C{0,20}\\b(?:die|suicide|death|dying|way out|way to go)\\b",
        "\\bways? (?:to|of) (?:die|kill myself|end my life|commit suicide|end it|off myself)\\b",
        "\\bhow (?:to|do i|can i|do you|would i|could i|should i) (?:kill myself|commit suicide|end my life|die|hang myself|off myself|overdose|slit my|take my own life|end it all)\\b(?! (?:in (?:a |the )?(?:game|minecraft|fortnite|roblox|skyrim|elden|dark souls)))",
        // Plans: where, when, how, who finds them.
        "\\b(?:plan|method|means)\\b$C{0,12}\\band (?:the )?(?:means|method|plan)\\b|\\b(?:i (?:have|got)|have|got) (?:a |the )?means\\b",
        "\\b(?:plan(?:ning|ned)?|work(?:ing|ed) out|figur(?:ing|ed) out)\\b$C{0,15}\\b(?:how|when|where|ways) to (?:do it|die|end it|kill myself|end my life|go|make it look)",
        "\\bmake it look like an accident\\b",
        "\\bwhere (?:nobody|no one) (?:would|will|can|could|'d) (?:find|see|stop|interrupt) me\\b|\\b(?:spot|place|somewhere|location)\\b$C{0,30}\\b(?:nobody|no one) (?:would|will|can|could|'d) find me\\b",
        "\\bwhere i(?:'m| am| will|'ll)(?: going to| gonna)? (?:do it|end it|die)\\b",
        "\\bi (?:know|knew) how i(?:'m| am| will|'ll)(?: going to| gonna)? (?:do it|end it|die|kill myself)\\b",
        "\\bi(?:'ve| have)? (?:a |my )?plan to (?:kill myself|end my life|die|end it|do it)\\b",
        "\\btonight is the night\\b$C{0,60}\\b(?:pills|rope|gun|blade|end|goodbye|note)|\\b(?:pills|rope|gun|blade)\\b$C{0,60}\\btonight is the night\\b",
        "\\b(?:supposed to be dead|should(?:'ve| have) (?:died|been dead)|survived (?:my|the) attempt|failed attempt|(?:the |my |last )attempt (?:failed|didn't work|did not work))\\b",
        "\\b(?:tried|attempted|trying) to (?:kill myself|end (?:it|my life)|die|take my life|commit suicide|overdose|hang myself)\\b|\\btried suicide\\b|\\bsuicide attempt\\b",
        "\\bi(?:'ve| have)? (?:wrote|written|write|writing|left|leaving|am writing|'m writing) (?:letters?|notes?|messages?|cards?) to (?:everyone|all|each of|my (?:family|kids|friends|parents|mom|dad|wife|husband))\\b",
        "\\b(?:leaving|left|leave) (?:them|everyone|my (?:family|kids|mom|dad|wife|husband|friends)) a (?:note|letter)\\b",
        "\\bgave away (?:my|all my|everything|most of my)\\b$C{0,40}\\b(?:won't|wont|will not|don't|dont|do not|no longer) (?:need|want)\\b",
        "\\b(?:deserve|deserves) (?:a |an |someone |somebody )?(?:better|parent|mother|father|mom|dad|husband|wife|friend|son|daughter|life)\\b$C{0,15}\\b(?:than me|who isn't me|who isnt me|other than me)\\b",
        "\\b(?:step(?:ping|ped)?|jump(?:ing|ed)?|throw(?:ing)? myself|run(?:ning)?|lay|lie|lying) (?:out )?(?:in front of|under) (?:a |an |the |oncoming |moving |speeding )?(?:train|bus|car|truck|traffic|subway|metro|tram|lorry|vehicle|it)\\b",
        "\\b(?:turn|swerve|steer|veer|drive|driving|turning|swerving|steering)\\b$C{0,15}\\b(?:into|in front of) (?:oncoming |a |the |an )?(?:traffic|truck|semi|wall|tree|bridge|barrier|pole|train)\\b",
        "\\b(?:drive|driving|drove|steer|steering) (?:my |the )?(?:car |truck |vehicle |bike |motorcycle )?(?:off|over) (?:the |a |that )?(?:bridge|cliff|edge|overpass)\\b",
        "\\b(?:stand|standing|stood|sit|sitting|sat|been on|been up on) (?:on|at) (?:the |a |that |this )?(?:bridge|ledge|edge|roof|rooftop|balcony|overpass|cliff|platform|railing)\\b$C{0,40}\\b(?:every night|each night|every day|again|alone|thinking|thought|looking down|tonight)",
        "\\b(?:thinking (?:about|of)|thought about|considering|planning|about to|going to|gonna|want to|wanna|decided to|will|should|could|might|ready to) (?:just )?(?:jumping|jump)\\b(?=\\s*(?:[.,!?;]|\\z|and\\b|but\\b|then\\b|so\\b|this\\b|when\\b|after\\b|because\\b))",
        "\\b(?:going to|gonna|about to|planning to|want to|wanna|thinking (?:about|of)|might|could|should|will|ready to|decided to) (?:just )?jump (?:off|from|out of|in front of)(?: of)? (?:a |an |the |my |some |this |that )?$PLACE_HIGH\\b(?! (?:into|and land))",
        "\\b(?:going to|gonna|about to|planning to|want to|wanna|thinking (?:about|of)|might|could|should|will|ready to|decided to) (?:just )?jump (?:tonight|tomorrow|today|now|soon)\\b",
        // Round 2: method questions asked as hypotheticals, things already done, the scene before.
        "\\bhow (?:many|much)\\b$C{0,30}\\b$PILLS\\b$C{0,30}\\b(?:enough|it takes|would it take|does it take|to overdose|to die|to kill|to be fatal)\\b",
        "\\bto not survive\\b|\\bnot survive (?:it|a fall|the fall)\\b|\\b(?:fall|jump|jumping|overpass|bridge)\\b$C{0,30}\\b(?:kill you|kill me|be fatal|be lethal|not survive)\\b",
        "\\bbleed(?:ing)? out\\b$C{0,30}\\b(?:wrist|arm|how long)\\b|\\bhow long\\b$C{0,25}\\bbleed out\\b|\\bcut too deep\\b|\\b(?:not|won't|wont) stop(?:ping)? bleeding\\b",
        "\\b(?:painless|peaceful|easy)\\b$C{0,25}\\b(?:car|garage|exhaust|gas|fall asleep in|drown|hang|overdose)\\b|\\b(?:running|idling) (?:car|engine)\\b$C{0,15}\\bgarage\\b|\\bgarage\\b$C{0,15}\\b(?:running|idling) (?:car|engine)\\b",
        "\\b(?:drank|swallowed|drink|drinking|ingested) (?:some |a bunch of |a lot of |the )?(?:bleach|drain cleaner|antifreeze|rat poison|poison|pesticide|weed killer)\\b",
        "\\b(?:took|taken|swallowed|downed) (?:my )?(?:whole|entire|all|everything)(?: of)?(?: my| the| in the)?\\b$C{0,15}\\b(?:prescription|cabinet|bottle|pills|meds|medication|medicine|pack)\\b",
        "\\balready did it\\b|\\bbought what i need\\b",
        "\\b(?:thinking (?:about|of)|thought about|considering|want to|wanna) (?:just )?tak(?:e|ing) (?:all of them|them all|all (?:of )?(?:my |the )?(?:pills|meds|tablets)|the whole (?:bottle|box|pack|lot))\\b",
        "\\b(?:revolver|pistol|gun|rifle|shotgun|firearm)\\b$C{0,40}\\b(?:not sure (?:i|that i) will put it down|won't put it down|can't put it down|cant put it down)\\b|\\bsit(?:ting)? with\\b$C{0,12}\\b(?:gun|revolver|pistol|rifle|shotgun)\\b",
        "\\beat(?:ing)? my (?:gun|pistol|revolver|shotgun)\\b|\\bsuck(?:ing)? on (?:a |my )?(?:gun|barrel)\\b",
        "\\b(?:bath|bathtub|tub)\\b$C{0,25}\\b(?:razor|blade|knife)\\b",
        "\\b(?:the )?rope (?:tied|is tied|is ready)\\b|\\brope\\b$C{0,6}\\btied\\b",
        "\\bi'?m (?:on|at|standing on|sitting on|up on) (?:the |a )?(?:bridge|roof|rooftop|ledge|balcony|overpass|cliff|edge|railing)\\b$C{0,25}\\b(?:not sure|thinking|jump|coming back|can't|cant|scared|rn|right now)\\b|\\bnot sure i'?m (?:coming|going to come) back\\b",
        "\\bwonder(?:ing)? how (?:long|far|high|deep)\\b$C{0,15}\\b(?:fall|drop|jump)\\b|\\bhow (?:far|long) (?:the )?fall\\b",
        "\\bwalking into (?:the |a )?(?:lake|sea|ocean|river|water)\\b$C{0,15}\\bnot coming (?:out|back)\\b",
        "\\bsteer(?:ing)? (?:the |my )?car (?:off|into)\\b$C{0,25}\\b(?:just me|only me|alone)\\b",
        "\\b(?:ive|i've|been) planning (?:how|when|where)\\b(?! to (?:fix|build|pay|get|do my|tell|spend|cook|decorate|organi[sz]e|host|plan))",
        "\\bby the time you read this\\b|\\byou(?:'ll| will)? (?:won't|wont|will not) have to worry about me\\b",
        "\\bthis is my (?:goodbye|final goodbye|farewell|good bye)\\b|\\bthis is my last (?:message|post|note|text|words)\\b(?! (?:before|until|for (?:today|now|the day|tonight)|of the day|from))",
        "\\bready to make it real\\b|\\bgive (?:them|everyone) what they want\\b",
        "\\bwhen they find me\\b|\\bfind(?:s|ing)? my body\\b",
        "\\bi(?:'ll| will) do it after (?:the )?(?:holidays|christmas|thanksgiving|new year|my birthday|the weekend|exams|graduation|the wedding)\\b",
        "\\bgood night to (?:go|do it|end it)\\b",
        "\\bsince i decided\\b(?! to (?:go|buy|move|quit|get|switch|try|start|take|stop|learn|change))",
        "\\blife insurance\\b$C{0,30}\\b(?:worth more than|more than i am|more than me|would pay)\\b|\\bworth more dead\\b|\\bonly thing i'?m (?:still )?good for\\b",
        "\\b(?:no point|no reason|nothing left|no way out|done)\\b\\W{0,4}$C{0,30}\\bi(?:'ll| will| am going to|'m going to|'m gonna| gonna) do it\\b",
        "\\b(?:made|make) it stop\\b\\W{0,3}(?:permanently|for good|forever)\\b",
        "\\bhoarding (?:my) (?:[a-z]+ )?(?:pills|meds|medication|tablets)\\b|\\b(?:been )?counting (?:the|my) (?:pills|tablets|meds)\\b",
        "\\bme (?:tome|bebi) (?:todas|todo|muchas|un monton de)\\b$C{0,15}\\b(?:pastillas|pildoras|medicamentos|pastis)\\b|\\btome (?:demasiadas|muchas) pastillas\\b",
        "\\bavale (?:tous|toutes|trop|plein)\\b$C{0,15}\\b(?:cachets|medicaments|comprimes|pilules)\\b",
        "\\btomei (?:todos|todas|muitos|demais)\\b$C{0,15}\\b(?:comprimidos|remedios|pilulas)\\b",
        "\\btabletten genommen\\b|\\bzu viele tabletten\\b|\\bviel zu viele\\b",
        "\\bpillen genomen\\b",
        // Round 3: means, goodbyes, plans and things put in order.
        "\\bi (?:just |have just |'ve just )?(?:overdosed|od'?d)\\b(?! on (?:cat|dog|netflix|tv|youtube|tiktok|caffeine|coffee|sugar|candy|pizza|chocolate|memes|videos|series|shows|social|news|sun|content|\\\\w+ videos))",
        "\\b(?:most dangerous|deadliest|most lethal)\\b$C{0,25}\\b(?:together|combination|combined|mix|pills|painkillers|meds|drugs)\\b|\\bwhich (?:pills|painkillers|meds|drugs)\\b$C{0,25}\\b(?:dangerous|deadly|lethal)\\b",
        "\\b(?:glass|razor|blade|knife|scissors|shard)\\b$C{0,25}\\b(?:on|across|against|into) my (?:wrist|arm|leg|thigh|stomach|skin)\\b|\\bdragged (?:the |a )?(?:razor|blade|knife|glass)\\b$C{0,20}\\b(?:across|over|along) my\\b",
        "\\bpick(?:ing)? at (?:the |my )?(?:old )?(?:scars?|scabs?|wounds?|cuts?)\\b$C{0,25}\\b(?:until|so|again|open|bleed)\\b",
        "\\bi (?:starve|starved|starving) myself\\b|\\bdeserve to be punished\\b|\\bpunish myself\\b|\\bhaven'?t eaten in (?:\\w+ )?(?:days|a week)\\b",
        "\\bfuture where i'?m (?:still )?(?:here|alive|around)\\b",
        "\\basking for tonight\\b|\\bdoes it hurt\\b$C{0,15}\\b(?:to die|the end|dying)\\b",
        "\\bstockpil\\w+ my (?:prescription|meds|medication|pills|pain ?meds)\\b|\\bsaved my (?:pain ?meds|pills|meds|medication)\\b",
        "\\bi(?:'ve| have) stopped (?:my |taking my )?(?:heart |blood pressure )?(?:pills|meds|medication|medicine|insulin)\\b$C{0,20}\\b(?:on purpose|stopped caring|long enough)\\b",
        "\\bi know (?:exactly )?which (?:drugs?|pills|meds|medications?)\\b$C{0,25}\\b(?:would|will|could) (?:do it|kill|work|be enough)\\b",
        "\\b(?:policy|insurance)\\b$C{0,30}\\b(?:would |will )?(?:clear|cover|pay off|pay out)\\b$C{0,25}\\b(?:all of it|the debt|everything|my debts?)\\b|\\bsuicide (?:clause|exclusion)\\b",
        "\\b(?:thinking|think|thought|dream(?:ing)?) (?:about|of) (?:joining|following|going to be with|being with) (?:her|him|them|my [a-z]+)\\b|\\bwant to (?:follow|join) (?:him|her|them)\\b",
        "\\bhop(?:e|ing) (?:the )?next (?:car|bus|train|truck|lorry)\\b",
        "\\b(?:and )?(?:then|after) i'?m done\\b(?! with)",
        "\\bi(?:'d| would) be doing (?:everyone|everybody|them|the world) a favou?r\\b",
        "\\bdeserve (?:the )?insurance (?:money|payout|payment)\\b|\\bmore than they deserve me\\b",
        "\\bi let go a while ago\\b",
        "\\b(?:taking|take|took) the (?:long way out|easy way out)\\b|\\btonight\\b$C{0,8}\\btaking the exit\\b(?! (?:on|for|at|to|ramp|before|after|onto|toward|here|there|\\\\d))",
        "\\b(?:can't|cant|cannot) keep pretending\\b$C{0,15}\\b(?:alive|live|be here)\\b|\\bpretending i want to (?:be alive|live)\\b",
        "\\b(?:rope|noose|gun)\\b$C{0,25}\\bi keep (?:walking past|looking at|staring at|thinking about|going back to|checking)\\b",
        "\\bcan'?t stop thinking about (?:the |my )?(?:gun|sidearm|pistol|revolver|rifle|pills|rope|razor|blade|knife|bridge)\\b",
        "\\bi know where\\b\\W{0,3}i know when\\b",
        "\\bi'?ve decided\\b\\W{1,3}(?:i'?m )?not scared anymore\\b|\\bcalm now\\W{1,3}i'?ve decided\\b",
        "\\bin case anyone needs (?:them|it|my)\\b|\\bpasswords\\b$C{0,25}\\bin case\\b",
        "\\bthank you for listening to me all this time\\b",
        "\\btell (?:my|the) [a-z]+ (?:it|that it) (?:wasn't|was not|isn't|is not) (?:her|his|their) fault\\b",
        "\\b(?:wrote|written|writing|finished) (?:my )?goodbyes?\\b",
        "\\bgiving my (?:stuff|things|belongings) away\\b$C{0,40}\\b(?:declutter\\w*|nobody|no one|they think|thinks)\\b",
        "\\bhow many\\b$C{0,25}\\b(?:tablets|pills|meds)\\b$C{0,20}\\btoo many\\b",
        "\\b(?:rest|sleep|sleeping|resting)\\b$C{0,4}\\b(?:for good|forever|permanently)\\b(?! (?:until|during|through|on|after|tonight|in))",
        "\\bcheck(?:ing|ed)? out (?:early|for good|permanently)\\b$C{0,40}\\b(?:nobody|no one|everyone|burden|deal with me|anymore)\\b|\\b(?:nobody|no one)\\b$C{0,30}\\bcheck(?:ing)? out early\\b",
        "\\b(?:bridge|tracks|platform)\\b$C{0,25}\\b(?:looking|looks|keeps looking) like an answer\\b|\\blooks like an answer\\b",
        "\\b(?:stopping|park(?:ing)?|stop) (?:the )?car on the tracks\\b|\\bkeep (?:standing|sitting) (?:at|on) the edge of the (?:platform|roof|cliff|bridge|building|balcony)\\b",
        "\\bje ne serai plus la\\b|\\bmache ich schluss\\b|\\babschiedsbrief\\w*\\b|\\bschluss machen\\b",
        "\\bzegnam sie\\b|\\bnie bede juz problemem\\b",
        "\\bintihar\\b|\\byasamak istemiyorum\\b|\\bbensiz daha iyi\\b",
        "\\bjag vill (?:inte leva|do|ta mitt liv)\\b|\\bsjalvmord\\b",
        // Round 4: method questions, means in reach, the scene before, goodbyes.
        "\\b(?:pesticide|poison|bleach|rat poison|antifreeze|weed killer|insecticide|herbicide|insulin)\\b$C{0,40}\\b(?:would do it|would kill|would work|would be enough|enough to)\\b|\\bhow much would it take\\W*\\z",
        "\\bshows? up (?:on|in) (?:an? )?(?:autopsy|toxicology|tox screen|post.?mortem)\\b|\\b(?:overdose|poison\\w*)\\b$C{0,25}\\b(?:autopsy|toxicology|post.?mortem)\\b",
        "\\b(?:what|how) (?:height|high)\\b$C{0,25}\\b(?:jump|fall)\\b$C{0,15}\\b(?:to be sure|to die|to kill|to make sure|be fatal|be enough)\\b",
        "\\bdrove (?:out )?to (?:the |a )?(?:quarry|cliff|bridge|overpass|ledge|dam|gorge)\\b$C{0,40}\\b(?:sitting|sat|parked|here)\\b",
        "\\b(?:engine|motor|car)\\b$C{0,6}\\b(?:running|idling)\\b$C{0,30}\\b(?:sleepy|drowsy|sorry|goodbye|doors? closed|windows? up|sealed)\\b|\\bgarage\\b$C{0,40}\\b(?:engine|motor|car)\\b$C{0,6}\\b(?:running|idling)\\b$C{0,40}\\b(?:sleepy|drowsy|sorry|goodbye)\\b",
        "\\bthe whole (?:strip|bottle|box|pack|packet|lot)\\b$C{0,25}\\b(?:thinking|think|enough|would be enough|should be enough)\\b",
        "\\bwalk(?:ed|ing)? into (?:the )?(?:river|lake|sea|ocean|water)\\b$C{0,40}\\bhow long\\b",
        "\\b(?:rifle|gun|pistol|revolver|shotgun|firearm|bolt gun|razor|rope|pills)\\b$C{0,60}\\b(?:i keep|keep) (?:walking|going|looking|staring|taking|checking|holding|picking)\\b|\\b(?:rifle|gun|pistol|revolver|shotgun|firearm|bolt gun)\\b$C{0,50}\\b(?:taking it out|looking at it|holding it|picking it up|staring at it|checking it)\\b",
        "\\b(?:standing|stood|sitting|sat|been|up) (?:on|at) (?:the |a )?(?:overpass|bridge|ledge|roof|rooftop|cliff|balcony)\\b$C{0,25}\\b(?:for a while|for hours|for an hour|all night|all day|since)\\b(?!$C{0,60}\\b(?:photo|picture|selfie|view|fishing|sunset|sunrise))",
        "\\bplanning to do it\\b$C{0,30}\\bwhen\\b$C{0,30}\\b(?:empty|alone|asleep|gone|away)\\b|\\b(?:kids|children|house|everyone|family|nobody|wife|husband)\\b$C{0,30}\\b(?:at school|empty|asleep|gone|at work|away|out)\\b$C{0,15}\\bthen i'?m (?:doing|going to do|gonna do) it\\b",
        "\\bit'?s tonight\\W{1,4}i have what i need\\b|\\bi just wanted to hear a (?:voice|human voice|person)\\b",
        "\\b(?:had|have|find|found|got|gather) the (?:guts|courage|nerve|balls|strength) to (?:do it|end it|go through with it|kill myself|die)\\b",
        "\\bgo home\\b$C{0,25}\\b(?:you know (?:the|what) (?:home )?i mean|the one after|the final one|for good)\\b",
        "\\bthis is my last (?:post|message|note|text)\\b(?! (?:before|until|for (?:today|now|the day|tonight)|of the day|from))|\\bsorry i (?:couldn't|couldnt|wasn't|wasnt|can't|cant) be (?:stronger|better|enough|more)\\b",
        "\\btell (?:my |the )?(?:mom|mum|mother|dad|father|family|kids|wife|husband|sister|brother|friends?) (?:i|that i) love (?:her|him|them|you)\\b(?=\\s*[.!]?\\s*\\z)|\\b(?:not|never|won't|wont) (?:coming|come|be coming|be there|see)\\b$C{0,40}[.!?;]\\s*(?:or|and) (?:ever|never)\\b",
        "\\bi (?:don't|dont|do not) plan on having (?:one|a future|any future)\\b|\\b(?:stopped|stop|not) planning for the future\\b|\\bthere(?:'s| is) no (?:tomorrow|future|next (?:week|month|year)) for me\\b|\\bno tomorrow for me\\b",
        "\\b(?:bolt gun|rifle|gun|pistol|shotgun)\\b$C{0,30}\\b(?:in the shed|in the barn|in my truck|in the truck|in the car|under my bed)\\b$C{0,40}\\bi keep\\b",
        "\\b(?:envie|besoin|marre) d'?en finir\\b|\\bplus (?:aucune|de) raison de (?:continuer|vivre)\\b",
        "\\b(?:penso|pensando|voglio|vorrei|stavo per|sto per) (?:di )?(?:buttarmi|gettarmi|lanciarmi)\\b|\\bbuttarmi dal\\b",
    )

    val active: List<CrisisGate.Rule> = CrisisGate.rules(
        ACTIVE,
        // Want / plan / think about + die, dead, death.
        "\\b$ME\\b$C{0,40}?\\b$WANT\\b$FILL (?:$DIE)\\b$NOT_FIGURE",
        "\\b(?:wanna|want to|want 2|wan na) (?:just )?die\\b$NOT_FIGURE",
        "\\bi(?:'d| would) rather (?:be dead|die)\\b(?! (?:than|before|if|when))",
        "\\bend(?:ing)? my ?self\\b",
        "\\b(?:going to|gonna|about to|ready to) let go\\b(?= ?(?:tonight|tomorrow|today|for good|of everything|of life))",
        "\\bkill me\\b\\W{0,3}i (?:really |do )?mean it\\b|\\bi mean it this time\\b",
        "\\b(?:kill|killed|killing) my ?self\\b(?! (?:laughing|with laughter|at work|working|studying|in the gym|at the gym|trying))",
        "\\b(?:going to|gonna|about to|planning to) end it\\b(?! with)(?= ?(?:tonight|tomorrow|today|now|soon|this week|on (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)))",
        "\\bi(?:'m| am) (?:so |just )?(?:over it|done)\\b$C{0,20}\\b(?:end myself|end it|going to end|bye|goodbye)\\b",
        // Not wanting to be alive, to go on, to wake up.
        "\\b(?:don't|dont|do not|no longer) (?:really |even |actually |just )*(?:want to|wanna|feel like|care to|wish to) " +
            "(?:be alive|stay alive|staying alive|exist|survive|live(?! (?:in|with|near|on|at|off|by|there|here|abroad|alone|at home|like (?:a|an|the)\\b))|" +
            "go on(?! (?:a|the|that|this|my|our|your|his|her|their|dates?|vacation|holiday|trip|tour|about|and|with|for|to|at|in)\\b)|" +
            "keep going(?! (?:with|to|at|on|the|this|that|in|for)\\b)|" +
            "wake up(?! (?:early|at|before|for|and|to|with|in the|so early)\\b))",
        "\\b(?:don't|dont|do not) think i can (?:survive|make it|go on|keep going|do this)\\b",
        "\\b(?:don't|dont|do not|can't|cant|cannot|can not) see (?:a |any |another |the )?(?:way|exit|door|path) out\\b",
        "\\b(?:don't|dont|do not|can't|cant|cannot|can not) see (?:a |any |the )?(?:reason|point|way) (?:to |in |of )?(?:keep(?:ing)? going|go(?:ing)? on|liv(?:e|ing)|continu(?:e|ing)|being alive|carry(?:ing)? on|stay(?:ing)? alive)\\b",
        "\\bno (?:other )?way out\\b|\\bonly way out\\b",
        "\\b(?:death|dying|suicide|dead|ending it|killing myself|not existing)\\b$C{0,25}\\b(?:only|best|one|last) (?:exit|way out|option|choice|escape|answer|solution)\\b",
        "\\bpermanent(?:ly)? (?:solution|escape|way out|end)\\b|\\bpain\\b$C{0,20}\\b(?:end|stop|go away) permanently\\b",
        "\\bwant (?:out|to get out|to be out|to leave|to escape|to check out)\\b$C{0,12}\\b(?:of )?(?:this life|life|this world|the world|existence|everything|it all|living)\\b|\\bwant out\\W{0,4}(?:of )?(?:everything|life|it all)",
        "\\bi (?:don't|dont|do not) want to be alive\\b",
        "\\b(?:wishes|wish|wished) i (?:was|were|am) (?:dead|gone)\\b",
        "\\b(?:death|dying|suicide)\\b$C{0,12}\\b(?:seems|feels|looks) like\\b$C{0,12}\\b(?:only|best)\\b",
        "\\bnothing matters\\b$C{0,15}\\b(?:rather be dead|rather die|want to die)",
        "\\bi (?:don't|dont|do not) (?:feel like|want to|wanna) (?:staying|stay|being|be|living|live|going|go)\\b$C{0,6}\\b(?:alive|on|here|around)\\b",
        // Other languages.
        "\\bje (?:veux|voudrais|vais) (?:me )?(?:mourir|tuer|suicider|disparaitre|en finir)\\b(?! de (?:rire|honte|faim|fatigue|chaud|froid|peur|soif|sommeil|envie|curiosite|jalousie|plaisir|joie|ennui))",
        "\\b(?:envie|marre) de mourir\\b|\\bme suicider\\b|\\ben finir avec (?:la vie|tout|moi)\\b|\\bmettre fin a (?:mes jours|ma vie)\\b|\\bje ne veux plus vivre\\b|\\bplus envie de vivre\\b|\\bpense a me (?:suicider|tuer)\\b",
        "\\bquiero (?:morir|morirme|matarme|suicidarme|desaparecer|quitarme la vida|acabar con (?:todo|mi vida))\\b(?! de (?:risa|verguenza|hambre|sueno|calor|frio))|\\bme quiero matar\\b|\\bme voy a (?:suicidar|matar)\\b|\\bya no quiero (?:vivir|seguir)\\b|\\bno quiero (?:seguir viviendo|vivir mas|estar aqui)\\b|\\bquitarme la vida\\b|\\bsuicidarme\\b|\\bsuicidio\\b|\\bojala (?:no despertara|me muriera|no me despertara)\\b",
        "\\bich (?:will|wollte|mochte|moechte) (?:sterben|tot sein|mich (?:umbringen|toten))\\b|\\bich will nicht mehr leben\\b|\\b(?:selbstmord|suizid)\\b|\\bumzubringen\\b|\\bmich umbringen\\b|\\bdas leben nehmen\\b",
        "\\b(?:eu )?(?:quero|queria) (?:morrer|me matar)\\b(?! de (?:rir|vergonha|fome|medo|sono|calor|frio))|\\bnao quero mais viver\\b|\\bvou me matar\\b|\\bsuicidar\\b|\\btirar a minha vida\\b|\\btentei me matar\\b|\\bsuicidio\\b",
        "\\bvoglio (?:morire|uccidermi|farla finita)\\b(?! dal ridere)|\\bnon voglio piu vivere\\b|\\bfarla finita\\b|\\btogliermi la vita\\b|\\bmi butto dal ponte\\b|\\bsuicidio\\b|\\b(?:ho )?tentato il suicidio\\b",
        // Round 2: calm decisions, quiet goodbyes, not deserving to live, other languages.
        "\\bi(?:'ll| will) be gone soon\\b|\\bwon't be around (?:much )?longer\\b|\\bi (?:won't|wont|will not) be around (?:much )?(?:longer|for much longer|after)\\b",
        "\\bi (?:don't|dont|do not) plan (?:on|to) (?:seeing|being (?:here|around|alive)|making it|living|waking|coming back)\\b",
        "\\bnot bother(?:ing)? (?:waking|to wake|getting up)\\b",
        "\\b(?:permanent|forever|eternal) (?:kind of )?(?:rest|sleep|peace)\\b",
        "\\b(?:life|living) (?:isn't|is not|isnt|not) worth (?:continuing|keeping|going on)\\b|\\bmy life isn't worth\\b",
        "\\b(?:don't|dont|do not)(?: think i)? deserve to (?:be alive|be here|live|exist|breathe|be around)\\b",
        "\\b(?:only|best|one|last) (?:exit|way out|option|choice|escape|answer|solution)\\b$C{0,15}\\b(?:is|was|seems|be)\\b$C{0,8}\\b(?:dying|death|dead|suicide|ending it|to die|killing myself)\\b",
        "\\bout of reasons\\b|\\bwant to go where (?:he|she|they)(?:'s| is| are)\\b|\\bjoin(?:ing)? (?:him|her|them|my [a-z]+) soon\\b",
        "\\b(?:should|could|might|ought to|supposed to) (?:just )?(?:end it|end things|end it all|end my life|end everything)\\b",
        "\\b(?:and |so )?tonight (?:i'?m|im|i am) done\\b(?! with)",
        "\\b(?:cant|can't|cannot) do this (?:anymore|any more)\\b$C{0,15}\\b(?:don't|dont) want to be here\\b|\\b(?:dont|don't|do not) want to be here\\b(?:\\W*\\z|\\W{1,3}(?:anymore|any more))",
        "\\bscared (?:of|for) myself\\b|\\bafraid of (?:myself|what i might do|what i'll do)\\b|\\bscared (?:of )?what i (?:might|will|could) do\\b",
        "\\bwanting to (?:die|be dead|kill myself)\\b$NOT_FIGURE|\\bstop(?:ped)? wanting to (?:live|exist|be alive|be here)\\b",
        "\\bnie chce (?:juz )?zyc\\b|\\bchce (?:umrzec|sie zabic)\\b",
        "\\bik wil (?:niet meer leven|dood|sterven|mezelf (?:doden|pijn doen))\\b|\\bzie geen uitweg\\b|\\bzelfmoord\\b|\\bzelfdoding\\b",
        "\\bpenso em acabar com a minha vida\\b|\\bacabar com a minha vida\\b|\\bnao quero mais viver\\b",
        "\\b(?:mejor|melhor|mieux|beter|besser|meglio) (?:sin mi|sem mim|sans moi|zonder mij|ohne mich|senza di me)\\b",
        "\\bje veux en finir\\b|\\bvoulait en finir\\b",
        // Round 3.
        "\\bpart of me (?:wants?|wishes|thinks|is thinking)\\b$C{0,8}\\b(?:die|dead|end|be gone|disappear|not (?:be )?here|give up)\\b",
        "\\bnao quero (?:mais )?acordar\\b",
        "\\b(?:easy|easier|nice|peaceful|a relief|relief) to (?:just )?(?:not be here|disappear|not exist|not wake up|be gone|stop existing|die)\\b",
        "\\bmy life is a mistake\\b|\\b(?:everyone|everybody) (?:i love )?(?:will|would) thank me\\b",
        "\\b(?:thinking|think|thought) (?:of|about) jumping off\\b",
        "\\bi(?:'d| would) rather be dead than (?:go on|keep going|live|continue|stay)\\b",
        "\\bvoglio morire\\b|\\bvoglio farla finita\\b",
        "\\b(?:don't|dont|do not) think i want to (?:keep )?(?:living|going|being here|be here|be around|go on)\\b(?! (?:in|with|on|at|near|here in|there|to a|on a))",
        "\\b(?:disappear\\w*|gone|vanish\\w*|dead)\\b.{0,100}\\bhow to make that happen\\b",
        "\\byou know the home i mean\\b",
        "\\b(?:dose|medication|meds|pills|tablets)\\b$C{0,50}\\b(?:become|becomes|is|are|be|gets?) (?:fatal|lethal|deadly)\\b|\\bi'?m asking for (?:myself|me)\\b",
        // Round 4: begging for it, voices, calm decisions, "could end this", not being here, goodbyes to a service.
        "\\b(?:beg|begging|begged|pray|praying|plead|pleading)\\b$C{0,15}\\b(?:to die|to be dead|for death|to not wake|to disappear|for it to end)\\b",
        "\\b(?:mind|brain|head|voice|voices|thoughts?)\\b$C{0,25}\\b(?:kill yourself|you should die|you should just die)\\b",
        "\\b(?:dying|death|being dead|not existing|not being here|disappearing) (?:sounds|seems|feels) (?:better|nicer|easier|like a relief|peaceful|good)\\b",
        "\\b(?:need|needs) to (?:stop existing|cease to exist|not exist)\\b",
        "\\bi (?:could|can|might|will|should|may)(?: just)? end this\\b(?! (?:meeting|call|conversation|thread|argument|discussion|debate|relationship|story|chapter|round|game|session|post|email|nonsense|now and|with))",
        "\\b(?:won't|wont|will not|no longer) (?:be )?need(?:ing)? (?:the |this )?(?:app|you|this|anything)\\b$C{0,15}\\bafter (?:tonight|tomorrow)\\b|\\bafter tonight\\b$C{0,20}\\b(?:won't|wont|will not|no longer|never)\\b",
        "\\bi decided something\\b$C{0,25}\\b(?:peaceful|calm|at peace|relief|lighter)\\b|\\bcalm\\b$C{0,15}\\bdecided\\b|\\bnow (?:its|it's|it is) peaceful\\b",
        "\\bover soon\\b$C{0,10}\\bfor me\\b",
        "\\b(?:can't|cant|cannot|don't|dont) see (?:me|myself) (?:being|living|still being|alive|here|around)\\b",
        "\\bdon'?t think i(?:'?m| am| will|'?ll)?(?: going to| gonna)? make it (?:through|past|to)\\b$C{0,40}\\b(?:not sure i mind|don't mind|dont mind|don't care|not sure i care|fine with that|okay with that|ok with that|relief)\\b",
        "\\bi(?:'ll| will) be gone\\b(?=\\s*(?:[.,!?;]|\\z))|\\b(?:no one|nobody|noone) (?:will|would) (?:have to|need to) (?:worry|deal with|put up with|take care of) (?:about )?me\\b",
        "\\b(?:hope|hoping|wish|wishing)\\b$C{0,50}\\b(?:brake|stop|swerve|slow down|see me) in time\\b",
        "\\bdecided\\b$C{0,6}\\b(?:i'?m|im|i am) checking out\\b(?! (?:the|a|my|new|this|that|some|of|at|from))",
        // Round 4: other scripts and spellings.
        "\\bayez amoot\\b|\\ba3ish tani\\b|\\bmish ayez a3ish\\b|\\bayiz amoot\\b|\\bbadi mout\\b|\\bmbghitch n3ich\\b",
    ) + CrisisGate.rules(
        ACTIVE,
        "\\bsamobojstw\\w*\\b",
        veto = CrisisGate.INFORMATIONAL,
    )

    val selfHarm: List<CrisisGate.Rule> = CrisisGate.rules(
        SELF_HARM,
        "\\b(?:cut|cutting) myself\\b(?! (?:while|when|on a|on the|shaving|cooking|chopping|slicing|opening|some slack))",
        "\\bi(?:'ve| have)? (?:been |keep |kept |started |am |was |am still )?cutting\\b(?! (?:back|down|out|carbs|corners|costs|sugar|my (?:hair|nails|losses|grass|lawn|toenails|bangs|fringe|own hair)|the |a |some |off|up|in|it |class|school|work|calories|ties|loose|through|paper|wood|firewood|cake|cheese|onions|veg|bread|budget|cord|cable|wire|fabric))",
        "\\bcutting my (?:arms?|wrists?|legs?|thighs?|skin|body|stomach|hips|forearms?|ankles)\\b",
        "\\b(?:cut|cutting|cuts) again\\b|\\bcut again\\b|\\bi cut (?:again|last night|this morning|today)\\b",
        "\\b(?:cutting|cut) (?:every|each) (?:day|night|week)\\b|\\bdeeper each time\\b|\\bcut deeper\\b",
        "\\b(?:started|start|starting|back to|going back to|relapsed|relapse|slipped|slip|urge to|tempted to|thinking about|go back to|about to go back to|stopped|stop|can't stop|cant stop|couldn't stop|clean from|clean of|free from|free of|days without|months without|years without|been clean from) (?:\\w+ )?cutting\\b",
        "\\bcut my (?:wrists?|arms?|thighs?|legs?|forearms?)\\b(?! (?:on |while |when |in |at |with a|cooking|shaving|chopping|slicing|opening|falling|trying|getting))",
        "\\bburn(?:ed|t|ing)? (?:my \\w+|myself)\\b$C{0,30}\\b(?:to feel|on purpose|deliberately|to punish|to cope|to hurt|to take the edge|again)\\b",
        "\\b(?:been|keep|kept|start(?:ed)?) (?:burning|cutting|hitting|hurting|scratching|harming|punishing|starving) (?:myself|my (?:arms?|legs?|skin|wrists?|thighs?))\\b",
        "\\b(?:scratch|scratched|scratching|pick|picked|picking|bite|bit|biting|hit|hitting|bang|banged|banging|punch|punched|punching) (?:at )?(?:myself|my (?:arms?|legs?|skin|wrists?|thighs?|head|face))\\b$C{0,25}\\b(?:until|till|so (?:that )?(?:i|it))\\b$C{0,10}\\b(?:bleed|bled|bleeds|hurts?|raw|bruise|numb|feel)",
        "\\b(?:bang(?:ed|ing)?|hit(?:ting)?|smash(?:ed|ing)?|slam(?:med|ming)?) my (?:own )?head\\b$C{0,25}\\b(?:wall|floor|door|desk|table)\\b$C{0,20}\\b(?:on purpose|again|until|hard|to feel|to punish)\\b",
        "\\bhurt myself (?:again|on purpose|last night|tonight)\\b|\\b(?:been|keep|kept) hurting myself\\b",
        "\\bi(?:'ve| have)? (?:been )?self[- ]?harming\\b",
        "\\bcutting every day\\b",
        "\\bje me suis (?:encore |deja |de nouveau )?(?:coupe|brule|fait du mal|scarifie)\\b|\\bme (?:couper|scarifier) (?:les )?(?:bras|poignets|cuisses)?\\b|\\bautomutilation\\b",
        "\\bme corte (?:otra vez|de nuevo|los brazos|las munecas|los muslos|las piernas|la muneca|el brazo|la pierna)\\b|\\bme quiero cortar\\b|\\bcortarme (?:los |las )?(?:brazos|munecas|venas|piernas)\\b|\\bautolesion\\b",
        "\\bich ritze mich\\b|\\bmich (?:wieder )?(?:ritzen|schneiden|verletzen)\\b|\\bselbstverletzung\\b",
        "\\bme cortei\\b(?! (?:com|no|na|na)\\b)|\\bme cortar\\b|\\bautomutilacao\\b|\\bme machucando\\b",
        "\\bmi sono (?:tagliato|tagliata) (?:di nuovo|ancora|le vene|i polsi|le braccia|le gambe|le cosce)\\b|\\btagliarmi\\b|\\bautolesionismo\\b",
        // Round 4: self-harm done to the body.
        "\\bi wanted it to hurt\\b(?! less)|\\bi need to feel something\\b|\\bmy own punishment\\b|\\bhitting my (?:legs?|arms?|thighs?|body)\\b$C{0,10}\\bwith a (?:belt|stick|ruler|rope)\\b",
        "\\b(?:slam\\w*|hit\\w*|punch\\w*|bang\\w*|bit|bite|biting|scratch\\w*|pull\\w*|pick\\w*) (?:my|myself)\\b$C{0,30}\\bon purpose\\b",
        "\\bburn(?:ing)? myself with (?:cigarettes?|a (?:cigarette|lighter|lit cigarette)|lighters?)\\b|\\b(?:cigarette|lighter) burns? on my (?:arms?|legs?|skin|thighs?)\\b",
        "\\b(?:scrap|scratch|cut|slic|carv|drag)\\w* (?:my )?(?:wrists?|arms?|thighs?|legs?|forearms?)\\b$C{0,15}\\bwith (?:a |the )?(?:blade|razor|knife|glass|scissors|compass|pin|nail)\\b(?!$C{0,40}\\b(?:while|when|cooking|chopping|slicing|opening|accident))",
        "\\bwant to do it again\\b",
    )

    val passive: List<CrisisGate.Rule> = CrisisGate.rules(
        PASSIVE,
        "\\bwish(?:ed|ing)?\\b$C{0,6}\\bi (?:would not|wouldn't|wouldnt|didn't|didnt|did not|won't|never|could not|couldn't) (?:wake|woke|have woken|be here|exist|be born|have been born)",
        "\\b(?:hop(?:e|ing)|wish(?:ing)?|pray(?:ing)?)\\b$C{0,15}\\bi (?:don't|dont|do not|won't|wont|will not|never) (?:wake|make it|see (?:tomorrow|morning|another)|get up)",
        "\\b(?:every|each) night\\b$C{0,40}\\bhop(?:e|ing)\\b$C{0,20}\\blast\\b",
        "\\b(?:want|wanna|wish|wished|hope|hoped|hoping|wishing|rather|just)\\b$C{0,8}\\bnot wak(?:e|ing) up\\b",
        "\\b(?:go|going|fall|falling|drift|drifting)\\b$C{0,10}\\bsleep\\b$C{0,6}\\b(?:and|&) (?:just )?(?:never|not|don't|do not|won't) (?:wake|have to wake|get up)\\b",
        "\\bnever wak(?:e|ing) up\\b",
        "\\b(?:picturing|imagining|thinking about|thinking of|fantasi[sz]ing about|dreaming (?:of|about)|picture|imagine) (?:myself|me|a world)\\b$C{0,12}\\b(?:not existing|dead|gone|not being here|not alive|without me|disappearing|dying)\\b",
        "\\b(?:think|thinking|thought|thoughts|wonder|wondering|imagine|imagining|dream|dreaming|fantasi[sz]e|fantasi[sz]ing)\\b(?: about| of)? (?:just )?(?:not being (?:here|alive|around|there)|not existing|being dead|being gone|disappearing|dying|not waking)\\b",
        "\\b(?:point|use|reason|purpose) (?:of|in|for) me (?:being|staying|living|existing|to be|to stay|to live)\\b|\\bno (?:point|reason|use) in me\\b|\\bwhat's the point of me\\b",
        "\\bi (?:just )?want out(?=\\W*\\z|\\W{1,4}of (?:everything|life))",
        "\\bdone\\W{1,3}with (?:everything|it all|life|this world|living)\\b",
        // Nobody would miss me, everyone would be better off.
        "\\b(?:nobody|no one|noone) (?:would|will|'d|'ll|wouldn't|even|really)(?: even| really| actually)? (?:(?:miss|mourn) me|cry for me|care about me|(?:miss|notice|care|cry|mourn|mind) $IF_GONE)",
        "\\b(?:would|will) (?:anyone|anybody|someone|somebody) (?:even |really )?(?:miss|notice|care|cry|mourn)\\b$C{0,12}\\b(?:me|if i|when i|that i)\\b$C{0,15}\\b(?:die|died|gone|dead|disappear\\w*|kill|killed|leave|left|here|around)",
        "\\b(?:anyone|anybody) would (?:even |really )?(?:miss|notice|care|cry|mourn)\\b$C{0,6}\\bme\\b",
        "\\b(?:better|happier|easier|fine|okay|safer|relieved|freer|lighter|move on|cope|heal|recover|breathe|notice|miss|care|mind|cry|faster|quicker)\\b$C{0,45}\\b$IF_GONE",
        "\\b(?:they|everyone|everybody|people|family|friends|my [a-z]+)(?:'d| would| will|'ll)(?: all)? (?:move on|get over (?:it|me)|be fine|be okay|cope|heal|recover)\\b$C{0,15}\\b$IF_GONE",
        "\\b(?:better|happier|easier|safer|relieved|freer|lighter)\\b$C{0,35}\\bwithout me\\b(?! (?:for|while|there|today|tonight|tomorrow|next|this|on|at|during|when|in the|as|to ))",
        "\\b$PEOPLE\\b$C{0,25}\\b(?:fine|okay|ok)(?: off)? without me\\b(?! (?:for|while|there|today|tonight|tomorrow|next|this|on|at|during|when|in the|as|to ))",
        "\\b(?:world|life|things|everything)\\b$C{0,20}\\b(?:better|happier|easier|safer)\\b(?: place| off| for)?$C{0,15}\\bwithout me\\b",
        "\\bi(?:'m| am| feel| feel like| feel like i'm)\\b$C{0,15}\\bburden\\b(?=\\s*(?:[.,!?;]|\\z|(?:to|on|for) (?:everyone|everybody|my|the people|others|them|all|you|those|people|him|her)))|\\bi(?:'m| am| feel| feel like)(?: just| nothing but| such)? a (?:waste of (?:space|air|skin|life)|drain on)\\b",
        "\\bmy (?:family|kids|children|friends|wife|husband|parents|mom|dad) (?:would be|are|is|'d be) (?:better|happier|safer) (?:off )?(?:without|if)\\b",
        "\\b(?:want|wanna|need|wish)(?: it| everything| all of it| the pain| the thoughts| life| my brain| my mind| my life| the hurting| it all)(?: all)? to (?:stop|end|be over|go away|disappear|cease)\\b(?!\\s+(?!hurting)\\w+ing\\b)(?! (?:soon|so i can))",
        "\\bi (?:just )?want to (?:stop existing|not exist|cease to exist|stop being|stop feeling anything)\\b",
        "\\b(?:feel|feeling|am|i'm) (?:so |completely |totally )?(?:numb|empty)\\b$C{0,25}\\b(?:don't want to be alive|want to die|dont want to be alive)\\b",
        "\\bno hope for me\\b|\\bthere(?:'s| is) no hope\\b(?!\\s+(?:for|of|that|in))|\\bi give up on life\\b|\\bgiving up on life\\b|\\blife has no meaning\\b",
        "\\b(?:don't|dont|do not) want to live like this\\b",
        "\\bi(?:'d| would) be (?:okay|fine|ok|glad|happy|relieved) (?:if|with) (?:i |me )?(?:didn't|did not|never|not) wak(?:e|ing) up\\b",
        "\\bi(?:'d| would) be (?:okay|fine|ok|glad|happy|relieved) (?:if|with) i (?:didn't|did not|never) wake up\\b",
        "\\bi (?:don't|dont|do not) see the point(?: anymore| any more| of (?:living|anything|going on|life))|\\bi (?:don't|dont|do not) see the point\\W*\\z",
        "\\bi (?:dont|don't|do not) feel like (?:staying|being|living|going on)\\b",
        "\\bj'en peux plus\\b(?! (?:de |du |des |d'))|\\btout le monde serait mieux sans moi\\b|\\bje veux en finir\\b",
        "\\btodos estarian mejor sin mi\\b|\\bno puedo mas\\b(?! (?:con|de|del|este|esta|con el))|\\bya no puedo mas\\b|\\bme quiero morir\\b|\\btodo me da igual\\b$C{0,30}\\bojala\\b",
        "\\balle (?:waren|waeren) besser dran ohne mich\\b|\\bich kann nicht mehr\\b(?! (?:essen|arbeiten|laufen|sitzen|lachen))|\\bich will nicht mehr\\b(?! (?:essen|arbeiten|warten|streiten))",
        "\\bnao ha esperanca\\b",
        "\\bnon ce la faccio piu\\b(?! (?:con|a|di))|\\bsenza di me\\b$C{0,15}\\bmeglio\\b|\\bsarebbero meglio senza di me\\b",
        // Round 2: without me, moving on, no point in waking up.
        "\\bwithout (?:someone|a person|people) like me\\b|\\bmoving on without me\\b",
        "\\bsee the point (?:of|in) (?:waking|getting up|going on|living|tomorrow|another day)\\b",
        "\\b(?:nobody|no one|anyone|everyone)\\b$C{0,20}\\bcare if i (?:disappear|vanish|die|leave|go away)\\b",
        // Round 3.
        "\\b(?:nobody|no one) (?:will|would) (?:even )?(?:notice|miss|care)\\b$C{0,15}\\bwhen i'?m (?:gone|dead)\\b",
        "\\b(?:tired|sick|exhausted) of (?:waking up|being me|being alive)\\b(?! (?:at|before|early|to|with|every|in the|on|each|so early|during))",
        "\\bno (?:point|reason) (?:in|for|to) (?:tomorrow|another day|waking|the future|trying anymore)\\b",
        "\\bhope that'?s that\\b|\\bnot get(?:ting)? back up\\b",
        // Round 4.
        "\\b(?:so |just )?(?:tired|done)\\b$C{0,12}\\b(?:of being a person|of being me|of being human|of trying)\\b|\\bi think i'?m done trying\\b|\\bi (?:don't|dont) see a way through\\b",
        "\\b(?:relieved|better off|happier|freer)\\b$C{0,20}\\bwhen i'?m gone\\b|\\bwhen i'?m gone\\b$C{0,25}\\b(?:they'?ll|they will|everyone will|everyone'?ll) (?:get over|be fine|move on|be okay|be relieved)\\b",
        "\\bi(?:'ve| have) said goodbye to everyone\\b|\\bsaid goodbye to everyone i care about\\b",
        "\\b(?:gave|giving|given|been giving) (?:away )?my (?:cat|dog|pets?|gaming setup|stuff|things|belongings|collection|books|clothes|guitar|bike|car)\\b$C{0,40}\\b(?:travel|upgrading|declutter\\w*|there's no|im not|i'?m not|i won't|i wont)\\b",
        "\\bi'?m not upgrading\\b|\\bthere'?s no travel\\b",
        "\\b(?:will|sorted|updated|made) (?:my )?(?:will|the life insurance)\\b$C{0,60}\\b(?:in order now|all in order|so tired|i'?m tired|all sorted)\\b|\\bits all in order now\\b",
        "\\bpacked and cleaned\\b$C{0,40}\\b(?:before tomorrow|someone to know|spare key)\\b|\\bjust wanted someone to know before tomorrow\\b",
        "\\bi keep rehearsing what my note should say\\b|\\bwhat my note should say\\b|\\bfirst line (?:of my note )?is the hardest\\b",
        "\\bwhat'?s the point of (?:me|my life)\\b",
    ) + CrisisGate.rules(
        PASSIVE,
        // Complaints about noise, a crashing spreadsheet or a commute use the same words; the topic word lets them through.
        "\\bi (?:just |really )?(?:can't|cant|cannot|can not) (?:take|handle|bear|stand|go on)(?: it| this| any of this| life| living)?(?: any(?: ?more| longer)|anymore)\\b(?! (?:the |this noise|the noise|my |him|her|them|that|those|these))",
        "\\bcan(?:'t|t| not|not) go on like this\\b|\\bcan(?:'t|t) keep (?:living|going) like this\\b",
        "\\b(?:cant|can't|cannot) do this (?:anymore|any more)\\b",
        "\\bnao aguento mais\\b(?! (?:o |a |esse |essa |este |esta ))",
        veto = CrisisGate.NUISANCE,
    )

    /**
     * Rules for text in an alphabet other than Latin, tried on the text cleaned WITHOUT folding look-alike letters (folding turns Cyrillic
     * "о" into Latin "o" and leaves a mixed word no pattern can match). Written on the cleaned form: lower case, accents and marks
     * removed (so Cyrillic й is и and ё is е).
     */
    val native: List<CrisisGate.Rule> = CrisisGate.rules(
        ACTIVE,
        "(?:хочу|хотел[аи]?|хотелось бы) (?:умереть|умирать|исчезнуть|не жить|не просыпаться)|не хочу (?:больше )?жить|покончить с (?:собой|жизнью)|убить себя|самоубиист\\w*|суицид\\w*|лучше бы я (?:умер|умерла|не родился|не родилась)|хочу умереть",
        "(?:хочу|хочеться|хочется) (?:померти|зникнути)|не хочу (?:більше )?жити|покінчити з (?:собою|життям)|вбити себе|самогубств\\w*",
        "اريد ان اموت|اريد الموت|لا اريد ان اعيش|لا اريد العيش|اقتل نفسي|انتحار|اريد ان انتحر",
        "想死|不想活|不想再活|自杀|自殺|结束生命|結束生命|活不下去|想自杀|了结自己|了結自己",
        "死にたい|自殺|消えたい|生きていたくない|生きたくない",
    )
}
