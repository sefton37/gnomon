"""Prove the real-device guard of e2e/run_e2e.py without any device (spec 682).

    e2e_guard_check.py     prints E2E_GUARD_SELFTEST refused=<n> of 6 accepted=<n> of 2
                           then E2E_GUARD_MUTANT caught=<n> of 2

The shipped guard (run_e2e.check_target) is fed six groups of requests it must refuse and two it must accept, with a
fake model reader, so no adb call is made. Then two weakened guards (one accepts anything, one skips the model check) are
put through the same cases and the cases must notice both. The serials here are made-up words, never a real device.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "e2e"))
import run_e2e  # noqa: E402

SERIAL_KEY = run_e2e.DEVICE_SERIAL_ENV
ALLOW_KEY = run_e2e.DEVICE_ALLOW_ENV
MODEL_KEY = run_e2e.DEVICE_MODEL_ENV
GOOD_MODEL = run_e2e.DEFAULT_DEVICE_MODEL
EMULATOR = "emulator-0000"

# Each refusal group: a list of (environment, what the fake device reports as its model). All of them must be refused,
# and the device must not be asked anything while the allow-list is what refuses.
REFUSALS = [
    ("an unlisted serial", [({SERIAL_KEY: "devtwo", ALLOW_KEY: "devone"}, GOOD_MODEL)], True),
    ("a missing or empty allow-list", [({SERIAL_KEY: "devone"}, GOOD_MODEL), ({SERIAL_KEY: "devone", ALLOW_KEY: ""}, GOOD_MODEL),
                                       ({SERIAL_KEY: "devone", ALLOW_KEY: " , "}, GOOD_MODEL)], True),
    ("a wildcard", [({SERIAL_KEY: "devone", ALLOW_KEY: "*"}, GOOD_MODEL), ({SERIAL_KEY: "devone", ALLOW_KEY: "devone,*"}, GOOD_MODEL),
                    ({SERIAL_KEY: "devone", ALLOW_KEY: "dev*"}, GOOD_MODEL)], True),
    ("a target that differs from the listed one", [({SERIAL_KEY: "devone2", ALLOW_KEY: "devone"}, GOOD_MODEL),
                                                   ({SERIAL_KEY: "devon", ALLOW_KEY: "devone"}, GOOD_MODEL),
                                                   ({SERIAL_KEY: "DEVONE", ALLOW_KEY: "devone"}, GOOD_MODEL)], True),
    ("an empty serial", [({SERIAL_KEY: "", ALLOW_KEY: "devone"}, GOOD_MODEL), ({SERIAL_KEY: "  ", ALLOW_KEY: ""}, GOOD_MODEL)], True),
    ("a listed serial whose model does not match", [({SERIAL_KEY: "devone", ALLOW_KEY: "devone"}, "Some Other Phone"),
                                                    ({SERIAL_KEY: "devone", ALLOW_KEY: "devone", MODEL_KEY: "Custom"}, GOOD_MODEL)], False),
]
ACCEPTS = [
    ("a listed serial with the expected model", {SERIAL_KEY: "devone", ALLOW_KEY: "devtwo, devone"}, GOOD_MODEL, ("devone", True)),
    ("no device named: the emulator", {}, GOOD_MODEL, (EMULATOR, False)),
]


def run_cases(guard):
    """(refused groups, accepted cases) that behave as required for [guard]."""
    refused = accepted = 0
    for _name, group, device_untouched in REFUSALS:
        ok = True
        for env, model in group:
            asked = []

            def reader(serial, model=model):
                asked.append(serial)
                return model
            try:
                guard(env, reader, EMULATOR)
                ok = False
            except run_e2e.GuardRefusal:
                if device_untouched and asked:
                    ok = False
        refused += ok
    for _name, env, model, want in ACCEPTS:
        try:
            ok = guard(env, lambda serial, model=model: model, EMULATOR) == want
        except run_e2e.GuardRefusal:
            ok = False
        accepted += ok
    return refused, accepted


def accept_anything(env, read_model, emulator_serial):
    return env.get(SERIAL_KEY, emulator_serial), SERIAL_KEY in env


def skip_model_check(env, read_model, emulator_serial):
    return run_e2e.check_target(env, lambda serial: GOOD_MODEL, emulator_serial)


def main():
    refused, accepted = run_cases(run_e2e.check_target)
    print("E2E_GUARD_SELFTEST refused=%d of %d accepted=%d of %d" % (refused, len(REFUSALS), accepted, len(ACCEPTS)))
    caught = sum(1 for mutant in (accept_anything, skip_model_check) if run_cases(mutant) != (len(REFUSALS), len(ACCEPTS)))
    print("E2E_GUARD_MUTANT caught=%d of 2" % caught)
    return 0 if (refused, accepted, caught) == (len(REFUSALS), len(ACCEPTS), 2) else 1


if __name__ == "__main__":
    sys.exit(main())
