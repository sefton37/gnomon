"""Natural questions and the intent catalogue for Part B of spec 676.

1,400 questions (7 purposes x 200) were written by three authors who never saw the schema. Each is labelled with an intent by two
annotators (a local model and an API model), disagreements settled by a third, and kappa is reported. Coverage of a skeleton is
the share of questions whose intent it can serve: some listed predicate exists in its schema AND every required axis is one it indexes.
A question answerable only by quoting dated episodes is `out_of_schema` and is served by no skeleton. No network here: model calls are
passed in as functions by ptr_ops.
"""
import json
import os

from . import stats

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NQ_PATH = os.path.join(HERE, "banks_r2", "natural-questions.jsonl")
# id | purpose | description | predicates (any of) | axes required
_RAW = """
fav_taste|practical|what the person likes to eat, drink, read or wear|likes_food,favourite_colour,usual_order,reads_genre|
belongings|practical|pets, cars and things the person owns|owns_pet,drives_car,keeps_docs|
shop_where|practical|where the person shops or banks|shops_at,bank_is|place
leisure_kind|practical|sports, instruments and hobbies|plays_sport,plays_instrument,hobby|activity
find_things|practical|where documents or the car are kept|keeps_docs,parks_at|place
weekend_habit|practical|what the person does at weekends|hobby,usually_does|time
key_holder|practical|who has a spare key or helps at home|spare_key_with|people
plain_fact|practical|a single plain fact about the person|favourite_colour,likes_food|
family_dates|relationship|birthdays and family occasions|birthday,gift_idea|time
who_is|relationship|who a named person is to the owner|closest_friend,partner_name,godparent,childhood_friend,neighbour_name|people
gift_for|relationship|what to give someone|gift_idea|people
stay_in_touch|relationship|how often or when the person talks to someone|keeps_in_touch,dinner_with|people,time
friend_where|relationship|where the person meets friends|meets_friends_at|place,people
role_family|relationship|things the person does as a parent, child or sibling|keeps_in_touch,birthday|role
coach_mentor|relationship|coaches, mentors and guides|coach_name,mentor_name|people
plain_person|relationship|a plain fact about a person in the owner's life|partner_name,closest_friend|
day_of_week|scheduling|which day something happens|bin_day,market_day,standing_call,chore_day|time
clock_time|scheduling|what time something happens|gym_time,pickup_time|time
next_event|scheduling|upcoming trips, parties and renewals|trip_date,event_date,event_attending,renewal_date|time
commute|scheduling|how or when the person travels to work|commutes_by,parks_at|place,time
who_when|scheduling|who is involved in a scheduled thing|standing_call,dinner_with|people,time
routine_kind|scheduling|what activity a routine is|usually_does,chore_day,exercise_is|activity
volunteer_slot|scheduling|slots the person keeps as a volunteer or helper|usually_does,standing_call|role
plain_date|scheduling|a single date|renewal_date,birthday|
meds_when|health|medicines and when they are taken|takes_medicine|time
allergy_diet|health|allergies and diet|allergic_to,diet_is|
clinic_where|health|where the clinic or doctor is|clinic_at,doctor_name|place
checkups|health|appointments and tests|checkup_date,eye_test|time
sleep_exercise|health|sleep and exercise habits|bedtime_is,exercise_is|activity
patient_role|health|things the person does as a patient or carer|checkup_date,doctor_name|role
carer_of|health|health facts about someone close|allergic_to,diet_is|people
plain_health|health|a plain health fact|diet_is,bedtime_is|
job_facts|work|job title, shifts and workplace|job_title,shift_is,works_at|
work_people|work|manager, mentor and colleagues|manager_name,mentor_name,team_lunch|people
deadlines|work|deadlines and project dates|deadline_is,current_project|time
work_place|work|where work happens|work_town,works_at|place
work_kind|work|what the work or study is|work_tool,course_taking,studied|activity
work_role|work|the person's own role at work or as a learner|job_title,course_taking|role
past_work|work|previous jobs and study|employer_prev,studied|
plain_work|work|a plain work fact|job_title,manager_name|
fears_q|emotional|what the person is afraid of or worries about|fears,worries_about,avoids|motive
wants_q|emotional|what the person wants or hopes for|wants,hopes_for|motive
needs_q|emotional|what the person needs|needs|motive
calming|emotional|what calms or lifts the person|calms_me,lifts_mood|motive
fear_people|emotional|fears or wants that involve other people|fears,wants,needs|motive,people
fear_place|emotional|feelings tied to a place|fears,calms_me|motive,place
mood_time|emotional|feelings tied to a time of day or week|calms_me,needs|motive,time
plain_feeling|emotional|a plain statement of a feeling|fears,wants|
home_town|place|where the person lives or was born|lives_in,born_in,grew_up_in|
spots|place|favourite spots, allotment and storage|favourite_cafe_in,allotment_at,storage_in,meets_friends_at|
holidays|place|holiday and visit places|holiday_spot,visits_often|time
work_town_q|place|the town of work|work_town|
place_people|place|where someone else lives or is from|lives_in,born_in|people
place_activity|place|where an activity happens|plays_sport,hobby,allotment_at|activity
place_role|place|places tied to a role such as school gate or clinic|clinic_at,allotment_at|role
plain_place|place|a plain place fact|lives_in,born_in|
out_of_schema|any|an open question that is answered only by quoting dated episodes or summarising several of them|NONE|
"""


def intents():
    out = {}
    for line in _RAW.strip().splitlines():
        i, pu, desc, preds, axes = line.split("|")
        out[i] = {"id": i, "purpose": pu, "desc": desc, "preds": [] if preds == "NONE" else preds.split(","), "axes": [a for a in axes.split(",") if a]}
    return out


INTENTS = intents()


def covered(intent_id, schema):
    """schema: {"predicates": [...], "axes": [...]}"""
    it = INTENTS[intent_id]
    if not it["preds"]:
        return False
    return any(p in schema["predicates"] for p in it["preds"]) and all(a in schema["axes"] for a in it["axes"])


def label_prompt(questions):
    cat = "\n".join("%s: %s" % (i["id"], i["desc"]) for i in INTENTS.values())
    qs = "\n".join("%d. %s" % (n + 1, q) for n, q in enumerate(questions))
    return ("Label each question with the single best intent id from this list.\n%s\n\nQuestions:\n%s\n\nOutput only a JSON array of %d intent ids, in order." %
            (cat, qs, len(questions)))


def load_nq(path=None):
    p = path or NQ_PATH
    return [json.loads(x) for x in open(p) if x.strip()] if os.path.exists(p) else []


def kappa_of(rows):
    a = [r["annotator_a"] for r in rows]
    b = [r["annotator_b"] for r in rows]
    return stats.kappa(a, b)
