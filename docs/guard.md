# Gnomon Guard: the scam and spam guard engine

The guard is an engine, not a screen. It is a pure Kotlin module (`guard/`) with one stable API: it takes a message's
text plus a few facts the host supplies, and answers with a warning or with nothing. It has no Android code, so the
launcher uses it now and any other app or product can embed it later. It is licensed MIT, like the rest of Gnomon.

Status: this is the engine core and its measurement (Spec 683). Wiring it into the launcher is a separate step (Spec 684).

## What it promises, and what it does not

- **It never says a message is safe.** The result type has exactly two outcomes: `Silent` and `Warning`. Silence means
  no rule fired. It is not a statement about the message, and no public name in the module claims otherwise (a test
  reads the compiled names and fails on any that does).
- **It warns on a pattern, not on a verdict about a person.** A warning carries a kind (`SCAM` or `SPAM`), reason codes,
  and the version of the pattern pack that raised it.
- **It cannot see what it has no rule for.** New scams reach a phone only through an update (below).
- **Voice calls are out of scope.** The engine reads message text only. A voice call, a spoken request for a code and
  a video call are not covered, and no part of this engine listens to anything.
- **No internet.** The engine reads no network, no file, no clock and no environment, and uses no randomness. One input
  gives one answer.

## The API

```kotlin
val guard = Guard(packJson)                        // the pack is handed in as a string by the host
when (val r = guard.assess(GuardInput(text, title, senderSavedContact, appCategory))) {
    is GuardResult.Silent  -> { /* nothing to show */ }
    is GuardResult.Warning -> { /* r.kind, r.reasons, r.packVersion */ }
}
guard.packStatus()                                 // PackStatus.Valid(version, languages, shipped) or Invalid(code)
```

- `senderSavedContact` is a fact only the host knows: `true` (a saved contact), `false` (known not to be) or `null`
  (cannot tell). The engine never decides that a sender is a stranger.
- A pack that fails validation gives `Silent` for every message and an `Invalid` status with a code. It never throws.
- Input is capped at 4,000 characters. The call never throws, and a hostile 4,000-character input stays under 100 ms.
- The optional `Classifier` slot lets a host add a small model. The engine asks it only about messages the rules left
  silent, and it can only add a warning (reason code `MODEL_FLAG`). A label of `NONE`, an exception or an error leaves
  the silence in place. The engine reads no clock, so a classifier must bound its own run time. No model runtime ships
  in this repository.

### Reason codes

`PAYMENT_ASK`, `CREDENTIAL_ASK`, `OTP_SHARE_ASK`, `LOOKALIKE_LINK`, `SHORTENED_LINK`, `URGENCY`, `KNOWN_TEMPLATE`,
`PRIZE_ADVANCE_FEE`, `AUTHORITY_CLAIM`, `SUBSCRIPTION_TRAP`, `UNKNOWN_SENDER`, `PROMO_BULK`, `MODEL_FLAG`. A reason code
carries no message text: the host chooses the words it shows. A warning needs at least one strong signal (a payment,
credential or one-time-code ask, a lookalike link or a known scam template) or several weaker ones together. An unknown
sender, urgency or a bare link never warns alone. A saved contact sets aside the payment signal only, so a family money
request stays silent, while a lookalike link or a request for a one-time code from a saved contact still warns.

## The pattern pack

Detection phrases live in a data file, the **pattern pack** (`guard/pack/guard-pack-v1.json`), not in code.

- The grammar is literal words, never regular expressions. Two wildcards exist: `*` is exactly one word and `**` is up
  to three. Matching time is linear, so a pathological pattern cannot exist.
- Every entry carries an id, a language, a signal family, a weight and a provenance: `authored` (written for this
  project in its own words) or `public:<name>:<licence>` with a licence on the allow list (CC0, CC BY, MIT, Apache-2.0,
  public domain). Nothing is copied from a third-party rule list.
- Text and phrases are folded the same way before comparing: Unicode composition, case, width, zero-width and
  direction-control characters, lookalike letters from other scripts, and letters spaced apart to dodge a match.
- Links are read by code: shortened links, and lookalikes of a brand domain by skeleton and edit distance, against the
  brand list in the pack.
- The pack carries `version`, `issued` and `shipped_languages`.

**The pack ships inside the app and is updated only by a new Play release.** The app has no internet, so a scam
written after the pack was issued is not caught until an update lands. A host should show the pack version and age
plainly and never nag about it.

## Languages

The pack has English, Swahili, Bengali and Indonesian entries. A language ships only if it passed its pre-registered bar
on the sealed test split of the bake-off (`bakeoff/guard/`). **A language that misses its bar ships silent**: its
entries stay in the file but are not loaded (`shipped_languages` is computed from the result, and the bake-off checks it
by code). Link checks are language-neutral, so they run whenever at least one language ships; a pack that ships no language
is silent for every message. Nigerian Pidgin is deferred until someone who reads it can check the pack.

The first measurement (Spec 683, `bakeoff/guard/docs/decision.md`) is the reason this matters: the version 1 pack, tuned on
authored dev messages, caught about a third of the unseen test messages, so every language missed its bar and the version 1
pack ships silent. The engine and the measurement are the deliverable of that spec; a better pack is a separate step.

## The command-line runner

`make guard-run` reads JSON lines on standard input (`text`, optional `title`, `saved`) and writes one JSON line per
input (`verdict` of `silent` or `warning`, plus `kind`, `reasons`, and for silent results the weak `signals`). It is kept
out of the engine's main source set. The bake-off measures the shipping engine through it, not a copy.

## Tests

`make guard-test` runs the engine tests, `make guard-mutants` breaks the engine eight ways and requires the tests to
catch each, `make guard-pack-check` reads the pack independently in Python and rejects six planted bad packs.
