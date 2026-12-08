# Third-party code and models

Everything Gnomon reuses, with its source and licence. The same notices reach the person inside the app (Licences screen, opened from What Gnomon knows).

| Part | Source | Licence | Used for |
| ---- | ------ | ------- | -------- |
| llama.cpp, pinned at tag b9906 | https://github.com/ggml-org/llama.cpp (git submodule at `app/src/main/cpp/vendor/llama.cpp`) | MIT | runs the chat model on the phone; only the `llama` and `ggml` libraries are built |
| JNI bridge (`gnomon_jni.cpp`) and CMake shape | Lithium, by Talking Rock (same author) | MIT | model load and free, tokenising, batch decode; adapted, with a sampler chain, streaming, a token counter and prompt-prefix reuse added and all logging removed |
| SQLCipher Community Edition 4.6.1 (`net.zetetic:sqlcipher-android`) | Zetetic LLC | BSD-style (BSD-3-Clause) | encrypts the chat memory file |
| Qwen3-1.7B, Q4_K_M quantisation | Qwen team, Alibaba Cloud; file from the `unsloth/Qwen3-1.7B-GGUF` repository | Apache-2.0 | the chat model (see MODELS.md) |
| bundletool | Google, Apache-2.0 | Apache-2.0 | a developer tool for installing an app bundle on a test device; never shipped and not required by any check |

SQLCipher's licence requires its copyright notice and licence grant to be reproduced where the person can read them: `LicencesScreen` shows them, and `make` fails the licences check if that file stops naming SQLCipher.

## Rules

- A reused file names its source and its licence in its header.
- No share-alike or non-commercial licence enters the repository.
- Model weights are never committed; `make fetch-model` downloads them on the developer machine and checks the hash.
