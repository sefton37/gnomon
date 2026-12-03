"""Read the JUnit XML that `make test-run` just produced.

count            prints TESTS_PASSED=<n> (0 when any test failed or errored)
names A B C ...  prints REQUIRED_TESTS wanted=<n> present=<n> passed=<n>
--guard FIRST    reads the guard module's results (guard/build/test-results/test) instead of the app's

Pattern from an earlier project by the same author (MIT).
"""
import glob
import sys
import xml.etree.ElementTree as ET

RESULTS = "app/build/test-results/testDebugUnitTest/*.xml"
GUARD_RESULTS = "guard/build/test-results/test/*.xml"


def load(results=RESULTS):
    """(name, qualified name, passed) for every test case in the results."""
    cases = []
    for path in sorted(glob.glob(results)):
        for tc in ET.parse(path).getroot().iter("testcase"):
            bad = tc.find("failure") is not None or tc.find("error") is not None or tc.find("skipped") is not None
            short = (tc.get("classname") or "").rsplit(".", 1)[-1] + "." + tc.get("name")
            cases.append((tc.get("name"), short, not bad))
    return cases


def main(argv):
    results = RESULTS
    if argv and argv[0] == "--guard":
        results, argv = GUARD_RESULTS, argv[1:]
    cases = load(results)
    if not cases:
        print("TESTS_PASSED=0 no results found")
        return 1
    if argv[0] == "count":
        failed = [q for _, q, ok in cases if not ok]
        for q in failed:
            print("FAILED", q, file=sys.stderr)
        print("TESTS_PASSED=%d" % (0 if failed else len(cases)))
        return 1 if failed else 0
    if argv[0] == "names":
        by_name = {}
        for n, q, ok in cases:
            by_name[n] = ok
            by_name[q] = ok
        wanted = argv[1:]
        present = [w for w in wanted if w in by_name]
        passed = [w for w in present if by_name[w]]
        for w in wanted:
            if w not in by_name:
                print("MISSING", w, file=sys.stderr)
            elif not by_name[w]:
                print("FAILED", w, file=sys.stderr)
        print("REQUIRED_TESTS wanted=%d present=%d passed=%d" % (len(wanted), len(present), len(passed)))
        return 0 if len(wanted) == len(present) == len(passed) else 1
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
