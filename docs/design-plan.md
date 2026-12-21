# Gnomon design plan

Status: P1 (shell and home). Package `ai.talkingrock.gnomon`. This document says what Gnomon looks like, what it will and will not do, and how it stays inside the rules of the Play Store.

## Brief: a phone that stops pulling

Source: design note, 2026-11-29.

The phone should stop pulling at you. Success is shorter visits and less reaching, not more opens. A gnomon is the sundial pin that casts the shadow: it does one thing and tells you the time.

What Gnomon could do (P1 unless marked as a later phase):

- Rank by consequence: a person is waiting, something has a clock, or it is noise. (P1 ranks by people and messages first, then calls and reminders; a fuller consequence model is later.)
- Keep the held-back count as an auditable promise, with the list one tap away. (P2: the list behind the count, each item with the reason it is held back.)
- Give a moment-aware line, such as the gate on a travel day or the meeting before a meeting. (Later.)
- Keep an always-through list of people and senders that bypass ranking. (Later.)
- Batch delivery into windows, with only real exceptions interrupting. (Later.)
- Mirror reach patterns neutrally, never as a scold. (Later.)

What Gnomon should not or cannot do:

- See inside other apps. It reads notification text only; accessibility tricks risk Play policy and feel invasive.
- Assume a snippet does not matter. P1 said ranking should fail open: when in doubt, show it. P2's cold-start stance is the opposite for unknown, non-person, default-importance notifications: they are held back, counted, listed one tap away (held back, with the list), and surface after the user opens them or taps Always show. Reason: the first week on P1 showed fail-open surfaces promotions; held back is truthful because the list and the count are real. Coordinator default; the owner may overturn. Ongoing, media, progress and group-summary notifications stay out of both the list and the count; they stay in the notification shade.
- Run large on-device models. Battery and heat make that a poor trade.
- Optimise for opens or engagement.
- Decide for the user. It reports; the user chooses.

Anti-pull mechanics, which every screen is held to:

1. Close open loops with a definite answer. With notification access granted and nothing needing you, the line says so with a time ("Nothing needs you as of 8:31."), so there is nothing to go and check. Without access it says plainly that Gnomon cannot see notifications yet; it never claims a quiet it cannot know.
2. No variable reward. The same state always gives the same screen.
3. Treat the reach as information, with an occasional optional "what did you pick me up for?". (Later.)
4. Trustworthy quiet: the held-back count and the line are true or absent, never reassuring by default.
5. Every screen ends. No feed, nothing below the fold.
6. Friction on pull apps is opt-in and set by the user's own rules, never Gnomon's. (Later.)

### Design rule: pull in proportion to worth

Source: owner, 2026-12-01.

Everything pulls. Anything with mass has gravity, and an app has mass: installing it is a pull, opening it is a pull, and so is every line it shows and every reply it gives. Gnomon does not aim for zero pull. It aims for pull that is useful and worth it.

- **Earned presence.** Gnomon may be as present as its recent usefulness justifies, and it gets quieter when a visit was not worth it.
- **Endorsed afterward.** Gnomon judges a pull by whether the owner would choose it again on reflection, not by what it holds in the moment. Engagement is not the measure.
- **The owner sets the dial.** A one-tap "worth it / not" after a chat or a surfaced item feeds the on-device learner, and the owner can turn presence down at any time. (Mechanism proposed, not yet specced.)
- **Answers end.** A chat answer closes its loop: no follow-up hook, no thread to come back to, no streak. This is mechanic 1 applied to chat.

Every feature, chat included, states the pull it adds and the worth it returns. A feature that cannot name its worth does not ship.

## Look: Field Terminal

The home screen is a field terminal set against a desert sky.

- **Ground.** A plum ground (`#140a12`) with panel and rule tones (`#1f1019`, `#2e1a26`, `#4a2c40`). Cream text (`#f6e6cc`), a dim tone for secondary text (`#a8949f`).
- **Accents.** Sun (`#ffc35c`) for the clock and buttons, ember (`#f06a2c`) for the Gnomon pane, lavender (`#aaa6dc`) and sage (`#93b07a`) for small marks, coral (`#e2503a`) for warnings. The same values live in `Theme.kt` and a unit test pins them.
- **Sky.** A dithered, time-of-day sky drawn at 90 logical pixels across, with ordered 4 by 4 dithering between a few colour stops, a sun or moon, stars at night, two ridges and a few cacti. The canvas is scaled up by a whole number with nearest-neighbour filtering (no smoothing), so every logical pixel stays a hard square.
- **Chrome.** Panes with inset pixel-font titles, hard offset shadows on buttons, and an LED clock whose digits are separate lit squares.
- **Fonts.** The pixel font is a 5 by 7 grid drawn in this repository (`PixelFont.kt`, MIT) and used for chrome labels and the clock only. Notification and app text can be in any script, so it uses the system font. No third-party font is bundled.

The look is ported from an in-house design mock-up by the same author; no code or asset from another project is used.

## Eras

The home background and chrome can be drawn in one of four computing eras, picked once from the drawer (the ERA button beside the title). Field Terminal above is the default and is the 90s 16-bit era. An era is data: a palette, a logical sky width, the eleven colour tokens, a chrome description (border, title, button, panel opacity, scanlines, font treatment) and a sky renderer. The time-of-day mapping of the Field Terminal sky applies unchanged in every era.

| id | picker name | depth line | colours | sky columns | look |
| -- | -- | -- | -- | -- | -- |
| `phosphor70` | 70s PHOSPHOR | 1-bit, 2 colours | 2 in the sky; chrome uses four intensity steps of one green hue | 48 | 4 by 4 ordered dither between off and lit, a lit-disc sun, scanlines baked into the cached bitmap, single-line borders, inverse title tab, dot-matrix text, glow only as a text shadow under the LED digits |
| `home4` | 80s 4-BIT | 4-bit, 16 colours | the sixteen RGBI colours: each channel off or `0xAA`, plus the `0x55` lift for the bright half, dark yellow shown as brown | 64 | hard colour bands with a 2 by 2 checker mix at each seam, double-line borders, full-width title bars, a blue ground, touching text cells |
| `console8` | 80s 8-BIT | 8-bit, 32 colours | 32 hand-chosen colours of our own, at most four in any 8 by 8 tile | 80 | no dither: flat tile-row bands, tile patterns for hills and ground, sprite sun and moon, chunky borders, doubled-wide text cells |
| `field16` | 90s 16-BIT | 16-bit, 20 colours | the 20 colours of the Field Terminal sky | 90 | byte-identical to the first phase |

The picker shows the true colour count of each era, so the 16-bit era says 20, not the nominal 65,536. Names use generic words; the RGBI values are the standard facts of that palette, and no palette is copied from a proprietary asset. Fonts are not new: the one 5 by 7 `PixelFont` is reused with a treatment per era, and no font file is bundled.

Cost and battery. A sky frame is built at low resolution (at most 40,000 logical pixels on a 20:9 phone) and cached by era, screen size and a ten-minute step of the day, so a day builds at most 144 frames and a screen that is not changing builds none. There is no animation and no frame callback anywhere. That structure, not a measured milliampere figure, is the battery claim.

Storage. The chosen era is one of the stored settings Gnomon keeps (the others are the home layout, see Home pages, your place, see Sky truth, and what the learner holds): a private `SharedPreferences` file with a string key per setting, the era key holding the era id, written with `apply()`. Every stored setting passes through one small interface in `EraStore.kt`, and `SharedPreferences` appears only there. It is a platform class, so no dependency is added; the file is private to the app and not backed up. It is read once before the first frame. A missing, corrupt or retired value falls back to the default era. There is no random era, no daily era, no unlockable era and no era chosen from the clock, location or usage: the era is whatever the person last picked. Notification text is still never stored.

Later (not in this phase): 32-bit, 64-bit, 2000s and 2010s eras, with a software rasteriser as the leading approach for the 3D looks.

## Sky truth

The home sky shows the sun where it really is and tonight's real moon. It asks for no location permission, draws nothing continuously and adds no text to the home screen: no sunrise or sunset time is shown anywhere.

Algorithm and source. `Astro.kt` is a set of pure functions of a UTC instant and a place. The sun follows the NOAA solar equations, which are Meeus, Astronomical Algorithms, chapters 7 and 25, with the 0.833 degree convention for refraction and the solar radius; NOAA states about a minute of accuracy to 72 degrees latitude. The moon follows Meeus chapters 47 and 48 (position from the principal periodic terms, phase angle, illuminated fraction and the position angle of the bright limb); the phase times are found by solving the elongation with the same moon and sun. Everything is implemented in the repo from the published formulas under the repo's MIT licence. The unit tests compare it with an independent ephemeris (JPL DE421 through Skyfield, never part of the app): sunrise and sunset within 2 minutes up to 70 degrees latitude, the polar state exact, illumination within 0.01, phase times within 10 minutes. The measured worst cases at this commit are 0.5 minute, 0.0002 and 2.7 minutes.

Place. The sky is drawn for a place, with no permission asked. By default it is the representative point of the phone's time zone (the tz database zone.tab plus its link aliases, public domain), labelled "estimated from your time zone". A time zone is one point, so it can be wrong by an hour or more in a wide zone (measured against the real sun: A Coruna 8 to 29 minutes, Mumbai 55 to 69, Amarillo or Bismarck 33 to 78 on a US Central point, Kashgar 159 to 204 on a China point, and Tromso, Murmansk and Utqiagvik show the wrong polar state). So the PLACE screen, reached from the era screen, lets you pick one of 7,342 cities (Natural Earth populated places, public domain, ASCII names); that pick is stored as your place, a second small setting beside your era in the same private file, written through the same `EraSettings` interface, and USE MY TIME ZONE forgets it. A zone with no table row (UTC, a custom offset, an unknown id) gives no place, the sky falls back to the first phase's clock mapping, and the PLACE screen says so. Nothing is invented. The place is re-read when the app comes back to the front, so a changed time zone is picked up with no receiver. Place and date keep the frame cache honest: the key is era, size, place, date and the ten-minute step, so a day still builds at most 144 frames, and the astronomy runs only when a frame is built.

The scene. The view faces the equator (south in the north, north in the south). Screen x is the azimuth around the full circle, so the sun rises on the left and sets on the right in the north and the mirror in the south; screen y is the elevation, with the horizon at 70 percent of the height and 90 degrees at 12 percent. The sky takes one of six bands from the solar elevation: night (below -18 degrees), astronomical twilight, nautical twilight, civil twilight (to -0.833), the golden hour (to +6) and day. Each era maps the six bands into its own palette, so the 16-bit era still holds 20 colours and the 8-bit era still holds four colours in any tile. At the poles the sun stays up or down all day and the bands follow its elevation, with no special case beyond the hour-angle state in `Astro`. A disc is drawn while its centre is above -1 degree so it can rise out of the ridges.

The moon. Each pixel of the moon disc is lit when its sphere normal faces the sun, built from the phase angle and the sun's direction seen from the moon in the screen frame, which gives an exact elliptical terminator and mirrors the lit side by hemisphere with no special case. Unlit pixels are not drawn, so a new moon is simply invisible. The moon is drawn only while it is above the horizon, by day or by night. The sun and the moon share one disc size per era.

Not in this phase: any location permission or update, animation, sunrise text, manual latitude and longitude entry, moon names, tides, eclipses, planets and the 3D eras.

## Home pages

Two pages sit side by side: Home (the clock, the one Gnomon line and the needs-you list, as before) and the pinned page. The pinned page is the next page after Home, on its end side, so it sits to the right of Home in a left-to-right language: a finger swipe to the left (the finger moving right to left) brings it up, and a swipe to the right goes back. In a right-to-left language the pager mirrors, the way Android launchers do: the pinned page is still the next page, now on the left, so the swipe that brings it up moves left to right and the swipe back moves right to left. Mirroring follows the layout direction and is not a second code path. The pinned page wears exactly the ground of Home for the current era: both pages call one function (`HomeBackdrop`), so the sky, the wallpaper treatment, the colour and the texture are the same code, and a swipe reads as turning to a fresh page of the same home. The clock and the sky stay left to right. Home is always the page shown at start and after the Home button; nothing remembers the last page. The pinned page is not composed until it is first shown, so Home's first frame never waits for the layout or an icon; after that it stays composed, because taking it out again left the accessibility tree empty in the emulator test. The page buttons and the Back key jump to a page without an animation. Two buttons give a route that needs no swipe, for TalkBack and switch users: a Pinned button on Home and a Home button on the pinned page. The side was first built the other way round (pinned before Home); the owner's review on the phone moved it to the end side.

The pinned page is a fixed grid, described under Home grid below. A full page says so and refuses the pin. An empty page says one honest line and suggests nothing. Pin and unpin by a long press on an app in the drawer, or from the page. Nothing is reachable by dragging alone: the arrange sheet has the same actions as buttons, and TalkBack lists them as custom actions on every cell.

Folders hold up to 12 apps and do not nest. A new folder opens its name field at once; a blank name means the default name from the language file. A folder left with one app dissolves into that app, in the folder's own cell, and an empty folder disappears. An open folder has an ADD APP button that lists the apps that are not in it: an app pinned elsewhere moves in and frees its cell, an app that is not pinned is pinned straight into the folder. Folder names are trimmed, NFC-normalised and cut to 24 characters.

Icons. The drawer rows and the pinned page show each app's own icon, as the app supplies it (an adaptive icon keeps both layers) and never recoloured, set in a tile that wears the era's border and ground. They are read with `LauncherApps` (the launcher API, with the package manager as the fallback), neither of which needs a permission, and decoded off the main thread into a cache bounded by bytes; the tile is empty until the picture arrives and never shows another app's. The app list itself still comes from the launcher `<queries>` entry; Gnomon does not request `QUERY_ALL_PACKAGES`.

Stored. The home layout is one versioned string under one key of the same private settings file as the era: the component names (package and class) of the pinned apps, the folder names the person typed and the cell each entry sits in. It is not backed up (backup stays off in the manifest; a new phone starts with an empty pinned page), is never sent, and holds no notification text. A removed app leaves the page when Gnomon next resumes; an updated app stays, even if its launcher class was renamed; a failed or partial app query changes nothing. There is no receiver and no callback: a removal happens in another app, and Gnomon reconciles on resume. Work-profile apps are not listed in the drawer, so none can be pinned.

No badges. There are no badges or counts on icons, not even as an option, no suggested apps, no recents and no ordering by use: nothing records a launch, so there is nothing to sort by. The drawer stays alphabetical and the pinned page stays as the person arranged it. There is no animation loop. The pinned page shows nothing about notifications.

Not in this phase: badges, widgets, app shortcuts, work-profile apps, icon packs, a second grid page, autoscroll while dragging, calls placed from Gnomon, and any quantised or monochrome icon style.

## Home grid

Spec 682. The pinned page is a fixed grid of 4 columns by 6 rows: 24 cells, the same cap as before. The shape does not follow the window, because a stored cell number must mean the same cell on every screen and under every font size (wider windows get wider cells, not more of them; a large font makes the rows taller and the page scrolls). Row height is one value for every row (the icon and two lines of label at the current font scale, never under 88 dp), so a point on the screen maps to a cell by arithmetic alone. In a right-to-left language cell 0 is at the right.

An icon can sit in any cell. A long press picks it up and a drop on any cell works: an empty cell takes it; an occupied cell and the dragged entry swap places; holding an app over an app or a folder for the dwell time, 450 ms, shows a ring around that cell, and letting go then makes a folder (or adds the app to the folder). The dwell is one constant (`FOLDER_DWELL_MS`). A folder never nests: dropped on anything it swaps. A full folder refuses and the app returns. A release outside the grid does nothing. Unpinning leaves a hole and nothing slides to fill it; pinning takes the first empty cell, row by row. The arrange sheet and the TalkBack actions add MOVE UP and MOVE DOWN beside MOVE EARLIER and MOVE LATER: one cell each, and an occupied cell swaps. There is one grid page: the pager is locked while an icon is held, so a drag toward the screen edge cannot turn the page, and home keeps no icons.

The stored text is version 2: one line per occupied cell, `A`, the cell and the component key, or `F`, the cell, the folder name and its keys. Version 1 (an ordered list) is still read, into cells 0 upward in its old order; a cell number that is taken or off the grid re-seats that entry in the first empty cell, so a damaged line never costs an app. Writing is always version 2.

### Phone button

A PHONE button on home and on the pinned page opens the system dialer with no number, through the dial action (`ACTION_DIAL`). It places no call: the person presses call in the dialer. Gnomon asks for no permission to do this, reads no contact and no call history, and stores nothing; the system dialer already holds the person's favourites and recents. If the phone has no dialer the start fails with `ActivityNotFoundException`, which is caught and answered with one short line; the manifest gains no queries entry. Options weighed and refused: a one-tap call needs `CALL_PHONE`, which would let a launcher dial unseen and saves one tap; an in-app contact list needs `READ_CONTACTS`, the whole address book for a convenience the system dialer already gives. Favourite tiles picked through the system contact picker stay a possible later step; they would store a name and a number on the phone.

### Testing on a real phone

The emulator is the default target. One dev phone may be named in the caller's shell for a real-touch run: `GNOMON_DEVICE_SERIAL` names it, `GNOMON_DEVICE_ALLOW` must list the same value (comma separated, exact, no wildcard), and the phone's own model must read as `GNOMON_DEVICE_MODEL` (default Pixel 8 Pro). Anything else is refused before any other adb call: an unlisted serial, a missing or empty allow-list, a wildcard, a different serial, an empty serial, a model that does not match. The values are never written to a file, a log or this repository, and the output says only that the device is listed. A device run installs over the existing build, clears only Gnomon's own data, never removes anything, and puts the animation scales back. `make e2e-guard-selftest` proves the guard without any device.

## Home screen anatomy

From top to bottom:

1. **LED clock and date.** 24 hour, sun coloured, over clear sky.
2. **GNOMON pane.** One calm line from a fixed template: a greeting for the hour, then how many things need you and how many are held back, or a timed all-clear when nothing needs you ("Nothing needs you as of 8:31."). Without notification access it says that Gnomon cannot see notifications yet and needs access. No model writes it.
3. **SETUP pane.** Shown only while a step is missing: the stock Home app prompt (via `ROLE_HOME`) and a link to Notification access. Derived from live role and listener state every time the screen resumes; nothing is stored.
4. **NEEDS YOU pane.** At most five notifications. Each row shows the app name, the title and text, one line saying why it is there, and three buttons: OPEN, which fires the notification's own target, NOT IMPORTANT, which teaches Gnomon to hold this kind back, and (for a person) INNER CIRCLE, which always shows that person. Gnomon never dismisses or edits a notification.
5. **HELD BACK pane.** The count of notifications that did not make the list, and a SHOW LIST button that opens them, each with the reason it is held and an ALWAYS SHOW button. Low-importance notifications are counted. Gnomon acts on nothing in another app, so it says "held back" and never claims to have dealt with anything; they all remain in the notification shade. Without notification access the pane says the count is unknown until access is granted, and the needs-you pane says Gnomon cannot see notifications yet.
6. **Prompt bar.** Opens the app drawer: every launchable app except Gnomon, sorted ignoring case, with a search field that matches label substrings.

Ranking, in words (the full account is `docs/ranking.md`): ongoing, media, progress, group-summary and system-category notifications are never listed or counted. Every other notification starts from a prior built from structure only (a conversation the system flags, a call, an alarm or a reminder surfaces; an unknown app, a promotion-like category or a low-importance channel does not) and learns from what you do with Not important, Always show, Inner circle, opens and swipes, per app, channel and person, on the phone only. A reply-capable notification sorts higher, and the order decays with age. Ties break by notification key so the order is stable. Ranking reads no title or text.

## The agency ladder

How much Gnomon may do for you, adapted to what Play policy and good manners allow. Each rung is a separate decision, opt-in, and reversible.

- **Rung 1: Watch.** Read notifications through a `NotificationListenerService` and tell you what needs you. Nothing on the phone changes. This is P1.
- **Rung 2: Sort.** Group, rank and quiet the list using a ranking that learns on the phone (by consequence, with an always-through list of people and senders that bypass it, called Inner circle and Always show), and later optionally a model you connect yourself. Still no change to your notifications. P2 is the first part of this rung.
- **Rung 3: Draft.** Prepare a reply and show it to you. Nothing is sent until you tap send, in the app that owns the conversation.
- **Rung 4: Act on a notification.** Use the notification's own actions, including a reply through `RemoteInput`, but only after an explicit tap on that specific action. Gnomon never acts without a tap, and it never uses an `AccessibilityService` to drive other apps.

## Phase path

- **P1 (this phase).** Repository docs, the Compose launcher shell, the Field Terminal home, a deterministic needs-you list, unit tests, mutation checks and an emulator end to end. No INTERNET permission.
- **P2 (learned ranking).** Learned ranking on the phone: structural cold-start priors, an Elo learner ported from an earlier project, reasons on every row, an Inner circle, a held-back list and "What Gnomon learned". It stores ratings and counts only, encrypted and left out of backup, and adds no permission. The connect-a-brain phase below moves to a later number.
- **Later: connect a brain.** an optional, opt-in connection to any OpenAI-compatible endpoint or a Claude API key you supply. This is the first phase that needs the network, so it is the first to add the INTERNET permission, a prominent disclosure and an updated Data safety form. It stays off until you turn it on.
- **P3a (Spec 655).** On-device chat with Qwen3-1.7B (Apache-2.0) run by llama.cpp, delivered as one install-time asset pack, with a fixed turn budget (the assembler is a pure, tested function), an encrypted SQLCipher memory with full-text recall, a core profile of at most 40 editable facts, a What Gnomon knows screen with forget one and forget everything, and tool-quoted time, date and held-back count. See chat-memory.md and MODELS.md.
- **P3b.** Semantic recall (a second small model, same runtime), session-end summaries as recall units, consolidation while charging, "Keep that?" promotion by tap, decay of stale facts.
- **P3c.** Patterns (reach and visit counts and times, never text), the anti-pull behaviours that use them, and an opt-in "tell me when I've been chatting a while".
- **P3d.** Drafts (Rung 3) and a model-written Gnomon line, still showing you everything before anything is sent.
- **P4.** Acting on a notification (Rung 4) with per-action confirmation.

Out of scope for P1: any model, connect-a-brain, the assistant role, a Play listing or upload, Play signing keys, widgets, wallpaper changes, persistence of any kind. (P2 adds the one learned file described below; the rest stays out of scope.)

## Play Store policy notes

- **Target API.** Play requires new apps to target API level 36. Gnomon compiles and targets API level 36 and supports Android 10 (API 29) and later, the first release with `RoleManager` and `ROLE_HOME`.
- **Home role.** Gnomon asks for `ROLE_HOME` through the stock system prompt (`RoleManager.createRequestRoleIntent`). It does not hide, disable or replace any other app or setting.
- **App list.** The drawer uses a `<queries>` entry for the launcher intent. It does not request `QUERY_ALL_PACKAGES`, which Play restricts.
- **Notifications.** Reading notifications uses a `NotificationListenerService`, enabled by the user on the system Notification access screen. The app explains why before sending you there. Text is read in memory only and is never stored, logged or sent. P2 stores one more thing, the learner's ratings and counts (no text), in an encrypted file that is excluded from backup and never leaves the phone.
- **No accessibility service.** Play limits `AccessibilityService` to accessibility use. Gnomon does not declare one and never will for automation.
- **Sensitive data.** No SMS, call log or contacts permissions. No device admin. No component disabling.
- **Data safety.** Gnomon collects and shares nothing; the learned file stays on the phone. The release manifest declares one permission, PACKAGE_USAGE_STATS, for opt-in reach counts (visit counts and foreground time per app per day, never screen content; off until the person grants usage access in Android and turns reach on). The build checks that nothing else is declared, INTERNET and QUERY_ALL_PACKAGES least of all.
- **Signing.** Release signing is left to Play App Signing; no key is in this repository.

## Diagnostics

Spec 657. When Gnomon misbehaves the owner can see what happened inside the app and send it to a place they pick, while Gnomon itself sends nothing and holds no INTERNET permission.

- **Event log.** A fixed enum of event codes with up to two numbers each, never a string, so notification, chat and memory text cannot reach it by construction. It is a ring of at most 300 events and 24 KB, expiring after seven days, in the app's no-backup folder. The one write path takes an event and two numbers; a build check pins its shape, and no chat, memory, model or UI code may refer to diagnostics.
- **Crash record.** An uncaught-exception handler, installed in the application object so a crash at boot is caught, writes one small record: versions, device model, era, sky phase and a trace of class names and frames with every message removed (a whitelist projection, never a filtered copy, fuzzed with planted text). It then hands the crash to the system's own handler. On Android 11 and newer the system's exit history is read for the reason numbers only.
- **Gnomon health.** A screen opened from the drawer in the Field Terminal look: listener bound, home role held, the chat model line (a hook the activity fills with numbers and flags), storage sizes, the last crash and the recent events in words.
- **Report a problem.** The full report as plain text first, then Share (a plain-text share sheet, so the person picks the app) or GitHub (the browser opens a prefilled new-issue link holding a shorter copy). Gnomon sends nothing; the app you choose sends this. No file, no FileProvider and no new exported component: the one manifest change of the Play kernel (K1) is a single ACTION_SEND text/plain intent-filter with CATEGORY_DEFAULT on the already-exported MainActivity (the share sheet, no permission), checked on the merged release manifest by `make play-manifest-check`.
- **Release builds.** The forced-crash receiver the end to end run uses lives in the debug source set only and is absent from the release APK. See `release-process.md` for the checks before an upload.

## Setup and leaving

Setup: open Gnomon, tap SET HOME and accept the stock Home app prompt, then tap ALLOW and turn on Notification access.

Leaving: Settings, Apps, Default apps, Home app, and pick another launcher. The stock launcher returns at once. To withdraw the notification grant: Settings, Notifications, Notification access. Uninstalling removes Gnomon completely, including the era setting and the learned file; it keeps no data to clean up. Reset learning in the app drawer deletes the learned file without uninstalling.

A launcher must never trap you. Back does nothing on the home screen except close the drawer, and Gnomon never blocks a way out of itself.

## Decisions and open questions

Decisions taken for P1 (the owner may overturn them):

1. The application id is `ai.talkingrock.gnomon`. It is permanent once on Play, so change it before the first upload or never.
2. `minSdk` 29, `compileSdk` and `targetSdk` 36.
3. App list through a launcher `<queries>` entry, not `QUERY_ALL_PACKAGES`. The drawer excludes Gnomon itself.
4. Needs-you holds at most five items; held back is eligible minus needs-you.
5. P1 stores, logs and sends nothing but the era. P2 adds the encrypted learned file (amendment 653-4). Setup state comes from the live role and listener state.
6. Release signing is left to Play App Signing.

Open questions:

- Whether the daily phone should run Gnomon, or a second device first.
- Whether a later phase should offer a small on-device model for sorting instead of, or as well as, an endpoint the user connects.
- Icon and name finish: the launcher icon is a placeholder sundial blade.
