# Phone benchmark protocol

Device: the owner's Pixel 8 Pro (12 GB tier), over wireless adb. The other RAM tiers (6 GB and 4 GB) are computed from file size plus KV
cache and labelled as computed, not measured.

## Runtime

llama.cpp at the same commit spec 655 pins (`33ca0dcb9`), cross-built for arm64-v8a with the Android NDK (no OpenMP, no network code, native
CPU tuning off, `-march=armv8.6-a+dotprod+i8mm`). The `llama-completion` binary is pushed to a scratch directory on the phone, one model file
at a time, and deleted afterwards.

## Measurements (four finalists)

1. Prompt: an assembled prompt that fills the full prompt budget of the reference assembler (3,072 tokens of context minus the 400 answer
   reserve and 222 slack, so about 2,450 prompt tokens in the model's own tokenizer).
2. Time to first token and decode tokens per second: three repeats; the worst repeat is reported against the limits (12 s and 3 tok/s,
   the defaults carried over from 655).
3. Peak RAM: the `VmHWM` high-water mark of the process, polled while it runs; limit 3.0 GB on the 12 GB tier.
4. Battery: the charge-counter delta over a 10-minute chat loop (repeated completions with the same prompt) against a 10-minute idle
   control, screen on at fixed brightness, unplugged, starting at 80 percent or more. Limit 8 percent over the 10 minutes (INFERRED default).

## What the owner must do

Keep the phone awake, idle (nothing else running in the foreground) and unplugged for about 1.5 to 2 hours with wireless debugging on, charged
to at least 80 percent before the battery runs. Plugging the phone in mid-run, or using it, invalidates the numbers: a trial run made while another
app was playing video measured prompt processing several times slower and was discarded. The wireless debugging port changes whenever the service
restarts; the harness finds it on the tailnet address, or the owner reads it from the Wireless debugging screen. Pushing a model file over the
tailnet runs at about 4 MB/s, so a 2.5 GB model takes about 11 minutes; the home network address is faster when the phone is on it.

## Output

`runs/phone.json` (git-ignored) holds per-model repeats, medians and the pass flags; the scorecards cite it. Gate G7 is false for any model that
misses a limit and pending until measured.
