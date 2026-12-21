# Gnomon release process

Gnomon has no INTERNET permission (its one permission is the opt-in PACKAGE_USAGE_STATS for reach counts), no analytics and no crash SDK. This page lists what to run and what to read before a build goes to Google Play. Play Console steps beyond this checklist are out of scope here.

## Before an upload

Run these from a clean checkout. Each prints a result line; a release is not cut while any of them is red.

1. `make test-count` prints `TESTS_PASSED=<n>` for the whole unit suite.
2. `make apk-facts` prints the release manifest facts: exactly one permission, PACKAGE_USAGE_STATS (opt-in usage access, checked against the allowlist READ_CONTACTS, READ_CALENDAR, PACKAGE_USAGE_STATS: any other permission, including INTERNET and QUERY_ALL_PACKAGES, fails the target), no INTERNET, no QUERY_ALL_PACKAGES, not debuggable, no backup, and exactly two exported components (the notification listener and the main activity). The Application class and the data extraction rules are the only manifest attributes diagnostics add.
3. `make manifest-permissions-raw` is a second, independent reading of the permission list; between its header and end lines there must be only `android.permission.PACKAGE_USAGE_STATS`.
4. `make purity-facts` and `make aab-facts` check the native library and the bundle (no network symbol, no Google package, the install-time model pack).
5. `make fuzz-diag` prints the redactor fuzz result with zero leaks, and `make diag-mutants` shows that the diagnostics tests catch six deliberate breakages.
6. `make i18n-check` and `make lint-i18n` keep every sentence in the string resources and the language and direction checks at error.

## Debug-only hooks stay out of the release

Reproducibility hooks (today the forced-crash receiver, later a fixed chat sampling seed) live in `app/src/debug`, which Gradle merges into debug builds only. Nothing in `app/src/main` may name a debug switch, a fixed seed or the receiver, and the release APK must hold no class in a `gnomon.debug` package. The debug-only rule is checked on the built APKs: the release has none and the debug build has the hook, so a broken listing cannot pass as absence.

## Play pre-launch report

After an upload to an internal or closed testing track, Play Console runs a pre-launch report on its own test devices. Read it before promoting the build: crashes, not-responding stops, accessibility findings and security warnings. Treat a crash there like one from the owner's phone: it is a trace of class names and frames, and the same fix and the same regression test apply.

## Android vitals

Android vitals in Play Console shows crash and not-responding rates only for phones where the owner switched on usage and diagnostics in the system settings. That reporting is Android's own, outside Gnomon, and Gnomon neither sends it nor controls it. For everyone else the signal is the owner's own Report a problem, which is shared on purpose, by the app they choose. Do not read a quiet vitals page as proof that nothing goes wrong.

## After a release

Check the privacy text in `privacy.md` against the build: it must say what the build stores (event codes, one crash record, seven days, app-private, not backed up) and that Gnomon sends nothing. If a later phase adds the network, that text, the permission disclosure and the Play Data safety form change before the build ships.
