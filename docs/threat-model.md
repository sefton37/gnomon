# Gnomon threat model

Status: draft, written with the zero-trust work (hostile apps on the same phone, and a phone that is not fully trusted). The machine-readable table is `docs/threat-model.tsv`; `make zt-doc-check` reads both files and checks that every evidence id below resolves to something that exists.

Gnomon's stance: other apps on the phone may be hostile, the screen may be watched, the phone may be lost, and the text of a notification is written by someone else. Gnomon reduces what those can reach. It does not claim to remove the risk, and the sections after the table say where it stops.

## Threats, mitigations and what is left

Each row has an evidence id. An id is a row of the definition of done (`DOD-n`), an adversary probe (`P1` to `P12`, from the `zt-adversary` module) or a unit test (`Class.testName`).

| Id | Threat | Mitigation | Residual | Evidence |
|----|--------|------------|----------|----------|
| T1 | Another app reads Gnomon's files or lists its data directory | App-private storage and the no-backup folder; the learner, layout and chat stores are sealed with AES-256-GCM under Keystore keys | A rooted or taken-over phone can read the process while it runs | P1, P2, SecureStoreTest |
| T2 | Another app binds or starts Gnomon's service | Exactly two exported components; the listener requires the system-only bind permission | None from an ordinary app | P3, P4, DOD-5 |
| T3 | Another app queries a Gnomon content provider | No exported provider | None from an ordinary app | P5, DOD-5 |
| T4 | Hostile extras, file or content URIs or a forged home intent sent to the main activity | No extras read, no data element, no deep link | An app can bring Gnomon to the front, which shows the home screen | P6, P7, DOD-5 |
| T5 | A broadcast aimed at Gnomon | No exported receiver in the release app; the one dynamic receiver is not exported | None from an ordinary app | P8, DOD-7 |
| T6 | Task-affinity hijack | The main activity sets an empty task affinity | A look-alike app the owner starts by hand | P9, DOD-5 |
| T7 | A forged notification claims a saved contact | A contact link is trusted only when the owner's contacts resolve it | With no contacts lookup no sender is labelled a saved contact | P10, ContactClaimTest |
| T8 | Notification text carrying instructions for the chat model | No path from notifications to chat; untrusted spans are quarantined in a random-nonce block and the turn is read-only | The small local model can still be wrong | DOD-11, QuarantineTest, ChatTaintBindingTest |
| T9 | An overlay covers a control so a tap lands elsewhere | Sensitive screens filter touches made while obscured; Wipe confirms twice | An accessibility service can tap for the owner | P11, DOD-15 |
| T10 | Screenshots, recording or the recents preview | Secure window flag and recents preview off on sensitive screens | System-level capture is not stopped | DOD-15, ScreenGuardTest |
| T11 | Backup or device transfer carries data off the phone | Backup off; rules exclude every documented domain in both sections | None known where the rules are honoured | DOD-6, DOD-5 |
| T12 | A lost or stolen locked phone | Memory key bound to the screen lock for at most thirty seconds; locks on screen off, idle and Lock now | An unlocked phone, or one with no screen lock | KeyPolicyTest, VaultLockTest, DOD-17 |
| T13 | The local diagnostics log read for private text | Event codes and numbers only, for seven days | Codes still say the app was used | DOD-16, DOD-7 |
| T14 | Another app reads Gnomon's log lines | No private text is logged; a static rule bans logging calls | Logs the system writes itself | P12, DOD-7 |
| T15 | A new dependency or permission widens the surface | New dependencies and permissions are checked for; no INTERNET; lint rules | A flaw inside an existing library | DOD-4, DOD-5, DOD-8 |
| T16 | Data lingers after the owner wants it gone | Wipe everything deletes the stores, diagnostics, layout and Keystore keys | Flash remnants a laboratory might recover | PanicWipeTest, DOD-15 |
| T17 | The Health report the owner shares carries more than intended | Event codes and numbers only, shown in full first, shared only by the owner | What the owner shares goes to the app they choose | DOD-16, DOD-7 |

The exact test names behind each class are in `docs/threat-model.tsv`.

## Cannot be defended on a rooted or compromised phone

Gnomon cannot protect you when the phone itself is no longer under your control. These are stated limits, not bugs to be fixed here:

- **Root.** Code running as root can read Gnomon's memory and files while the app is open.
- **In-process hooking.** A hooking framework attached to Gnomon sees what Gnomon sees.
- **Accessibility reading.** An accessibility service you switched on can read every screen and tap on your behalf. The Security screen lists the ones that are on.
- **System-level capture.** A system component or a modified system image can record the screen even where Gnomon blocks screenshots.
- **A coerced owner.** Someone who can make you unlock the phone and open Gnomon sees what you see.
- **A compromised Play account.** An update signed and pushed through a compromised store account runs as Gnomon.

## What can and cannot be known offline

Gnomon has no network permission, so it cannot ask the platform's integrity service whether the phone is trustworthy: Play Integrity needs the network and is unavailable here. The attested boot state and the install source are advisory only: Gnomon may show them, they are never proof, and no feature depends on them. Posture lines on the Security screen read as unknown whenever Gnomon cannot tell.
