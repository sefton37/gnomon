/**
 * JNI bridge between llm/LlamaCpp.kt and the llama.cpp C API.
 *
 * Adapted from the bridge in Lithium (Talking Rock, MIT licence): model load and free, tokenising, batch decoding and
 * the CMake shape are reused. New here: a sampler chain instead of greedy decoding, streaming with cancel, a token
 * counter for the turn budget, reuse of the cached prompt prefix between turns, and no logging at all.
 *
 * Text crosses the boundary as UTF-8 byte arrays, never as modified-UTF-8 strings, and a streamed piece is only ever a
 * run of complete characters.
 */

#include <jni.h>
#include <cstring>
#include <string>
#include <vector>

#include "llama.h"

namespace {

/** The loaded model, its context and the tokens whose key-value cache is still in the context. */
struct Chat {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    int n_ctx = 0;
    std::vector<llama_token> cached;
};

jbyteArray to_bytes(JNIEnv *env, const std::string &s) {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(s.size()));
    if (out && !s.empty()) {
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    }
    return out;
}

std::string from_jstring(JNIEnv *env, jstring js) {
    const char *c = env->GetStringUTFChars(js, nullptr);
    if (!c) return std::string();
    std::string s(c);
    env->ReleaseStringUTFChars(js, c);
    return s;
}

/** Length of the longest prefix of [s] that ends on a character boundary. */
size_t complete_prefix(const std::string &s) {
    size_t n = s.size();
    size_t back = 0;
    while (back < 4 && back < n) {
        unsigned char c = static_cast<unsigned char>(s[n - 1 - back]);
        if ((c & 0xC0) == 0x80) { back++; continue; }
        size_t need = (c >= 0xF0) ? 4 : (c >= 0xE0) ? 3 : (c >= 0xC0) ? 2 : 1;
        return (need > back + 1) ? n - 1 - back : n;
    }
    return n;
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool add_special) {
    int n = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, add_special, true);
    if (n <= 0) return {};
    std::vector<llama_token> out(static_cast<size_t>(n));
    int got = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), out.data(), n, add_special, true);
    if (got < 0) return {};
    out.resize(static_cast<size_t>(got));
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_ai_talkingrock_gnomon_llm_LlamaCpp_nativeLoadModel(JNIEnv *env, jobject, jstring modelPath, jint contextSize, jint threads) {
    std::string path = from_jstring(env, modelPath);
    if (path.empty()) return 0;
    llama_backend_init();
    llama_model_params mp = llama_model_default_params();
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return 0;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(contextSize);
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }
    auto *chat = new Chat();
    chat->model = model;
    chat->ctx = ctx;
    chat->n_ctx = contextSize;
    return reinterpret_cast<jlong>(chat);
}

JNIEXPORT jint JNICALL
Java_ai_talkingrock_gnomon_llm_LlamaCpp_nativeTokenCount(JNIEnv *env, jobject, jlong handle, jstring text) {
    auto *chat = reinterpret_cast<Chat *>(handle);
    if (!chat || !chat->model) return -1;
    std::string s = from_jstring(env, text);
    return static_cast<jint>(tokenize(llama_model_get_vocab(chat->model), s, false).size());
}

/**
 * Runs [prompt] and streams the answer to [sink] (LlamaCpp.TokenSink.onPiece), stopping when the sink returns false.
 * Returns the whole answer as UTF-8 bytes, or null when the prompt does not fit or cannot be decoded.
 */
JNIEXPORT jbyteArray JNICALL
Java_ai_talkingrock_gnomon_llm_LlamaCpp_nativeGenerate(JNIEnv *env, jobject, jlong handle, jstring prompt, jint maxTokens, jobject sink) {
    auto *chat = reinterpret_cast<Chat *>(handle);
    if (!chat || !chat->ctx) return nullptr;
    const llama_vocab *vocab = llama_model_get_vocab(chat->model);
    std::vector<llama_token> tokens = tokenize(vocab, from_jstring(env, prompt), false);
    int n = static_cast<int>(tokens.size());
    if (n == 0 || n >= chat->n_ctx) return nullptr;
    int budget = maxTokens;
    if (n + budget > chat->n_ctx) budget = chat->n_ctx - n;
    if (budget <= 0) return nullptr;

    // Keep the cached prefix that this prompt shares with the last one; decode only what is new.
    llama_memory_t mem = llama_get_memory(chat->ctx);
    size_t common = 0;
    while (common < chat->cached.size() && common < tokens.size() && chat->cached[common] == tokens[common]) common++;
    if (common >= tokens.size()) common = tokens.size() - 1;
    if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1)) {
        llama_memory_clear(mem, true);
        common = 0;
    }
    chat->cached.assign(tokens.begin(), tokens.end());

    const int chunk = 512;
    llama_batch batch = llama_batch_init(chunk, 0, 1);
    auto fill = [&](const llama_token *t, int count, int pos0, bool last_logits) {
        batch.n_tokens = count;
        for (int i = 0; i < count; i++) {
            batch.token[i] = t[i];
            batch.pos[i] = pos0 + i;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = (last_logits && i == count - 1) ? 1 : 0;
        }
    };
    for (int at = static_cast<int>(common); at < n; at += chunk) {
        int count = (n - at < chunk) ? (n - at) : chunk;
        fill(tokens.data() + at, count, at, at + count == n);
        if (llama_decode(chat->ctx, batch) != 0) {
            llama_batch_free(batch);
            chat->cached.clear();
            return nullptr;
        }
    }

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    jclass sinkClass = env->GetObjectClass(sink);
    jmethodID onPiece = env->GetMethodID(sinkClass, "onPiece", "([B)Z");

    std::string result;
    std::string pending;
    int pos = n;
    bool go = true;
    for (int i = 0; i < budget && go; i++) {
        llama_token id = llama_sampler_sample(smpl, chat->ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;
        char buf[256];
        int len = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, false);
        if (len > 0) pending.append(buf, static_cast<size_t>(len));
        size_t ok = complete_prefix(pending);
        if (ok > 0) {
            std::string piece = pending.substr(0, ok);
            pending.erase(0, ok);
            result += piece;
            jbyteArray arr = to_bytes(env, piece);
            if (onPiece && arr) go = env->CallBooleanMethod(sink, onPiece, arr) == JNI_TRUE;
            env->DeleteLocalRef(arr);
            if (env->ExceptionCheck()) { env->ExceptionClear(); go = false; }
        }
        fill(&id, 1, pos, true);
        pos++;
        if (llama_decode(chat->ctx, batch) != 0) break;
    }
    llama_sampler_free(smpl);
    llama_batch_free(batch);
    return to_bytes(env, result);
}

JNIEXPORT void JNICALL
Java_ai_talkingrock_gnomon_llm_LlamaCpp_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto *chat = reinterpret_cast<Chat *>(handle);
    if (!chat) return;
    if (chat->ctx) llama_free(chat->ctx);
    if (chat->model) llama_model_free(chat->model);
    delete chat;
}

}  // extern "C"
