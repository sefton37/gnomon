# Gnomon

A launcher for Android that makes the phone feel like a calmer operating system. You open your phone and get one line on the state of things, a short list of the notifications that need you, and a count of the rest as held back. Nothing leaves the device.

Package `ai.talkingrock.gnomon`. Source: <https://github.com/sefton37/gnomon>.

## What Gnomon is

Gnomon is the upright blade of a sundial: it does one thing, and it tells you the time. This app is a home screen built in Kotlin and Jetpack Compose that replaces the stock launcher only while you choose to keep it, and that reads your notifications to answer one question: what needs me right now?

What the first phase (P1) does:

- **Home screen.** An LED clock, a sky that follows the real time of day (a dithered pixel scene drawn at low resolution and scaled up with nearest-neighbour filtering, so every block stays sharp), one Gnomon line, a needs-you list, and a held-back count.
- **Needs you.** A `NotificationListenerService` reads active notifications and a deterministic, tested ranking picks at most five. People and messages come first, then calls and reminders; ongoing, media, progress, group-summary and low-importance notifications are never eligible. Everything else eligible is counted as held back; Gnomon acts on nothing in P1. There is no model in P1: the line on the screen is a fixed template.
- **App drawer.** Every launchable app except Gnomon itself, sorted, with search.
- **Setup.** Two stock prompts: Android's own Home app prompt, and the system Notification access screen. Both are derived from live state each time; Gnomon stores no flag.

- **Eras.** The background and chrome can be drawn in four computing eras, picked once from the drawer: 70s phosphor (1-bit), 80s 4-bit, 80s 8-bit and 90s 16-bit (the default Field Terminal). The era is one of the stored settings Gnomon keeps; it is a private on-device setting, never random, and never sent anywhere. See the Eras section of the design plan.
- **Sky truth.** The home sky draws the real sun and moon: the sun where it is now, the sky following your real local sunrise and sunset, and the moon with tonight's phase and lit side. The place is the representative point of your phone's time zone, or a city you pick on the PLACE screen (from the era screen); there is no location permission, nothing is drawn continuously and the home line shows no times. See the Sky truth section of the design plan and [docs/data-sources.md](docs/data-sources.md).
- **Home pages.** Swipe from home toward the end side (to the right in a left-to-right language) to reach the pinned page: a grid of the few apps you choose, up to 24 entries, where you put them. Pin an app with a long press in the drawer. The page is a fixed grid of 4 by 6 cells where an icon sits in any cell you drop it on (let go at once to swap two icons, hold over an app until the ring shows to make a folder), with the arrange sheet's buttons for everything a drag does. Folders open, rename and take new apps with an ADD APP list. A PHONE button on home and on the pinned page opens the phone's own dialer; Gnomon never places a call. The drawer rows show each app's real icon. The layout is stored on the phone only, is not backed up, and there are no badges, counts, suggestions or recents. See Home pages in the design plan.

What Gnomon does not do: it has no INTERNET permission, no location permission, no storage of notifications or apps (the stored settings are the era, the home layout, your place if you pick one, the learner's ratings and your chat memory, all on the phone, the last two encrypted), no logging, no analytics, no crash reporting, no accessibility service, no SMS, call log or contacts access, and no cloud model: the chat model runs on the phone.

**Chat.** A CHAT button on the home screen opens an on-device chat with a small open-weight model (Qwen3-1.7B, run by llama.cpp). Gnomon remembers what you said in an encrypted file, shows where each recalled thing came from, and lets you see, edit and forget all of it under What Gnomon knows. The time, the date and the held-back count are read from the phone, not guessed by the model. See [docs/chat-memory.md](docs/chat-memory.md), [docs/MODELS.md](docs/MODELS.md) and [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md). After cloning, run `git submodule update --init` for llama.cpp and `make fetch-model` for the model file. See [docs/design-plan.md](docs/design-plan.md) for the look, the phase path and the Play policy notes, and [docs/privacy.md](docs/privacy.md) for the privacy draft.

## Principles

These come from the Talking Rock project and carry over unchanged.

1. **Local first.** Center your data around you, not a data center. Notification text is read on the device and stays on the device.
2. **Zero trust.** Intent verified, permission asked for. Gnomon never acts on a notification without a tap, and in P1 it never acts on one at all.
3. **No trackers.** No analytics, no crash reporting, no ad networks, no third-party services. The release manifest declares one opt-in permission (usage access, for reach counts) and nothing else, which is checked by a test of the built package, not by a promise.
4. **Minimal dependencies.** Every dependency is a trust decision. Gnomon uses AndroidX, Kotlin and JUnit, and nothing else.
5. **Transparency by default.** This repository is public so anyone can check that the app does what it says.
6. **Leave cleanly.** Pick another home app in Settings and the stock launcher returns. Nothing else on the phone changed.

## Setup and leaving

1. Install Gnomon from the Play Store. (Until then, `make install-phone ANDROID_SERIAL=<serial>` installs a debug build for testing.)
2. Open it. In the SETUP pane tap **SET HOME** and accept Android's stock Home app prompt.
3. Tap **ALLOW** and turn on Notification access for Gnomon on the system screen.
4. The home screen fills in. Tap the bar at the bottom for the app drawer.

To leave: Settings, Apps, Default apps, Home app, and choose another launcher. To remove the notification grant: Settings, Notifications, Notification access. Uninstalling Gnomon removes everything it keeps, your chats included.

## Build and test

JDK 21 and the Android SDK (platform 36, build-tools 36) are required. Each make target runs one Gradle task.

    make test-count        # unit tests, prints TESTS_PASSED=<n>
    make build-debug       # debug APK
    make build-release     # release APK (unsigned; signing is left to Play App Signing)
    make build-bundle      # release AAB
    make apk-facts         # facts read from the release manifest
    make mutants           # six deliberate breakages, each must fail the unit tests
    make e2e               # headless emulator run with a real home role, listener and posted notifications
    make shots-check       # judge the screenshots of the last e2e run
    make era-mutants       # six deliberate era breakages, each must fail the unit tests
    make e2e-eras          # emulator run: pick each era through the drawer, relaunch, check the home screen
    make eras-shots-check  # judge the era screenshots of the last e2e-eras run
    make eras-perf         # cold-start time in each era on the emulator
    make i18n-check        # no hard-coded UI text; see docs/i18n.md for the language, clock and layout rules
    make pinned-mutants    # fifteen deliberate breakages of the grid, the codec and the icon cache
    make e2e-grid          # emulator run: free placement, swap, pause-to-fold, folders, the phone button
    make e2e-guard-selftest # the real-device guard, proved with no device (see Testing on a real phone in the design plan)
    make fuzz-report       # seeded fuzz of the turn budget and the recall query, with hit counts
    make mutants-chat      # seven deliberate chat and memory breakages, each must fail the unit tests
    make e2e-store         # instrumented tests of the encrypted memory on the emulator
    make battery-prompts   # assemble the battery prompts with the real Kotlin assembler and the model's tokenizer
    make battery-run       # send them through llama.cpp and grade the answers
    make battery-selftest  # the grader must reject six bad transcripts and accept one faithful one
    make e2e-chat          # emulator run of chat on the real app path, then shots-check-chat judges the screenshots
    make bench-phone       # first-token time and decode speed at the full budget on a named phone
    make aab-facts         # facts read from the release bundle: the install-time model pack and the size limits
    make purity-facts      # no network symbols in the native library, no Google packages in the dex
    make fetch-model       # download the chat model and check its hash (see docs/MODELS.md)

Online and offline: a fresh clone has an empty Gradle cache, so the first build needs network access and `make` runs Gradle online. Once the cache holds this project's dependencies, `make` runs Gradle with `--offline` automatically, so a machine without network still builds. Override either way: `GNOMON_ONLINE=1 make test-count` forces online (needed after a dependency change), `GNOMON_OFFLINE=1 make test-count` forces offline. The repository holds no offline switch in `gradle.properties`.

## Provenance

Gnomon is by the same author as Talking Rock, RIVA and Cairn. The voice and principles are borrowed from the Talking Rock site (MIT) and from RIVA (MIT); Cairn has no licence file, so only its structure and wording ideas are borrowed, never code. The build toolchain and test layout follow an earlier project by the same author. The pixel font is drawn in this repository (MIT); notification and app text uses the system font. No third-party font is bundled. The chat feature reuses llama.cpp (MIT), SQLCipher (BSD-style) and a JNI bridge adapted from Lithium (MIT); every part and its licence is listed in [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).

## Licence

MIT. See [LICENSE](LICENSE).
