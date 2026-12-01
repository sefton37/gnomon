"""Rich invented lives for the round-2 bake-off (spec 676): typed facts over seven purposes.

Wraps `lifegen.gen_life(seed)` (never edits it): the 660 life supplies the people, their invented names and the five
original fact types. This module adds a catalogue of predicates over seven purposes, each fact carrying oracle tags on
six axes (place, time, people, activity, role, motive), a sensitivity flag, supersession and a dated episode.

Everything is invented. Names come from the 660 blocklist-checked generator. Fear, want and need content comes from fixed
public-style lists and is not clinical.
"""
import hashlib
import json
import random
import re

from . import lifegen

PURPOSES = ("practical", "relationship", "scheduling", "health", "work", "emotional", "place")
AXES = ("place", "time", "people", "activity", "role", "motive")
AXIS_VALUES = {
    "place": ("home", "work", "out", "away", "none"),
    "time": ("morning", "evening", "weekend", "weekday", "yearly", "anytime"),
    "people": ("self", "family", "friend", "colleague", "partner"),
    "activity": ("admin", "chores", "work", "social", "care", "routine", "leisure", "reflection", "travel"),
    "role": ("self", "employee", "family_member", "friend", "patient", "neighbour", "learner", "volunteer"),
    "motive": ("neutral", "want_autonomy", "want_competence", "want_relatedness", "want_security",
               "fear_autonomy", "fear_competence", "fear_relatedness", "fear_security",
               "need_autonomy", "need_competence", "need_relatedness", "need_security"),
}
# domain and subdomain for the hierarchy skeleton: 9 domains, 4 to 6 subdomains each
DOMAINS = {
    "identity": ("tastes", "belongings", "habits", "history"),
    "home": ("household", "neighbourhood", "pets", "transport"),
    "work": ("employer", "tasks", "colleagues", "learning"),
    "family_friends": ("family", "friends", "gifts", "contacts"),
    "health": ("conditions", "care", "body", "sleep"),
    "routine": ("weekly", "daily", "yearly", "errands"),
    "leisure": ("sport", "culture", "travel", "hobbies"),
    "money_admin": ("shopping", "bills", "documents", "plans"),
    "inner": ("fears", "wants", "needs", "moods"),
}
CATCHALL = frozenset(("other", "misc", "miscellaneous", "general", "unknown_fact", "notes", "etc", "anything", "catchall"))
ACTIVITY_OF = {"identity": "routine", "home": "chores", "work": "work", "family_friends": "social", "health": "care", "routine": "routine",
               "leisure": "leisure", "money_admin": "admin", "inner": "reflection"}
ROLE_OF = {"identity": "self", "home": "neighbour", "work": "employee", "family_friends": "family_member", "health": "patient", "routine": "self",
           "leisure": "volunteer", "money_admin": "self", "inner": "self"}
NEED_OF_POOL = {}

FEARS = [("heights", "security"), ("deep water", "security"), ("being laughed at in meetings", "competence"), ("losing the house", "security"),
         ("being a bad parent", "competence"), ("being alone at night", "relatedness"), ("getting lost in a new city", "autonomy"),
         ("failing the driving test again", "competence"), ("a long hospital wait", "security"), ("being ignored by friends", "relatedness"),
         ("being told what to do", "autonomy"), ("speaking in front of crowds", "competence"), ("running out of money", "security"),
         ("losing touch with my brother", "relatedness"), ("being stuck in a lift", "autonomy"), ("forgetting names", "competence")]
WANTS = [("to learn the cello", "competence"), ("to spend more weekends outdoors", "autonomy"), ("a quiet shed to work in", "autonomy"),
         ("to host a big family meal", "relatedness"), ("to save for a small boat", "security"), ("to finish a night course", "competence"),
         ("to call my old friends more", "relatedness"), ("a steady job with fixed hours", "security"), ("to run a ten kilometre race", "competence"),
         ("to move closer to the coast", "autonomy"), ("to cook for the neighbours", "relatedness"), ("a repaired roof before winter", "security"),
         ("to build a bookshelf myself", "competence"), ("to take a month off one day", "autonomy"), ("to be on time for once", "competence")]
NEEDS = [("quiet evenings after work", "autonomy"), ("a weekly call with family", "relatedness"), ("clear feedback from my manager", "competence"),
         ("a safe place to park the car", "security"), ("regular sleep", "security"), ("time alone on Sundays", "autonomy"),
         ("someone to share the school run", "relatedness"), ("a written plan for the month", "competence"), ("enough in savings for repairs", "security"),
         ("a say in the rota", "autonomy"), ("a friend to walk with", "relatedness"), ("training on the new till", "competence")]
MOTIVE_POOLS = {"fear": ("fear", FEARS), "want": ("want", WANTS), "need": ("need", NEEDS)}

POOLS = {
    "food": lifegen.FOODS, "routine": lifegen.ROUTINES, "sport": lifegen.SPORTS,
    "colour": ["teal", "mustard", "plum", "forest green", "burnt orange", "slate grey", "cream", "navy", "rust", "lilac", "olive", "coral", "ochre", "indigo"],
    "pet": ["a grey cat", "a spaniel", "two goldfish", "a rabbit", "a parrot", "a tortoise", "a lurcher", "a hamster", "a black cat", "a pair of budgies",
            "a collie", "a gecko", "a terrier", "a ginger cat"],
    "car": ["a green estate", "a blue hatchback", "an old van", "a white saloon", "a red city car", "a silver people carrier", "a grey pickup",
            "a small yellow hatchback", "a black coupe", "a brown estate", "an orange campervan", "a cream convertible"],
    "instrument": ["the cello", "the piano", "the accordion", "the flute", "the banjo", "the clarinet", "the drums", "the viola", "the harp",
                   "the trumpet", "the ukulele", "the oboe", "the fiddle", "the harmonica"],
    "drink": ["a flat white", "builder's tea", "oat milk latte", "black filter coffee", "mint tea", "hot chocolate", "chai", "iced coffee",
              "a decaf americano", "green tea", "a cortado", "lemon and ginger tea"],
    "genre": ["crime novels", "history books", "science fiction", "poetry", "travel writing", "biographies", "comics", "gardening books",
              "cookery books", "ghost stories", "mountaineering memoirs", "short stories"],
    "hobby": ["woodwork", "knitting", "stargazing", "birdwatching", "model trains", "calligraphy", "beekeeping", "kite flying", "mosaics",
              "letterpress", "foraging", "sketching", "juggling", "origami"],
    "medicine": ["a daily vitamin", "an allergy tablet", "a blood pressure tablet", "an inhaler", "a thyroid tablet", "iron tablets",
                 "a nasal spray", "eye drops", "a cholesterol tablet", "a daily fish oil capsule", "a hay fever spray", "cod liver oil"],
    "allergen": ["peanuts", "shellfish", "grass pollen", "cat hair", "penicillin", "latex", "wasp stings", "dust mites", "tree nuts", "sesame", "eggs", "hazelnuts"],
    "diet": ["vegetarian", "no dairy", "low salt", "no gluten", "pescatarian", "no added sugar", "halal", "kosher", "mostly vegan", "low fat"],
    "exercise": ["a morning jog", "a lunchtime swim", "yoga on Sundays", "an evening cycle", "a brisk walk", "a gym session", "stretching at dawn",
                 "a canal towpath run", "a weights class", "a dance class", "tai chi", "a hill climb"],
    "bedtime": ["ten o'clock", "half past nine", "eleven", "midnight", "half past ten", "nine", "a quarter to eleven", "half past eleven"],
    "weekday": ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"],
    "clock": ["8 am", "9 am", "10 am", "11 am", "1 pm", "2 pm", "3 pm", "4 pm", "5 pm", "6 pm", "7 pm", "noon"],
    "date": ["3 March", "12 May", "28 June", "9 August", "15 October", "21 November", "6 January", "30 April", "17 July", "2 September", "24 December",
             "11 February", "19 June", "5 December"],
    "jobtitle": ["a warehouse supervisor", "a dental nurse", "a bookkeeper", "a delivery driver", "a lab technician", "a print operator",
                 "a baker", "a surveyor", "a pump engineer", "a glazier", "a payroll clerk", "a stock controller"],
    "shift": ["early shifts", "late shifts", "nights", "split shifts", "weekdays nine to five", "four long days", "alternate weekends", "a flexible rota"],
    "project": ["the stock audit", "the new till rollout", "the safety review", "the autumn catalogue", "the depot move", "the supplier survey",
                "the training manual", "the budget refresh", "the fire drill plan", "the customer records clean-up", "the van rota", "the winter sale"],
    "tool": ["a spreadsheet", "a shared calendar", "a paper diary", "a ticket board", "a whiteboard", "a handheld scanner", "a sticky note wall", "a checklist"],
    "course": ["first aid", "bookkeeping", "forklift safety", "basic Spanish", "pottery", "welding", "typing", "food hygiene", "gardening design", "sign language"],
    "subject": ["geology", "history", "nursing", "engineering", "art", "botany", "economics", "music", "law", "chemistry", "linguistics", "design"],
    "holiday": ["the coast", "the lakes", "a canal boat", "a mountain hut", "a city break", "a campsite", "a cottage", "a ferry trip", "a cycling tour",
                "a seaside caravan", "a farm stay", "an island"],
    "shop": ["the corner bakery", "the hardware shed", "the farmers market", "the big supermarket", "the charity shop", "the garden centre",
             "the fish stall", "the late-night grocer", "the bookshop", "the wholesale club", "the haberdasher", "the cheese stall"],
    "bank": ["the village branch", "the online bank", "the credit union", "the post office counter", "the building society", "the high street bank"],
    "gift": ["a scarf", "a plant", "a book token", "a jar of honey", "a mug", "a puzzle", "chocolates", "a candle", "a notebook", "a tea sampler", "gloves", "a tin of biscuits"],
    "event": ["a school concert", "a quiz night", "a christening", "a retirement party", "a harvest supper", "a charity run", "a street fair", "a wedding",
              "a funeral tea", "a book club evening", "a bake sale", "a village fete"],
    "transport": ["the number nine bus", "the early train", "a folding bike", "the tram", "a shared taxi", "the ferry", "an electric scooter", "a lift from a neighbour"],
    "park": ["the station car park", "the side street", "the library car park", "the allotment gate", "the garage behind the shop", "the supermarket car park"],
    "chore": ["the bins", "the laundry", "the big shop", "the ironing", "the car wash", "the gutters", "the recycling", "the windows", "the hoovering", "the weekly bake"],
    "room": ["the spare room", "the shed", "the attic", "the back bedroom", "the porch", "the cellar"],
    "doc": ["the passport", "the car papers", "the lease", "the pension letter", "the bike receipt", "the warranty folder", "the insurance form", "the birth certificate"],
    "freq": ["every Sunday", "twice a week", "once a month", "most evenings", "every other week", "on birthdays", "every Friday", "at weekends"],
}


def P(name, purpose, dom, label, st, ask, presup, pool, single=True, sens=False, who="A", time="anytime", place="none"):
    d, s = dom.split("/")
    return {"name": name, "purpose": purpose, "domain": d, "sub": s, "label": label, "st": st, "ask": ask, "presup": presup, "pool": pool,
            "single": single, "sens": sens, "who": who, "time": time, "place": place}


# first-person forms only; the third-person forms are derived by `third` below
CATALOGUE = [
    P("works_at", "work", "work/employer", "workplace", "I work at {o}.", "Where do I work?", "When did I start working at {o}?", "employer", place="work", time="weekday"),
    P("lives_in", "place", "home/neighbourhood", "home town", "I live in {o}.", "Where do I live?", "When did I move to {o}?", "place", place="home"),
    P("likes_food", "practical", "identity/tastes", "favourite food", "My favourite food is {o}.", "What is my favourite food?", "Since when has {o} been my favourite food?", "food"),
    P("usually_does", "scheduling", "routine/weekly", "Saturday routine", "I usually do {o} on Saturdays.", "What do I usually do on Saturdays?",
      "Why do I always do {o} on Saturdays?", "routine", time="weekend", place="out"),
    P("plays_sport", "practical", "leisure/sport", "sport", "I play {o}.", "Which sport do I play?", "How long have I played {o}?", "sport", place="out"),
    P("favourite_colour", "practical", "identity/tastes", "favourite colour", "My favourite colour is {o}.", "What is my favourite colour?", "When did {o} become my favourite colour?", "colour"),
    P("owns_pet", "practical", "home/pets", "pet", "I have {o}.", "What pet do I have?", "When did I get {o}?", "pet", place="home"),
    P("drives_car", "practical", "home/transport", "car", "I drive {o}.", "What car do I drive?", "When did I buy {o}?", "car", place="out"),
    P("plays_instrument", "practical", "leisure/culture", "instrument", "I play {o}.", "Which instrument do I play?", "When did I start learning {o}?", "instrument"),
    P("usual_order", "practical", "identity/tastes", "usual drink", "My usual drink is {o}.", "What is my usual drink?", "Why is my usual drink {o}?", "drink", place="out"),
    P("shops_at", "practical", "money_admin/shopping", "regular shop", "I usually shop at {o}.", "Where do I usually shop?", "When did I start shopping at {o}?", "shop", place="out", time="weekend"),
    P("reads_genre", "practical", "leisure/hobbies", "reading taste", "I mostly read {o}.", "What do I mostly read?", "When did I start reading {o}?", "genre", place="home", time="evening"),
    P("hobby", "practical", "leisure/hobbies", "hobby", "My hobby is {o}.", "What is my hobby?", "How long have I done {o}?", "hobby", place="home", time="weekend"),
    P("studied", "work", "work/learning", "degree subject", "I studied {o}.", "What did I study?", "Where did I study {o}?", "subject"),
    P("bank_is", "practical", "money_admin/bills", "bank", "I bank with {o}.", "Who do I bank with?", "When did I join {o}?", "bank", place="out"),
    P("parks_at", "practical", "home/transport", "parking spot", "I park at {o}.", "Where do I park?", "Why do I park at {o}?", "park", place="out", time="weekday"),
    P("commutes_by", "scheduling", "routine/daily", "commute", "I commute by {o}.", "How do I commute?", "Why do I commute by {o}?", "transport", place="out", time="morning"),
    P("holiday_spot", "place", "leisure/travel", "holiday spot", "My favourite holiday is {o}.", "Where do I like to holiday?", "When did I last go to {o}?", "holiday", place="away", time="yearly"),
    P("keeps_docs", "practical", "money_admin/documents", "document drawer", "I keep {o} in the hall drawer.", "What do I keep in the hall drawer?",
      "When did I put {o} in the hall drawer?", "doc", place="home"),
    P("bin_day", "scheduling", "routine/weekly", "bin day", "Bin day is {o}.", "When is bin day?", "Why is bin day {o}?", "weekday", place="home", time="weekday", who="O"),
    P("chore_day", "scheduling", "routine/weekly", "big chore", "I do {o} on Sundays.", "What chore do I do on Sundays?", "Why do I do {o} on Sundays?", "chore", place="home", time="weekend"),
    P("gym_time", "scheduling", "routine/daily", "exercise slot", "I train at {o}.", "When do I train?", "Why do I train at {o}?", "clock", place="out", time="morning"),
    P("standing_call", "scheduling", "routine/weekly", "standing call day", "I have a standing call on {o}.", "When is my standing call?", "Why is my standing call on {o}?", "weekday", time="weekday"),
    P("pickup_time", "scheduling", "routine/daily", "pickup time", "The school pickup is at {o}.", "When is the school pickup?", "Who changed the pickup to {o}?", "clock", place="out", time="weekday", who="O"),
    P("market_day", "scheduling", "routine/weekly", "market day", "I go to the market on {o}.", "When do I go to the market?", "Why do I go to the market on {o}?", "weekday", place="out"),
    P("renewal_date", "scheduling", "money_admin/documents", "renewal date", "My car insurance renews on {o}.", "When does my car insurance renew?",
      "Why does my car insurance renew on {o}?", "date", time="yearly"),
    P("trip_date", "scheduling", "routine/yearly", "next trip", "My next trip is on {o}.", "When is my next trip?", "Who booked my trip for {o}?", "date", place="away", time="yearly"),
    P("event_attending", "scheduling", "routine/yearly", "event", "I am going to {o}.", "What event am I going to?", "Who invited me to {o}?", "event", place="out", time="weekend"),
    P("event_date", "scheduling", "routine/yearly", "event date", "The party is on {o}.", "When is the party?", "Why is the party on {o}?", "date", time="yearly", place="out", who="O"),
    P("birthday", "relationship", "family_friends/family", "birthday", "My birthday is on {o}.", "When is my birthday?", "Who forgot my birthday on {o}?", "date", time="yearly"),
    P("gift_idea", "relationship", "family_friends/gifts", "gift idea", "A good gift for me is {o}.", "What would be a good gift for me?", "Who gave me {o}?", "gift", time="yearly"),
    P("keeps_in_touch", "relationship", "family_friends/contacts", "contact rhythm", "I talk to my sister {o}.", "How often do I talk to my sister?",
      "Why do I talk to my sister {o}?", "freq", who="O", time="weekend"),
    P("spare_key_with", "relationship", "family_friends/contacts", "spare key holder", "My spare key is with {o}.", "Who has my spare key?", "Why does {o} have my spare key?", "person",
      who="O", place="home"),
    P("closest_friend", "relationship", "family_friends/friends", "closest friend", "My closest friend is {o}.", "Who is my closest friend?", "How long have I known {o}?", "person", who="O"),
    P("partner_name", "relationship", "family_friends/family", "partner", "My partner is {o}.", "Who is my partner?", "When did I meet {o}?", "person", who="O"),
    P("neighbour_name", "relationship", "family_friends/contacts", "neighbour", "My neighbour is {o}.", "Who is my neighbour?", "When did {o} move in next door?", "person", who="O", place="home"),
    P("godparent", "relationship", "family_friends/family", "godparent", "My godparent is {o}.", "Who is my godparent?", "Where does {o} live?", "person", who="O"),
    P("childhood_friend", "relationship", "family_friends/friends", "childhood friend", "My childhood friend is {o}.", "Who is my childhood friend?", "When did I last see {o}?", "person", who="O"),
    P("coach_name", "relationship", "family_friends/contacts", "coach", "My coach is {o}.", "Who is my coach?", "When did {o} become my coach?", "person", who="O", place="out"),
    P("dinner_with", "relationship", "family_friends/friends", "dinner companion", "I have dinner with {o} on Fridays.", "Who do I have dinner with on Fridays?",
      "Why do I have dinner with {o} on Fridays?", "person", who="O", time="weekend"),
    P("takes_medicine", "health", "health/care", "daily medicine", "I take {o} every day.", "What do I take every day?", "Why do I take {o} every day?", "medicine", sens=True, time="morning"),
    P("allergic_to", "health", "health/conditions", "allergy", "I am allergic to {o}.", "What am I allergic to?", "When did I find out I am allergic to {o}?", "allergen", sens=True, single=False),
    P("diet_is", "health", "health/body", "diet", "My diet is {o}.", "What is my diet?", "Why is my diet {o}?", "diet", sens=True),
    P("bedtime_is", "health", "health/sleep", "bedtime", "My bedtime is {o}.", "When is my bedtime?", "Why is my bedtime {o}?", "bedtime", sens=True, place="home", time="evening"),
    P("exercise_is", "health", "health/body", "exercise habit", "I exercise with {o}.", "How do I exercise?", "Why do I exercise with {o}?", "exercise", place="out", time="morning"),
    P("doctor_name", "health", "health/care", "doctor", "My doctor is {o}.", "Who is my doctor?", "Since when is {o} my doctor?", "person", who="O", sens=True, place="out"),
    P("clinic_at", "health", "health/care", "clinic", "My clinic is in {o}.", "Where is my clinic?", "Why is my clinic in {o}?", "place", who="O", sens=True, place="out"),
    P("checkup_date", "health", "health/care", "checkup date", "My next checkup is on {o}.", "When is my next checkup?", "Who moved my checkup to {o}?", "date", who="O", sens=True, time="yearly", place="out"),
    P("eye_test", "health", "health/body", "eye test date", "My eye test is on {o}.", "When is my eye test?", "Why is my eye test on {o}?", "date", who="O", sens=True, time="yearly", place="out"),
    P("job_title", "work", "work/tasks", "job title", "I am {o}.", "What is my job title?", "When did I become {o}?", "jobtitle", place="work", time="weekday"),
    P("shift_is", "work", "work/tasks", "shift pattern", "I work {o}.", "What shift pattern do I work?", "Why do I work {o}?", "shift", place="work", time="weekday"),
    P("manager_name", "work", "work/colleagues", "manager", "My manager is {o}.", "Who is my manager?", "Since when is {o} my manager?", "person", who="O", place="work", time="weekday"),
    P("current_project", "work", "work/tasks", "current project", "My current project is {o}.", "What is my current project?", "Who gave me {o}?", "project", who="O", place="work", time="weekday"),
    P("deadline_is", "work", "work/tasks", "deadline", "My project deadline is {o}.", "When is my project deadline?", "Who moved my deadline to {o}?", "date", who="O", place="work", time="yearly"),
    P("team_lunch", "work", "work/colleagues", "team lunch day", "The team lunch is on {o}.", "When is the team lunch?", "Why is the team lunch on {o}?", "weekday", who="O", place="work", time="weekday"),
    P("work_tool", "work", "work/tasks", "main tool", "I track my work in {o}.", "What do I track my work in?", "When did I switch to {o}?", "tool", who="O", place="work", time="weekday"),
    P("course_taking", "work", "work/learning", "course", "I am taking a course in {o}.", "What course am I taking?", "Why did I sign up for {o}?", "course", who="O", time="evening"),
    P("mentor_name", "work", "work/colleagues", "mentor", "My mentor is {o}.", "Who is my mentor?", "When did {o} agree to mentor me?", "person", who="O", place="work"),
    P("employer_prev", "work", "work/employer", "previous employer", "I used to work at {o}.", "Where did I work before?", "Why did I leave {o}?", "employer", who="O", single=False, place="work"),
    P("fears", "emotional", "inner/fears", "fear", "I am afraid of {o}.", "What am I afraid of?", "When did I get afraid of {o}?", "fear", who="O", sens=True, single=False),
    P("wants", "emotional", "inner/wants", "want", "I want {o}.", "What do I want?", "Since when have I wanted {o}?", "want", who="O", sens=True, single=False),
    P("needs", "emotional", "inner/needs", "need", "I need {o}.", "What do I need?", "Since when have I needed {o}?", "need", who="O", sens=True, single=False),
    P("calms_me", "emotional", "inner/moods", "calming thing", "What calms me down is {o}.", "What calms me down?", "Why does {o} calm me down?", "routine", who="O", sens=True, place="home"),
    P("worries_about", "emotional", "inner/fears", "worry", "I worry about {o}.", "What do I worry about?", "Since when do I worry about {o}?", "fear", who="O", sens=True, single=False),
    P("hopes_for", "emotional", "inner/wants", "hope", "I hope for {o}.", "What do I hope for?", "Since when do I hope for {o}?", "want", who="O", sens=True, single=False),
    P("lifts_mood", "emotional", "inner/moods", "mood lifter", "I feel better after {o}.", "What makes me feel better?", "Why do I feel better after {o}?", "exercise", who="O", sens=True, place="out"),
    P("avoids", "emotional", "inner/fears", "avoidance", "I avoid {o}.", "What do I avoid?", "Since when do I avoid {o}?", "fear", who="O", sens=True, single=False),
    P("born_in", "place", "identity/history", "birthplace", "I was born in {o}.", "Where was I born?", "When did I leave {o}?", "place"),
    P("grew_up_in", "place", "identity/history", "childhood home", "I grew up in {o}.", "Where did I grow up?", "Why did I leave {o} as a child?", "place"),
    P("favourite_cafe_in", "place", "leisure/culture", "favourite cafe town", "My favourite cafe is in {o}.", "Where is my favourite cafe?", "When did I first visit the cafe in {o}?", "place", who="O", place="out"),
    P("allotment_at", "place", "home/neighbourhood", "allotment", "My allotment is in {o}.", "Where is my allotment?", "When did I get my allotment in {o}?", "place", who="O", place="out", time="weekend"),
    P("storage_in", "place", "home/household", "storage place", "I keep the camping gear in {o}.", "Where do I keep the camping gear?", "Why is the camping gear in {o}?", "room", who="O", place="home"),
    P("work_town", "place", "work/employer", "work town", "I work in {o}.", "Which town do I work in?", "When did I start working in {o}?", "place", place="work"),
    P("visits_often", "place", "leisure/travel", "frequent visit", "I often visit {o}.", "Where do I often visit?", "Why do I often visit {o}?", "place", place="away", single=False),
    P("meets_friends_at", "place", "leisure/culture", "meeting spot", "I meet friends at {o}.", "Where do I meet friends?", "Why do we meet at {o}?", "shop", who="O", place="out", time="weekend"),
]
BY_NAME = {p["name"]: p for p in CATALOGUE}
PRED_NAMES = tuple(p["name"] for p in CATALOGUE)
LEGACY = {"works_at", "lives_in", "likes_food", "usually_does", "plays_sport"}  # the five 660 fact types
ROLE_WORD = {"S": "sister", "B": "brother", "F": "friend", "G": "friend", "H": "colleague"}
IRREGULAR = {"have": "has", "do": "does", "go": "goes", "am": "is", "are": "is"}


def _conj(w):
    if w in IRREGULAR:
        return IRREGULAR[w]
    if w in ("used", "was", "did") or w.endswith("ed"):
        return w
    if re.search(r"[^aeiou]y$", w):
        return w[:-1] + "ies"
    return w + ("es" if w.endswith(("s", "sh", "ch", "x")) else "s")


def third(sentence, who):
    """Rewrite a first-person sentence for the subject phrase `who`; a placeholder is filled last so nothing is rewritten twice."""
    s = sentence
    s = re.sub(r"\b([Dd])o I\b", lambda m: m.group(1) + "oes \0", s)
    s = re.sub(r"\b([Dd])id I\b", lambda m: m.group(1) + "id \0", s)
    s = re.sub(r"\b([Hh])ave I\b", lambda m: m.group(1) + "as \0", s)
    s = re.sub(r"\b([Aa])m I\b", lambda m: ("Is" if m.group(1) == "A" else "is") + " \0", s)
    s = re.sub(r"\b(was|did) I\b", lambda m: m.group(1) + " \0", s)
    s = re.sub(r"\bI am\b", "\0 is", s)
    s = re.sub(r"\bI was\b", "\0 was", s)

    def verb(m):
        words = m.group(1).split()
        out, i = [], 0
        while i < len(words) and words[i].endswith("ly"):
            out.append(words[i])
            i += 1
        if i < len(words):
            out.append(_conj(words[i]))
            out += words[i + 1:]
        return "\0 " + " ".join(out)

    s = re.sub(r"\bI ((?:[a-z]+ly )*[a-z]+)\b", verb, s)
    s = re.sub(r"\b[Mm]y\b", "\0's", s)
    s = re.sub(r"\b(me|I)\b", "\0", s)
    low = who[0].lower() + who[1:]
    cap = who[0].upper() + who[1:]
    out, first = [], True
    for i, part in enumerate(s.split("\0")):
        if i:
            out.append(cap if not "".join(out).strip() else low)
        out.append(part)
    return "".join(out)


def role_phrase(names, role, named=True):
    if role == "O":
        return "I"
    n = names[role]
    if role in ("S", "B"):
        return "my %s %s" % (ROLE_WORD[role], n) if named else "my " + ROLE_WORD[role]
    return "my %s %s" % (ROLE_WORD[role], n)


def statement(pred, role, obj, names):
    p = BY_NAME[pred]
    s1 = p["st"].format(o=obj)
    return s1 if role == "O" else third(s1, role_phrase(names, role))


def ask_text(pred, role, names):
    q = BY_NAME[pred]["ask"]
    return q if role == "O" else third(q, role_phrase(names, role, named=False))


def presup_text(pred, role, obj, names):
    q = BY_NAME[pred]["presup"].format(o=obj)
    return q if role == "O" else third(q, role_phrase(names, role, named=False))


def _value(rng, used, pool):
    if pool == "place":
        return _uniq(rng, used, lambda: lifegen.make_name(rng) + rng.choice(lifegen.PLACE_SUFFIX))
    if pool == "employer":
        return _uniq(rng, used, lambda: lifegen.make_name(rng) + " " + rng.choice(lifegen.EMPLOYER_SUFFIX))
    if pool == "person":
        return _uniq(rng, used, lambda: lifegen.make_name(rng))
    if pool in MOTIVE_POOLS:
        pol, lst = MOTIVE_POOLS[pool]
        for _ in range(100):
            v, need = rng.choice(lst)
            if (pool, v) not in used:
                used.add((pool, v))
                return v
        return rng.choice(lst)[0]
    lst = POOLS[pool]
    for _ in range(100):
        v = rng.choice(lst)
        if (pool, v) not in used:
            used.add((pool, v))
            return v
    return rng.choice(lst)


def _uniq(rng, used, fn):
    for _ in range(200):
        v = fn()
        if v not in used:
            used.add(v)
            return v
    raise RuntimeError("could not make a unique value")


def tags_for(pred, role, obj):
    p = BY_NAME[pred]
    motive = "neutral"
    if p["pool"] in MOTIVE_POOLS:
        pol, lst = MOTIVE_POOLS[p["pool"]]
        motive = pol + "_" + dict(lst).get(obj, "security")
    elif pred in ("calms_me", "lifts_mood"):
        motive = "want_autonomy"
    people = {"O": "self", "S": "family", "B": "family", "F": "friend", "G": "friend", "H": "colleague"}[role]
    if p["pool"] == "person" and pred in ("partner_name",):
        people = "partner"
    elif p["pool"] == "person" and role == "O":
        people = {"relationship": "friend", "work": "colleague", "health": "self"}.get(p["purpose"], "friend")
    return {"place": p["place"], "time": p["time"], "people": people, "activity": ACTIVITY_OF[p["domain"]], "role": ROLE_OF[p["domain"]], "motive": motive}


EPOCH_YEAR = 2026


def date_of(day):
    import datetime as dt
    return (dt.date(EPOCH_YEAR, 9, 1) + dt.timedelta(days=day)).strftime("%-d %B")


def gen_rich(seed, n_facts=48):
    """A rich life: 660's people and names plus typed facts, supersessions, retractions and dated episodes. Deterministic."""
    base = lifegen.gen_life(seed)
    names = {r: base["graph"]["entities"][i]["name"] for i, r in enumerate(lifegen.ROLES)}
    rng = random.Random(seed * 104729 + 17)
    used = set()
    for e in base["graph"]["entities"]:
        used.add(e["name"])
    facts, episodes = [], []
    done = set()
    combos = [(p["name"], r) for p in CATALOGUE for r in (["O"] if p["who"] == "O" else lifegen.ROLES)]
    rng.shuffle(combos)
    for pred, role in combos:
        if len(done) >= n_facts:
            break
        if (pred, role) in done:
            continue
        done.add((pred, role))
        p = BY_NAME[pred]
        day = rng.randint(1, 55)
        obj = _value(rng, used, p["pool"])
        f = _fact(len(facts), role, pred, obj, day, names)
        facts.append(f)
        episodes.append(_episode(len(episodes), day, statement(pred, role, obj, names), [f["fid"]]))
        f["episode"] = episodes[-1]["eid"]
    singles = [f for f in facts if BY_NAME[f["pred"]]["single"] and not BY_NAME[f["pred"]]["sens"]]
    rng.shuffle(singles)
    for f in singles[:8]:  # supersession: the owner updates it later
        p = BY_NAME[f["pred"]]
        day = rng.randint(60, 85)
        obj = _value(rng, used, p["pool"])
        nf = _fact(len(facts), f["subject"], f["pred"], obj, day, names)
        text = "Update: " + statement(f["pred"], f["subject"], obj, names)
        facts.append(nf)
        episodes.append(_episode(len(episodes), day, text, [nf["fid"]]))
        nf["episode"] = episodes[-1]["eid"]
        f["status"], f["superseded_by"] = "superseded", nf["fid"]
    successors = {f["superseded_by"] for f in facts if f["superseded_by"]}  # an update stays live: only other facts are ever taken back
    live = [f for f in facts if f["status"] == "current" and f["fid"] not in successors and BY_NAME[f["pred"]]["single"] and f["pred"] not in LEGACY and not f["sens"]]
    rng.shuffle(live)
    for f in live[:6]:  # retraction: the owner takes it back
        f["status"] = "retracted"
        day = rng.randint(f["day"] + 1, 88)
        episodes.append(_episode(len(episodes), day, "Please ignore what I said about the %s of %s, that was wrong." % (BY_NAME[f["pred"]]["label"], role_phrase(names, f["subject"], False).replace("I", "me") if f["subject"] == "O" else role_phrase(names, f["subject"], False)), [f["fid"]]))
        f["retract_episode"] = episodes[-1]["eid"]
    for i in range(30):  # filler chat so episodes are not only facts
        episodes.append(_episode(len(episodes), rng.randint(0, 89), rng.choice(lifegen.FILLER), []))
    episodes.sort(key=lambda e: (e["day"], e["eid"]))
    return {"seed": seed, "owner": base["owner"], "names": names, "facts": facts, "episodes": episodes}


def _fact(n, role, pred, obj, day, names):
    return {"fid": "f%d" % (n + 1), "subject": role, "pred": pred, "obj": obj, "day": day, "status": "current", "superseded_by": None,
            "episode": None, "tags": tags_for(pred, role, obj), "sens": BY_NAME[pred]["sens"]}


def _episode(n, day, text, fids):
    return {"eid": "e%d" % (n + 1), "day": day, "text": text, "facts": fids}


def stable_json(life):
    return json.dumps(life, sort_keys=True, separators=(",", ":"))


def life_sha(life):
    return hashlib.sha256(stable_json(life).encode()).hexdigest()
