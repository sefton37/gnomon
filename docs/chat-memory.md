# Chat and memory (P3a)

Gnomon chats on the phone with a small open-weight model, remembers what the person said, shows where each recalled thing came from, and lets the person see, edit and forget all of it. Nothing leaves the phone: the release manifest has no INTERNET permission, so the app cannot reach a network. (Its one optional permission, usage access, is off by default; see privacy.md.)

## The turn budget

The window is 3072 tokens. `assembleTurn` is a pure function with an injected token counter; the phone uses the model's own tokenizer, tests use a fake, and the battery uses the model's tokenizer through llama.cpp.

| Layer | Tokens | Rule |
| ----- | ------ | ---- |
| Card (standing instructions) | 250 | never dropped |
| Core profile | 500 | about 40 facts; over the cap, lowest confidence trimmed first |
| Recalled memories | 600 | best-ranked first; lowest-ranked dropped first |
| Rolling summary | 200 | written by the model when the window overflows |
| Last exchanges | 900 | newest kept word for word; the last exchange is always kept |
| Answer reserve | 400 | always left free |
| Slack | 222 | template markers and rounding |

If the whole prompt is still over 3072 minus the answer reserve, drops go in this order: oldest exchanges, then the lowest-ranked memories, then the summary, then the tail of the person's own message. The constants are pinned by `TurnBudgetTest`.

## Memory

- **Episodic:** chats and messages in one SQLCipher file in the app's no-backup folder, with full-text search (FTS5, Porter stemming). Only the person's own messages are recalled, so the model's earlier answers never become "facts". `toMatchExpression` quotes every word, so punctuation and search operators are only ever words.
- **Core profile:** at most 40 facts of at most 140 characters, each with a source (`you-typed`, `chat:<message id>`, `edited`) and a confidence (always 1.0 in P3a). Facts enter only by the person's tap (Remember under a message) or by typing; the model never writes a fact.
- **Key:** a random 32-byte key, wrapped by an Android Keystore key and written under the no-backup folder. Forget everything deletes the file, the wrapped key and the Keystore key.
- **Sources:** the chips under an answer are made from the remembered messages that were put in the prompt, never from the model's text.
- **Tools:** the time, the date and the held-back count are quoted from the phone (`routeTool`), and the model is not called for them. The calendar cannot be read, and the answer says so. The number is the one the home screen shows.
- **Notifications:** notification text never reaches the prompt or the store; chat sees only the held-back count.

## Closed-output recall (S12)

The model never writes the reply. `PointerRecall` offers the recalled notes (the person's own messages only) as a closed list, one `[id] (date) note` line each, with four-character ids drawn fresh for every request and never a piece of any note. The model may answer only `UNKNOWN` or one to five listed ids. `PointerRecall.parse` keeps the leading closed-grammar prefix and discards anything after it; an unlisted id picks nothing. Kotlin then renders the stored note itself (and the chips come from the chosen notes), or, for `UNKNOWN`, an unparseable answer or nothing recalled, the fixed `chat_scope_reply` line, which gives no advice. The model's text is never shown, stored, or fed back, so the rolling summary is gone: exchanges that fall out of the window are dropped. llama.cpp grammar-constrained decoding is not wired yet, so the parse is what closes the output. The core profile is not offered as pointers yet.

## Forgetting

Forget one fact, one message, one chat, or everything. After each of the first three the file is rewritten (full-text segments merged, then vacuumed) so the removed text is not left in free pages. The instrumented store tests prove removal in the decrypted bytes, with a positive control.

## Out of scope for P3a

Semantic recall, session summaries kept as recall units, charger consolidation, "Keep that?" promotion, decay, reach and visit patterns, the chat-length nudge, connect-a-brain, any network use, calendar access.
