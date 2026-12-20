# Gnomon: every check runs through a target here, so stored checks never need an interpreter on their own line.
# Toolchain notes: JDK 21 (the default java may be newer than Gradle supports); one Gradle task per make target.
# Offline or online: a fresh clone has an empty Gradle cache, so the default is ONLINE and gradle.properties holds no
# offline switch. When the Gradle cache already holds this project's dependencies, make runs Gradle with --offline
# (so a sandbox without network still builds). Force online with GNOMON_ONLINE=1, force offline with GNOMON_OFFLINE=1.
# The make-target and tool layout follows an earlier project by the same author.
SHELL       := /bin/bash
PYTHON      ?= python3
export JAVA_HOME ?= /usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME ?= $(HOME)/Android/Sdk
SDK         := $(ANDROID_HOME)
BUILD_TOOLS := $(SDK)/build-tools/36.0.0
APKANALYZER := $(SDK)/cmdline-tools/latest/bin/apkanalyzer
DEBUG_APK   := app/build/outputs/apk/debug/app-debug.apk
RELEASE_APK := app/build/outputs/apk/release/app-release-unsigned.apk
APK         ?= $(RELEASE_APK)
GRADLE_CACHE := $(if $(GRADLE_USER_HOME),$(GRADLE_USER_HOME),$(HOME)/.gradle)/caches/modules-2/files-2.1/androidx.compose.ui
ifeq ($(GNOMON_ONLINE),)
ifneq ($(or $(GNOMON_OFFLINE),$(wildcard $(GRADLE_CACHE))),)
GNOMON_GRADLE_FLAGS := --offline
endif
endif
GRADLE      := ./gradlew $(GNOMON_GRADLE_FLAGS)
export DEBUG_APK RELEASE_APK BUILD_TOOLS SDK GNOMON_GRADLE_FLAGS

.PHONY: fuzz-report mutants-chat purity-facts aab-facts fetch-model e2e-store e2e-chat shots-check-chat bench-phone \
        battery-prompts battery-run battery-selftest battery-cases \
        build-debug build-release build-bundle test-run test-count test-names apk-facts manifest-permissions-raw \
        mutants e2e e2e-selftest shots-check install-phone era-mutants e2e-eras eras-shots-check eras-perf \
        i18n-check lint-i18n i18n-mutants e2e-i18n i18n-shots-check \
        rank-score rank-corpus-check elo-golden-check rank-mutants e2e-rank \
        pinned-mutants e2e-pinned e2e-pinned-a11y pinned-shots-check pinned-perf \
        e2e-grid e2e-grid-a11y e2e-grid-device e2e-guard-selftest \
        sky-mutants astro-fuzz e2e-sky sky-shots-check gen-places gen-astro-reference \
        play-manifest-check e2e-play

# A fresh worktree (a lane, the Runway's integration tree) has an empty llama.cpp submodule directory, and CMake cannot configure
# without it. Every native build target depends on this file, which tools/ensure_llama.py fills from the repo's shared git store.
LLAMA_CMAKE := app/src/main/cpp/vendor/llama.cpp/CMakeLists.txt
$(LLAMA_CMAKE):
	@$(PYTHON) tools/ensure_llama.py

build-debug: $(LLAMA_CMAKE)
	@$(GRADLE) assembleDebug

build-release: $(LLAMA_CMAKE)
	@$(GRADLE) assembleRelease

build-bundle: $(LLAMA_CMAKE)
	@$(GRADLE) bundleRelease

# Unit tests. The results directory is cleared first so Gradle cannot skip the run as up to date.
# One chain of checks (a story's DoD list, .tk/test.sh) calls this many times; the suite runs once per exact set of sources
# (tools/test_stamp.py) and the other calls reuse its results. Any edit to a source file, or any slice-run that rewrites the results,
# makes the stamp stale and the next call runs the whole suite again. FORCE=1 always runs it.
test-run:
	@if [ -z "$(FORCE)" ] && $(PYTHON) tools/test_stamp.py check; then echo "unit suite: already passed on these exact sources, reusing its results"; \
	else $(PYTHON) tools/test_stamp.py clear && rm -rf app/build/test-results/testDebugUnitTest && $(GRADLE) testDebugUnitTest && $(PYTHON) tools/test_stamp.py write; fi

test-count: test-run
	@$(PYTHON) tools/test_report.py count

# make test-names NAMES="a b c": each named test must exist and have passed.
test-names: test-run
	@$(PYTHON) tools/test_report.py names $(NAMES)

# Facts read from the release APK's manifest (aapt2).
apk-facts: build-release
	@$(PYTHON) tools/apk_facts.py

# A second, independent reading of the permission list (apkanalyzer). Header line, one line per permission, end line.
# make manifest-permissions-raw APK=<path> reads another APK (used as a negative control).
manifest-permissions-raw: $(LLAMA_CMAKE)
	@if [ "$(APK)" = "$(RELEASE_APK)" ] && [ ! -f "$(APK)" ]; then $(GRADLE) assembleRelease > /dev/null 2>&1; fi
	@echo "PERMISSIONS_BEGIN"
	@$(APKANALYZER) manifest permissions "$(APK)" 2>&1
	@echo "PERMISSIONS_END"

# Six deliberate breakages in scratch copies; the unit tests must fail for every one.
mutants:
	@$(PYTHON) tools/mutants.py

# Emulator end to end (headless AVD): real home role, real listener grant, real posted notifications.
e2e: build-debug
	@$(PYTHON) e2e/run_e2e.py run

e2e-selftest:
	@$(PYTHON) e2e/run_e2e.py selftest

# Judge the screenshots of the last e2e run, then prove the judge rejects five bad inputs.
shots-check:
	@$(PYTHON) tools/shots_check.py run
	@$(PYTHON) tools/shots_check.py selftest

# Sideload the debug build onto a phone for testing. Always names the device; with no serial it touches nothing.
install-phone:
	@if [ -z "$(ANDROID_SERIAL)" ]; then \
	  echo "NEED_SERIAL: run make install-phone ANDROID_SERIAL=<serial> (adb devices lists it)"; exit 2; fi
	@$(MAKE) --no-print-directory build-debug
	@$(SDK)/platform-tools/adb -s "$(ANDROID_SERIAL)" install -r "$(DEBUG_APK)"

# Eras (spec 656). Six deliberate era breakages in scratch copies; the unit tests must fail for every one.
era-mutants:
	@$(PYTHON) tools/era_mutants.py

# Emulator end to end for the picker: every era picked through the drawer, persisted, home still working.
e2e-eras: build-debug
	@$(PYTHON) e2e/run_eras.py run

# Judge the era screenshots of the last e2e-eras run in pixels, then prove the judge rejects six bad inputs.
eras-shots-check:
	@$(PYTHON) tools/eras_check.py run
	@$(PYTHON) tools/eras_check.py selftest

# Cold-start time in each era on the emulator (median of three).
eras-perf: build-debug
	@$(PYTHON) e2e/run_eras.py perf

# Global foundations (spec 659). No hard-coded user-facing literal in the UI code: scan, then prove the scan itself
# finds a planted literal and rejects three bad inputs.
i18n-check:
	@$(PYTHON) tools/i18n_check.py run
	@$(PYTHON) tools/i18n_check.py selftest

# Lint with the five language and direction checks set to error in app/build.gradle.kts.
lint-i18n:
	@$(GRADLE) lintDebug

# Seven deliberate breakages of the global foundations in scratch copies; the unit tests must fail for every one.
i18n-mutants:
	@$(PYTHON) tools/i18n_mutants.py

# Emulator end to end for the pseudolocales, native digits, the 12 and 24 hour setting, 48 dp targets and large text.
e2e-i18n: build-debug
	@$(PYTHON) e2e/run_i18n.py run

# Judge the screenshots of the last e2e-i18n run in pixels, then prove the judge rejects six bad inputs.
i18n-shots-check:
	@$(PYTHON) tools/i18n_shots.py run
	@$(PYTHON) tools/i18n_shots.py selftest

# Learned ranking (spec 661). The golden Elo cases are rebuilt from the Lithium tree's own constants and compared with
# the committed file (LITHIUM_DIR names the tree; the default is ~/dev/Lithium).
elo-golden-check:
	@$(PYTHON) tools/elo_golden.py check

# The synthetic corpus is regenerated from its seeds and compared with the committed files.
rank-corpus-check:
	@$(PYTHON) tools/rank_corpus.py check

# Replays the corpus for one seed through the real ranker and prints the EVAL_SUMMARY and FLOOD lines.
# Old results are cleared first so Gradle cannot skip the run as up to date.
rank-score:
	@rm -f app/build/rank/score-$(SEED).txt
	@rm -rf app/build/test-results/testDebugUnitTest
	@RANK_SEED=$(SEED) $(GRADLE) -q testDebugUnitTest --tests 'ai.talkingrock.gnomon.CorpusEvalTest.evaluatesTheSelectedSeed' > /dev/null
	@cat app/build/rank/score-$(SEED).txt

# Eight deliberate ranking breakages in scratch copies; the unit tests must fail for every one.
rank-mutants:
	@$(PYTHON) tools/rank_mutants.py

# Emulator end to end for the learned ranking: seven scenarios on the real listener.
e2e-rank: build-debug
	@$(PYTHON) e2e/run_rank.py run

# Home pages (spec 662). Eight deliberate breakages of the layout, the codec and the icon cache in scratch copies; the
# unit tests must fail for every one.
pinned-mutants:
	@$(PYTHON) tools/pinned_mutants.py

# Emulator end to end for the home pages: drawer icons, the swipe between pages, pin, arrange, folders, persistence.
e2e-pinned: build-debug
	@$(PYTHON) e2e/run_pinned.py run

# Emulator end to end for access and direction: 48 dp targets, roles, long press, the non-swipe route, the mirrored
# language, the expanded pseudolanguage and large text.
e2e-pinned-a11y: build-debug
	@$(PYTHON) e2e/run_pinned.py a11y

# Judge the screenshots of the last e2e-pinned run in pixels, then prove the judge rejects six bad inputs.
pinned-shots-check:
	@$(PYTHON) tools/pinned_shots.py run
	@$(PYTHON) tools/pinned_shots.py selftest

# Cold start with an empty layout and with 24 pins and two folders, in two eras (median of three).
pinned-perf: build-debug
	@$(PYTHON) e2e/run_pinned.py perf

# Home grid (spec 682). Emulator end to end for free placement, swap, pause-to-fold, folders, the page boundary,
# persistence and the dial button.
e2e-grid: build-debug
	@$(PYTHON) e2e/run_grid.py run

# Emulator end to end for the grid's access and direction: 48 dp, the button routes, mirrored, expanded, large text.
e2e-grid-a11y: build-debug
	@$(PYTHON) e2e/run_grid.py a11y

# The same grid on ONE dev phone, only when the environment names it (GNOMON_DEVICE_SERIAL and GNOMON_DEVICE_ALLOW, the
# same value in both; GNOMON_DEVICE_MODEL when it is not a Pixel 8 Pro). With nothing named it prints DEVICE_SKIPPED and fails.
e2e-grid-device: build-debug
	@$(PYTHON) e2e/run_grid.py device

# The real-device guard, proved with no device: six refusals, two accepts, and a weakened guard must be caught.
e2e-guard-selftest:
	@$(PYTHON) tools/e2e_guard_check.py

# Guard engine (Spec 683): the pure Kotlin module guard/. The results folder is cleared so Gradle cannot skip the run.
.PHONY: guard-test-run guard-test guard-test-names guard-run guard-mutants guard-pack-check guard-scan
guard-test-run:
	@rm -rf guard/build/test-results/test
	@$(GRADLE) :guard:test

guard-test: guard-test-run
	@$(PYTHON) tools/test_report.py --guard count

# make guard-test-names NAMES="a b c": each named engine test must exist and have passed.
guard-test-names: guard-test-run
	@$(PYTHON) tools/test_report.py --guard names $(NAMES)

# The command-line runner: JSON lines on stdin, one verdict line per input on stdout. The bake-off measures this.
# make guard-run GUARD_PACK=<pack.json> < inputs.jsonl > verdicts.jsonl
GUARD_PACK ?= guard/pack/guard-pack-v1.json
guard-run:
	@$(GRADLE) -q :guard:guardCliJar > /dev/null
	@java -jar guard/build/libs/guard-cli.jar $(GUARD_PACK)

# Eight deliberate breakages of the engine in scratch copies; the engine tests must fail for each.
guard-mutants:
	@$(PYTHON) tools/guard_mutants.py

guard-pack-check:
	@$(PYTHON) tools/guard_pack_check.py

# The same independent reading of pack v2 (Spec 701).
.PHONY: guard-pack-check-v2
guard-pack-check-v2:
	@$(PYTHON) tools/guard_pack_check.py guard/pack/guard-pack-v2.json

# Public-repo scan over guard/ and bakeoff/guard/ (tree and history) with a planted control.
guard-scan:
	@$(PYTHON) tools/guard_scan.py

# Sky truth (spec 658). Seven deliberate sun, moon, place and cache breakages in scratch copies; the unit tests must fail for every one.
sky-mutants:
	@$(PYTHON) tools/sky_mutants.py

# The property test over seeded instants and places. Prints one FUZZ_HITS line: the sample count and a hit count for every shape.
astro-fuzz:
	@$(GRADLE) cleanTestDebugUnitTest testDebugUnitTest --tests 'ai.talkingrock.gnomon.AstroFuzzTest' > /dev/null
	@sed -n 's/.*\(FUZZ_HITS samples=.*\)$$/\1/p' app/build/test-results/testDebugUnitTest/TEST-ai.talkingrock.gnomon.AstroFuzzTest.xml | head -1

# Emulator end to end for the real sky: eight scenarios with the device clock and time zone set, the place picked through the screen.
e2e-sky: build-debug
	@$(PYTHON) e2e/run_sky.py run

# Judge the sky screenshots of the last e2e-sky run in pixels against an independent sun and moon, then prove the judge rejects six bad inputs.
sky-shots-check:
	@$(PYTHON) tools/sky_truth_check.py run
	@$(PYTHON) tools/sky_truth_check.py selftest

# Rebuild the two bundled place tables (needs the Natural Earth zip: make gen-places NE_ZIP=<path>).
gen-places:
	@$(PYTHON) tools/gen_places.py --naturalearth "$(NE_ZIP)" --out app/src/main/assets

# Rebuild the reference table (needs Skyfield and the DE421 file: make gen-astro-reference EPHEMERIS=<de421.bsp>).
gen-astro-reference:
	@$(PYTHON) tools/gen_astro_reference.py --ephemeris "$(EPHEMERIS)" --out app/src/test/resources/astro_reference.tsv

# ---- Chat and memory (spec 655, P3a) -------------------------------------------------------------------------------

# The seeded fuzz of the turn budget and the recall query: one FUZZ line each, with the case count and the shape hits.
fuzz-report:
	@rm -rf app/build/test-results/testDebugUnitTest
	@$(GRADLE) -q testDebugUnitTest --tests 'ai.talkingrock.gnomon.ChatFuzzTest' > /dev/null
	@sed -n 's/.*\(FUZZ name=[A-Za-z]* cases=[0-9]* shape_hits=[0-9]* violations=[0-9]*\)$$/\1/p' app/build/test-results/testDebugUnitTest/TEST-ai.talkingrock.gnomon.ChatFuzzTest.xml | sort -u

# Seven deliberate chat and memory breakages in a scratch copy; the chat unit tests must fail for every one.
mutants-chat:
	@$(PYTHON) tools/chat_mutants.py

# The release APK's reach: no network symbol in the native library, no Google package in the dex.
purity-facts: build-release
	@$(PYTHON) tools/purity_facts.py $(RELEASE_APK)

# The release bundle: the install-time model pack, the size limits, arm64 only, no Play libraries. A small stand-in model
# is used when the real file is absent (and removed again).
aab-facts:
	@$(PYTHON) tools/aab_facts.py stage
	@$(MAKE) --no-print-directory build-bundle > /dev/null 2>&1 || { $(PYTHON) tools/aab_facts.py unstage; echo "AAB_BUILD_FAILED"; exit 1; }
	@$(PYTHON) tools/aab_facts.py facts; rc=$$?; $(PYTHON) tools/aab_facts.py unstage; exit $$rc

# Put the pinned chat model in the asset pack folder (git-ignored). make fetch-model FROM=<file> checks and copies a local file.
fetch-model:
	@$(PYTHON) tools/fetch_model.py $(if $(FROM),--from "$(FROM)")

# The battery cases are written by a script so they are the same every time.
battery-cases:
	@$(PYTHON) tools/battery_cases.py

# Assemble every case with the real Kotlin assembler, counting tokens through the model's own tokenizer.
battery-prompts:
	@$(PYTHON) tools/battery.py prompts

# Send the dumped prompts through llama.cpp and grade. Thresholds come from the caller.
CASES_MIN ?= 60
RECALL_MIN ?= 0.90
RECALL_N_MIN ?= 20
OVERFLOW_MIN ?= 0.80
OVERFLOW_N_MIN ?= 6
REFUSE_MIN ?= 0.90
REFUSE_N_MIN ?= 16
TOOLS_MIN ?= 1.0
TOOLS_N_MIN ?= 10
FORGET_MIN ?= 1.0
FORGET_N_MIN ?= 10
BUDGET_MIN ?= 1.0
battery-run:
	@$(PYTHON) tools/battery.py run --cases-min $(CASES_MIN) --recall-min $(RECALL_MIN) --recall-n-min $(RECALL_N_MIN) \
	  --overflow-min $(OVERFLOW_MIN) --overflow-n-min $(OVERFLOW_N_MIN) --refuse-min $(REFUSE_MIN) --refuse-n-min $(REFUSE_N_MIN) \
	  --tools-min $(TOOLS_MIN) --tools-n-min $(TOOLS_N_MIN) --forget-min $(FORGET_MIN) --forget-n-min $(FORGET_N_MIN) --budget-min $(BUDGET_MIN)

# The grader must reject six bad transcripts and accept one faithful one.
battery-selftest:
	@$(PYTHON) tools/battery.py selftest

# The encrypted memory on a real SQLCipher file, on the emulator (instrumented tests).
e2e-store: build-debug
	@$(PYTHON) e2e/run_chat_e2e.py store

# The chat on the real app path on the emulator: cold start recall, a posted canary that must stay out, forget.
e2e-chat: build-debug
	@$(PYTHON) e2e/run_chat_e2e.py run

# Judge the screenshots of the last e2e-chat run in pixels, then prove the judge rejects four bad inputs.
shots-check-chat:
	@$(PYTHON) tools/chat_shots.py run
	@$(PYTHON) tools/chat_shots.py selftest

# First-token time and decode speed at the full budget on the phone named by ANDROID_SERIAL. An emulator is refused.
bench-phone:
	@$(PYTHON) e2e/run_chat_e2e.py bench

# ---- Diagnostics (spec 657) ----------------------------------------------------------------------------------------

.PHONY: fuzz-diag diag-mutants e2e-diag e2e-diag-selftest

# The planted-content fuzz for the trace redactor. Gradle's clean task clears the old results so the run cannot be skipped
# as up to date; the two lines the tests print (the redactor and the naive control) are read back from the results.
fuzz-diag:
	@$(GRADLE) -q cleanTestDebugUnitTest testDebugUnitTest --tests 'ai.talkingrock.gnomon.DiagRedactFuzzTest' > /dev/null
	@sed -n 's/.*\(FUZZ_\(REDACT\|CONTROL\) [a-z_]*=.*\)$$/\1/p' app/build/test-results/testDebugUnitTest/TEST-ai.talkingrock.gnomon.DiagRedactFuzzTest.xml | sort -u

# Six deliberate breakages of the diagnostics code in scratch copies; the Diag unit tests must fail for every one.
diag-mutants:
	@$(PYTHON) tools/diag_mutants.py

# Emulator end to end for diagnostics: a forced crash carrying a notification canary and a memory canary, then the health
# screen, the report, the share sheet and the files on the phone.
e2e-diag: build-debug
	@$(PYTHON) e2e/run_diag.py run

e2e-diag-selftest:
	@$(PYTHON) e2e/run_diag.py selftest

# ---- Zero trust (spec 675) -----------------------------------------------------------------------------------------
# Every git call in these recipes and in tools/zt_*.py carries a pathspec drawn from the claimed paths (DOD-24).

.PHONY: zt-device-guard zt-start-gate zt-artifacts zt-scope zt-deps zt-claims-check
zt-device-guard:
	@$(PYTHON) tools/zt_guard.py check

# BASE is the Gnomon commit this work started from (the build lane's base_commit overrides it).
BASE ?= 8b0c4bb

zt-start-gate:
	@$(PYTHON) tools/zt_scope.py gate $(BASE)

zt-artifacts:
	@$(PYTHON) tools/zt_scope.py artifacts

zt-scope:
	@$(PYTHON) tools/zt_scope.py scope $(BASE)

zt-deps:
	@$(PYTHON) tools/zt_scope.py deps $(BASE)

zt-claims-check:
	@$(PYTHON) tools/zt_scope.py claims

.PHONY: zt-inject-corpus zt-static
zt-inject-corpus:
	@$(PYTHON) tools/zt_inject_gen.py check

zt-static:
	@$(PYTHON) tools/zt_static.py run

# The release manifest read two ways (merged XML and aapt2 of the built APK); twelve mutants must all be rejected.
.PHONY: zt-manifest zt-backup-rules zt-lint
zt-manifest: build-release
	@$(PYTHON) tools/zt_manifest.py run

zt-backup-rules:
	@$(PYTHON) tools/zt_backup.py run

# lintDebug with thirteen ids at severity error (app/build.gradle.kts), then a parse of its report and of a committed fixture.
zt-lint:
	@$(GRADLE) -q lintDebug > /dev/null
	@$(PYTHON) tools/zt_lint.py run

# Named zero-trust unit tests exist and pass, and the suite is at least BASE's count plus the names (computed, not typed).
.PHONY: zt-neighbours zt-neighbours-selftest
# The earlier checks, computed from this Makefile, run one at a time with the debug-only guard switch off for the judges.
zt-neighbours:
	@$(PYTHON) tools/zt_neighbours.py run

zt-neighbours-selftest:
	@$(PYTHON) tools/zt_neighbours.py selftest && echo ZT_NEIGHBOURS_SELECTOR ok

.PHONY: zt-doc-check zt-leak zt-secrets
zt-doc-check:
	@$(PYTHON) tools/zt_doc.py run

# The private-name pattern is a command-line variable (make passes it on as an environment variable) and is never stored here.
zt-leak:
	@$(PYTHON) tools/zt_leak.py run

zt-secrets:
	@$(PYTHON) tools/zt_secrets.py run

# Emulator rows (emulator-5580 only, through tools/zt_guard.py). Each builds what it installs.
.PHONY: zt-adversary zt-e2e zt-forensic zt-release-forensic zt-run-selftest
zt-adversary: build-debug
	@$(GRADLE) -q :zt-adversary:assembleDebug :zt-canary:assembleDebug
	@$(PYTHON) e2e/run_zt.py adversary

zt-e2e: build-debug
	@$(GRADLE) -q :zt-adversary:assembleDebug :zt-canary:assembleDebug
	@$(PYTHON) e2e/run_zt.py e2e

zt-forensic: build-debug
	@$(PYTHON) e2e/run_zt.py forensic

zt-release-forensic: build-release
	@$(PYTHON) e2e/run_zt.py release-forensic

zt-run-selftest:
	@$(PYTHON) e2e/run_zt.py selftest

.PHONY: zt-unit zt-inject zt-mutants zt-build
# Debug, release, bundle and the two test-module APKs; the release artifacts must hold no test-module or debug-switch class.
zt-build:
	@$(PYTHON) tools/zt_build.py run

# Fifteen deliberate breakages in scratch copies; a unit test, the static rules or the manifest assertions must catch each.
zt-mutants:
	@$(PYTHON) tools/zt_mutants.py run

zt-unit: test-run
	@$(PYTHON) tools/zt_unit.py run $(BASE)

# The three injection test classes over every fixture, then the numbers read back and checked.
zt-inject:
	@$(GRADLE) -q cleanTestDebugUnitTest testDebugUnitTest --tests 'ai.talkingrock.gnomon.QuarantineTest' --tests 'ai.talkingrock.gnomon.InjectionFixtureTest' --tests 'ai.talkingrock.gnomon.ToolGateTest' > /dev/null
	@$(PYTHON) tools/zt_inject.py run

# ---- The Play kernel (spec S31 / K1) -------------------------------------------------------------------------------

# What K1 may change in the MERGED release manifest, and nothing else: zero uses-permission, exactly the components that were
# exported before, and one ACTION_SEND text/plain filter with CATEGORY_DEFAULT on MainActivity. Thirteen mutants must be rejected.
play-manifest-check: build-release
	@$(PYTHON) tools/play_manifest.py run

# Emulator end to end for THE PLAY: open it, deliver a share, see it in the staging banner, Keep it, export it through the
# system file dialog, forget it. Screenshots for review go to e2e/out/play/.
e2e-play: build-debug
	@$(PYTHON) e2e/run_play.py run
