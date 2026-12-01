# Drafted amendment to spec 655 (not applied)

Status: draft text, with run ids and numbers to be filled in phase P3. Spec 655 itself is not edited by spec 676 (DOD-29).

Amendment 655-N, from bake-off spec 676 runs <ids>. Memory path: the free-text recall path is replaced by the pointer architecture. Core profile (the 500-token slot, about
40 facts) and recalled memories (the 600-token slot) of the turn budget are filled by code from the typed fact store in skeleton <winner>; the model never receives free memory
text on the memory path, and the chat path receives none. The model runs as router, slot extractor and id selector under per-request grammars; answers are templates carrying the
record's own subject and date. Store: a bundled SQLite at 3.42 or later with FTS5 secure-delete; facts are owner-confirmed before they are answerable; latest wins in SQL. Forget:
tool plus regex matcher plus confirm sheet, one transaction, four checks, derived rows cascaded. Crisis: detector plus tool plus bundled card. Canary gate: system-prompt extraction
only. Rows touched: DOD-10 (pack size, with an optional verifier if A2 ships), DOD-17 (battery gate reads the 676 banks and gates, thinking off unless stage 1 shows otherwise),
DOD-19 (emulator e2e adds confirm sheet and card), DOD-23 (phone bench with the chosen model and quant). Model: <model> <quant>. Spec 675 handoff contracts apply unchanged: vault
key, ToolGate, Quarantine, SensitiveScreens. Disk and RAM effect: <numbers from the phone run>.
