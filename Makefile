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

.PHONY: build-debug build-release build-bundle test-run test-count test-names apk-facts manifest-permissions-raw \
        mutants e2e e2e-selftest shots-check install-phone era-mutants e2e-eras eras-shots-check eras-perf \
        i18n-check lint-i18n i18n-mutants e2e-i18n i18n-shots-check \
        rank-score rank-corpus-check elo-golden-check rank-mutants e2e-rank \
        pinned-mutants e2e-pinned e2e-pinned-a11y pinned-shots-check pinned-perf \
        e2e-grid e2e-grid-a11y e2e-grid-device e2e-guard-selftest \
        sky-mutants astro-fuzz e2e-sky sky-shots-check gen-places gen-astro-reference

build-debug:
	@$(GRADLE) assembleDebug

build-release:
	@$(GRADLE) assembleRelease

build-bundle:
	@$(GRADLE) bundleRelease

# Unit tests. The results directory is cleared first so Gradle cannot skip the run as up to date.
test-run:
	@rm -rf app/build/test-results/testDebugUnitTest
	@$(GRADLE) testDebugUnitTest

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
manifest-permissions-raw:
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
