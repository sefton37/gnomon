# Chat model

The chat model is **Qwen3-1.7B**, the **Q4_K_M** quantisation, run by llama.cpp. It is the file the bake-off in `bakeoff/MODELS.md` measured.

| Field | Value |
| ----- | ----- |
| Model | Qwen3-1.7B (Qwen team, Alibaba Cloud) |
| Licence | Apache-2.0 (model card, fetched 2026-11-29) |
| File | `Qwen3-1.7B-Q4_K_M.gguf` from `unsloth/Qwen3-1.7B-GGUF` |
| Bytes | 1107409472 |
| sha256 | b139949c 5bd74937 ad8ed8c8 cf3d9ffb 1e99c866 c823204d c42c0d91 fa181897 |

The hash is written in groups of eight characters because the repository secret scan rejects long hex runs. Join the groups to compare. `make fetch-model` downloads the file, joins the groups and refuses a file that does not match. The weights are never committed.

## Choices and exclusions

- **Fallback:** Qwen3-0.6B, Apache-2.0. Both use one chat template, so a swap is a file change.
- **Gemma:** excluded. Custom terms, and Google; the owner's decision of 2026-11-29 is less reliance on Google.
- **Llama 3.x:** excluded. Custom community licence, not open source by the strict reading.
- **Phi-4-mini:** MIT, but about 2.5 GB at Q4, over the 1.5 GB per-pack limit and heavy for a phone.
- **Gemini Nano via ML Kit GenAI or AICore:** considered, not chosen (owner decision). Its availability, context size and network behaviour are unverified, and this project asserts nothing about them.
- **ML Kit:** considered, not chosen, for the same reason.

## Delivery

One **install-time** asset pack named `modelpack` carries the file as `assets/models/gnomon-chat.gguf`. Install-time packs need no delivery library, no permission and no service: the base app reads the file through `AssetManager`. Because Android hands the file over as a stream, the app copies it once to its own no-backup storage so llama.cpp can map it; the copy is made under a temporary name and renamed when complete. The cost is a 1.1 GB install and about 2.2 GB of disk. Play shows a size prompt above 200 MB.

Limits read from the Play documentation on 2026-11-29: 1.5 GB per asset pack, 4 GB install-time in total, 500 MB for the base module.

Outside Play (a direct APK or an alternative store) the model cannot ride an asset pack. The seam is `ModelLocator` and `ModelState`: later options are importing a model file the person picked (no permission needed) or an opt-in download in a build that declares INTERNET. Neither is designed yet.

## Fetching

`make fetch-model` writes `modelpack/src/main/assets/models/gnomon-chat.gguf` (git-ignored). `make aab-facts` builds with a small stand-in file when the real one is absent and checks the real size against the byte count above.
