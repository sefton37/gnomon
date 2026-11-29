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
        mutants e2e e2e-selftest shots-check install-phone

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
