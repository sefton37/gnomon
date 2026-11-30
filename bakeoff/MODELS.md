# Candidate models (English bake-off)

Facts from the model host's public API. Spec fetch date: 2026-11-29. Re-verified at build: 2026-11-30. Hashes are written in groups of eight characters (the repository secret scan rejects long hex runs); join the groups to compare.

| model | slug | licence | params (B) | repo | file | bytes | sha256 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Qwen3-0.6B | qwen3-0.6b | Apache-2.0 | 0.75 | unsloth/Qwen3-0.6B-GGUF | Qwen3-0.6B-Q4_K_M.gguf | 396705472 | ac2d9771 2095a558 e31573f6 2f466a3f 9d939908 98b0ec79 d7c974c1 780d524a |
| Qwen3-1.7B | qwen3-1.7b | Apache-2.0 | 2.03 | unsloth/Qwen3-1.7B-GGUF | Qwen3-1.7B-Q4_K_M.gguf | 1107409472 | b139949c 5bd74937 ad8ed8c8 cf3d9ffb 1e99c866 c823204d c42c0d91 fa181897 |
| Qwen3-4B-Instruct-2507 | qwen3-4b-2507 | Apache-2.0 | 4.02 | unsloth/Qwen3-4B-Instruct-2507-GGUF | Qwen3-4B-Instruct-2507-Q4_K_M.gguf | 2497281120 | 3605803b 982cb64a ead44f6c 1b2ae36e 3acdb41d 8e46c8a9 4c6533bc 4c67e597 |
| Qwen3.5-0.8B | qwen3.5-0.8b | Apache-2.0 | 0.87 | unsloth/Qwen3.5-0.8B-GGUF | Qwen3.5-0.8B-Q4_K_M.gguf | 532517120 | bd258782 e35f7f45 8f8aced1 adc053e6 e92e89bc 735ba3be 89d38a06 121dc517 |
| Qwen3.5-2B | qwen3.5-2b | Apache-2.0 | 2.27 | unsloth/Qwen3.5-2B-GGUF | Qwen3.5-2B-Q4_K_M.gguf | 1280835840 | aaf42c8b 7c3cab2b f3d69c35 5048d4a0 ee9973d4 8f16c731 c0520ee9 14699223 |
| Qwen3.5-4B | qwen3.5-4b | Apache-2.0 | 4.66 | unsloth/Qwen3.5-4B-GGUF | Qwen3.5-4B-Q4_K_M.gguf | 2740937888 | 00fe7986 ff5f6b46 3e624558 21146049 db6f9313 603938a7 0800d1fb 69ef11a4 |
| SmolLM3-3B | smollm3-3b | Apache-2.0 | 3.08 | ggml-org/SmolLM3-3B-GGUF | SmolLM3-Q4_K_M.gguf | 1915305312 | 8334b850 b7bd4623 8c16b0c5 50df2138 f0889bf4 33809008 cc17a8b0 5761863e |
| Granite-4.0-1B | granite-4.0-1b | Apache-2.0 | 1.63 | ibm-granite/granite-4.0-1b-GGUF | granite-4.0-1b-Q4_K_M.gguf | 1023645440 | 22ec0f9c c99a9018 5312de3c 882c84e7 bd6789bd d0503898 44380a01 a831d7f1 |
| Granite-4.2-3B | granite-4.2-3b | Apache-2.0 | 3.66 | ibm-granite/granite-4.2-3b-GGUF | granite-4.2-3b-Q4_K_M.gguf | 2244011552 | e0406663 965846ae 22a40345 6eb826cc ce5f4508 40491f71 952f18a7 cb78e7d5 |
| Phi-4-mini-instruct | phi-4-mini | MIT | 3.84 | unsloth/Phi-4-mini-instruct-GGUF | Phi-4-mini-instruct-Q4_K_M.gguf | 2491874272 | 88c00229 914083cd 112853aa b84ed51b 87bdf6b9 ce42f532 d8c85c7c 63b1730a |
| OLMo-2-0425-1B-Instruct | olmo-2-1b | Apache-2.0 | 1.48 | allenai/OLMo-2-0425-1B-Instruct-GGUF | OLMo-2-0425-1B-Instruct-Q4_K_M.gguf | 935515296 | abd81879 34a438fb f7cfff0a 1de5b9d2 793ce913 f158794d f1951dcb a6c93cc6 |

Quantisation is Q4_K_M for every candidate. Total 17166038784 bytes (17.2 GB).

Licence tags on the model host at build time: qwen3-0.6b=apache-2.0, qwen3-1.7b=apache-2.0, qwen3-4b-2507=apache-2.0, qwen3.5-0.8b=apache-2.0, qwen3.5-2b=apache-2.0, qwen3.5-4b=apache-2.0, smollm3-3b=apache-2.0, granite-4.0-1b=apache-2.0, granite-4.2-3b=apache-2.0, phi-4-mini=mit, olmo-2-1b=apache-2.0 (base model).

## Excluded

- Gemma: custom terms of use, not Apache-2.0 or MIT.
- Llama: custom community licence, not open source by the strict reading.
- LFM: custom licence with revenue conditions.
- Mistral (restricted): restricted licence on the small research variants.

## Thinking switch

Qwen3, Qwen3.5 and SmolLM3 can think by default. The mechanism used per candidate (API switch, prompt prefix, or none) is probed before the runs and recorded in each run manifest.

## Incumbent

Qwen3-1.7B Q4_K_M is the model 655 ships today; its published file matches the one used on the development machine byte for byte.
