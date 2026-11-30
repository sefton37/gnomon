# How Gnomon ranks notifications

Status: P2 (learned ranking). This document says what the ranking reads, how it learns, what it stores, how it explains itself and how it is measured. The code is `Ranking.kt`, `Features.kt`, `Learner.kt`, `Elo.kt`, `Reasons.kt`, `PersonKey.kt` and `LearnerStore.kt`.

The aim is plain: the needs-you list holds things you would want, promotions stay out of it, every item says why it is there, and one tap on Not important teaches it. Nothing reads what a notification says.

## Signals

Gnomon reads only structure that Android's `NotificationListenerService` shows to any listener you enable:

- the app (package), the notification channel's id and the channel's importance;
- `Notification.category` (call, alarm, reminder, event, email, and the quiet ones such as promo, recommendation, social);
- `NotificationListenerService.Ranking`: `isConversation` (API 31 and later; below it only the MessagingStyle template says so), `getUserSentiment`, `isAmbient`, the importance, and the rank;
- whether the notification is ongoing, a group summary, media or progress, and whether it can be replied to;
- the post time, and how many notifications one app has posted lately (a count, kept in memory);
- a sender key: the Person's own key or URI, or a conversation's own title only when the system flags it a conversation. It is NFC-normalised, case-folded and hashed with a per-install salt before anything is stored. A plain notification has no sender key. A Person URI that points into saved contacts is a feature of the notification, not a permission: Gnomon asks for no contacts, SMS or call-log permission.

Gnomon does not read the title, the text, the message list or the system's text summary (`getSummarization`). A test replaces every title and body with other scripts and lengths and requires the same order and the same reasons.

The Android survey behind this (fetched 2026-11-29, `NotificationListenerService.Ranking`, `NotificationChannel` and `NotificationAssistantService` on developer.android.com): the public API has no public classification or bundle type for promotions, news, social or recommendations. A third-party listener cannot ask the system "is this a promotion". The fields above are what exists, so the ranking is built from them. Hidden APIs and reflection are not used.

## Cold start

A new install knows nothing, so each notification starts from a prior built from structure. The surface bar is 0.50, one constant.

| Structure | Prior |
| -- | -- |
| the system flags a conversation | 0.85 (0.90 with a saved-contact link) |
| call, alarm, reminder | 0.85 |
| event | 0.70 |
| a Person that is not a conversation | 0.45 (0.60 with a saved-contact link) |
| email, or MessagingStyle without the conversation flag | 0.45 |
| an unknown plain notification | 0.40 |
| promo, recommendation, social, news | 0.10 |
| channel importance below the default | at most 0.15 |

Then: a negative user sentiment lowers it by 0.25, an ambient notification by 0.15, high importance raises it by 0.08, a channel-id hint lowers it by a capped amount, and a channel of an app that posts more than four times in three hours loses 0.04 for each extra post (at most 0.40) on its non-person posts. The hint list, `res/raw/channel_hints.txt`, is a minor, optional feature: at most 40 entries, 0.10 each, 0.20 in total, replaceable per language, and never required. The Black Friday flood is held with the file empty and with opaque channel ids.

An unknown plain notification therefore starts held back, counted and listed one tap away. It surfaces after you open it a couple of times or tap Always show. This is a deliberate change from the first phase, which failed open and put sale notifications on the list.

The display rule is one function, `Learner.decide`: a person you marked as inner circle, or a channel you chose Always show for, is shown; otherwise a notification is shown when its score reaches the bar. Ongoing, media, progress and group-summary notifications are neither listed nor counted. The list holds five at most (`MAX_NEEDS_YOU`); a sixth qualifying item is held with the reason that the list is full.

## Learning

Every action you take is one match, played pointwise against a fixed reference rating of 1200 (the same Elo arithmetic Lithium uses, kept unrounded):

- Not important: a strong negative on the channel and the person. It also withdraws an Always show pin.
- Always show: a strong positive on the channel, and a pin.
- Opening a notification (in Gnomon or from the shade): a positive. Swiping it away: a smaller negative. Letting it time out unopened: a weaker negative still.
- Inner circle: a pin on the person. A person is also inner circle by history: three or more opens, a median open time of ten minutes or less, and at least half of that person's notifications opened. The tag says which it is, "marked" or "learned".

Ratings are kept per app, per channel and per person. Each level is read as a shift of the prior in log-odds and shrunk with Lithium's formula: the app toward no shift (K0 = 10), the channel toward its app (K1 = 5), the person toward its channel (K2 = 3). With no evidence the prior stands; with a lot, your own history does. A bucket's first few matches take larger steps, so a few taps move it. Ratings stay between 400 and 2000. Always show survives any run of swipes and timeouts, because it is a pin and not only a rating.

Fast replies cannot be seen through a notification listener, so the learned inner circle uses opens only.

## What is stored

One small file in `noBackupFilesDir`, so it is excluded from backup, encrypted with an AES-GCM key held in the Android Keystore. It holds the per-install salt, ratings and counts keyed by app package, channel id and a salted person hash, the pins, and three tallies (shown, opened, taught). It holds no title, body, message text or name. A corrupt file or a lost key starts fresh, never crashes. "What Gnomon learned" lists each pin and each taught channel with an undo, and Reset learning deletes the file. Nothing is sent anywhere: the release build has no INTERNET permission.

## Reasons

Each needs-you row carries one sentence saying why it is there, and each held-back row says why it is held. The sentence is chosen by code from structure and stored counts (`ReasonCode`, one resource string each, with a translator comment); no model writes it. A "you usually open" sentence needs three opens and 60 percent of that person's notifications opened in the stored counts. A reason may name only what the notification's own features contain. "Looks like a promotion" is said only of how an app sent a notification (its category or channel), never of what it says. Held back is never "handled": the notification stays in the shade and Gnomon did nothing to it.

## Evaluation

The ranking is measured on a synthetic corpus, generated from a seed by `tools/rank_corpus.py` and replayed by `CorpusEvalTest`. Everything in it is invented: app and channel ids, senders, the order of events, and titles and bodies in seven scripts (which the ranker never reads). Each post carries a hidden ground-truth tag that only the evaluator reads. Ten scenarios, among them a cold mixed day, a Black Friday flood (40 promotions from one shop across three channels, plus six conversations and two reminders), the same flood with opaque channel ids, a promotion dressed as a MessagingStyle conversation without the conversation flag, a shop that abuses the reminder category, an unknown app that is genuinely wanted, a noisy but wanted delivery app, a person who goes quiet and a gap in notification access.

Three measures, over five seeds so one corpus cannot be tuned against:

- precision at 5: the share of the top five that are wanted, 0.80 or better cold;
- promo leakage: the share of the top five that are promotions, 0.05 or less cold;
- learning curve: precision at 5 after three Not important or Always show taps minus before, 0.15 or better.

The first-phase ranker runs on the same corpus as a negative control and must leak at least 0.30, so the corpus really does exercise the failure seen in use. `make rank-score SEED=11` prints the numbers; `make rank-mutants` breaks the ranking eight ways and requires the tests to catch every one.

## Lithium provenance

The learner is a ported design from Lithium, an earlier project by the same author (MIT licence, Copyright 2026 Talking Rock). Same author and same licence; nothing is copied from a share-alike or non-commercial source.

- `ui/training/Elo.kt` (last changed at commit 1113b4e): the Elo update, K = 32. Ported to `Elo.kt` with one change: ratings are unrounded.
- `ai/scoring/Scorer.kt`: the shrinkage constants K0 = 10 and K1 = 5, the sigmoid reading of a rating, and the idea that a thin channel borrows from its app. Ported, with a third level (person) added and the prior replacing Lithium's global mean.
- `ai/scoring/ScoringRefit.kt`: the implicit step sizes 8 (channel) and 4 (app), and the idea of learning from how a notification left the shade (tapped, or swiped away). Ported as a pattern.
- Not ported: pairwise battles, quantile tiers, category weights, usage and calendar bonuses, the keyword classifier and the contacts bonus (text and a permission).

`make elo-golden-check` parses those constants out of the Lithium tree and compares thirty or more golden cases with `EloTest`, so a drift in either project fails a check.

## Limits

- The promotion-dressed-as-a-conversation case depends on `isConversation` behaving on a real phone as documented. That is untested on real apps until you use it.
- The flood penalty and the step sizes are shape guidance tuned on a synthetic corpus. A real flood that differs from the synthetic one is a risk only a week of use measures.
- Keystore availability varies by device; without a key Gnomon learns in memory and starts fresh on the next launch.
- The five-item list is a display cap. A sixth qualifying notification is held with the reason that the list is full, and shows in the held-back list.
- Gnomon never cancels, snoozes or changes another app's notification, and it learns nothing from text. A person who messages from an app that gives Gnomon no Person data and no conversation flag looks like an unknown plain notification until you open it a few times or tap Always show.
