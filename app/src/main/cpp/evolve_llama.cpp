// Thin JNI bridge between Project Evolve and llama.cpp. CPU only, one model, stateless generations
// (a fresh context is created per reply, so no KV-cache bookkeeping is needed).
//
// Text and token decisions that do not need llama.cpp (UTF-8 splitting, hiding <think> blocks, BOS de-duplication,
// template helpers) live in evolve_text.h, which is compiled and tested on a plain host (see host_tests/).
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <exception>
#include <new>
#include <string>
#include <vector>
#include "llama.h"
#include "evolve_text.h"

#define TAG "EvolveLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr jint RC_OK = 0, RC_ERROR = 1, RC_TOO_LONG = 2, RC_CANCELLED = 3;

// Prompt processing and the cancellation checks that run between its chunks use this many tokens at a time.
constexpr int kMaxBatchTokens = 512;

std::string g_last_error;
bool g_backend_ready = false;

struct Handle {
    llama_model * model = nullptr;
    int n_ctx = 2048;
    int n_threads = 4;
};

struct GenGuard {
    llama_context * ctx = nullptr;
    llama_sampler * smpl = nullptr;
    ~GenGuard() {
        if (smpl) llama_sampler_free(smpl);
        if (ctx) llama_free(ctx);
    }
};

void set_error(const std::string & s) {
    g_last_error = s;
    LOGE("%s", s.c_str());
}

void log_cb(enum ggml_log_level level, const char * text, void *) {
    int prio = level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR
             : level == GGML_LOG_LEVEL_WARN  ? ANDROID_LOG_WARN
                                             : ANDROID_LOG_INFO;
    __android_log_print(prio, TAG, "%s", text);
}

std::string bytes_to_string(JNIEnv * env, jbyteArray arr) {
    jsize n = env->GetArrayLength(arr);
    std::string s((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

using Clock = std::chrono::steady_clock;
long long ms_since(Clock::time_point t) {
    return (long long) std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - t).count();
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_projectevolve_app_ai_LlamaNative_nativeLoad(JNIEnv * env, jobject, jstring jpath, jint n_ctx, jint n_threads) {
    try {
        if (!g_backend_ready) {
            llama_log_set(log_cb, nullptr);
            llama_backend_init();
            g_backend_ready = true;
        }
        const char * c = env->GetStringUTFChars(jpath, nullptr);
        if (!c) { set_error("Out of memory while reading the model path."); return 0; }
        std::string path(c);
        env->ReleaseStringUTFChars(jpath, c);

        llama_model_params mp = llama_model_default_params();
        mp.n_gpu_layers = 0;   // CPU only
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        llama_model * model = llama_model_load_from_file(path.c_str(), mp);
        if (!model) {
            set_error("llama.cpp could not load this file. It may be corrupted, use an unsupported architecture or quantization, or need more memory than is available.");
            return 0;
        }
        auto * h = new Handle();
        h->model = model;
        h->n_ctx = n_ctx;
        h->n_threads = n_threads;
        LOGI("model loaded (n_ctx=%d, threads=%d)", n_ctx, n_threads);
        return reinterpret_cast<jlong>(h);
    } catch (const std::bad_alloc &) {
        set_error("Out of memory while loading the model.");
    } catch (const std::exception & e) {
        set_error(std::string("Native error while loading: ") + e.what());
    } catch (...) {
        set_error("Unknown native error while loading the model.");
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_projectevolve_app_ai_LlamaNative_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto * h = reinterpret_cast<Handle *>(handle);
    if (!h) return;
    if (h->model) llama_model_free(h->model);
    delete h;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_projectevolve_app_ai_LlamaNative_nativeLastError(JNIEnv * env, jobject) {
    // Error text is ASCII, so modified UTF-8 is safe here.
    return env->NewStringUTF(g_last_error.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_projectevolve_app_ai_LlamaNative_nativeGenerate(
        JNIEnv * env, jobject, jlong handle, jobjectArray jroles, jobjectArray jcontents,
        jint max_tokens, jfloat temperature, jint top_k, jfloat top_p, jobject callback) {
    GenGuard g;
    try {
        auto * h = reinterpret_cast<Handle *>(handle);
        if (!h || !h->model) { set_error("No model is loaded."); return RC_ERROR; }

        // ---- build chat messages (contents arrive as UTF-8 bytes) ----
        const jsize n_msgs = env->GetArrayLength(jroles);
        std::vector<std::string> roles, contents;
        size_t total = 0;
        for (jsize i = 0; i < n_msgs; i++) {
            auto r = (jstring) env->GetObjectArrayElement(jroles, i);
            const char * rc = r ? env->GetStringUTFChars(r, nullptr) : nullptr;
            if (!rc) { set_error("Could not read a message role."); return RC_ERROR; }
            roles.emplace_back(rc);
            env->ReleaseStringUTFChars(r, rc);
            env->DeleteLocalRef(r);
            auto b = (jbyteArray) env->GetObjectArrayElement(jcontents, i);
            if (!b) { set_error("Could not read a message."); return RC_ERROR; }
            contents.push_back(bytes_to_string(env, b));
            env->DeleteLocalRef(b);
            total += contents.back().size();
        }
        std::vector<llama_chat_message> msgs((size_t) n_msgs);
        for (jsize i = 0; i < n_msgs; i++) msgs[i] = { roles[i].c_str(), contents[i].c_str() };

        // ---- apply the model's own chat template (fallback: ChatML, and the log says so) ----
        std::vector<char> buf(total * 2 + 4096);
        auto apply = [&](const char * tmpl) -> int32_t {
            int32_t len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
            if (len > (int32_t) buf.size()) {
                buf.resize((size_t) len);
                len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
            }
            return len;
        };
        const char * model_tmpl = llama_model_chat_template(h->model, nullptr);
        const char * template_source = "model template";
        int32_t len = apply(model_tmpl ? model_tmpl : "chatml");
        if (!model_tmpl) {
            template_source = "no template in the model, ChatML fallback";
            LOGW("this model file has no chat template; using ChatML");
        } else if (len < 0) {
            template_source = "model template not recognised by llama.cpp, ChatML fallback";
            LOGW("the model's chat template is not one llama.cpp can apply; using ChatML. Answer quality may suffer.");
            len = apply("chatml");
        }
        if (len < 0) { set_error("Could not format the conversation with this model's chat template."); return RC_ERROR; }
        std::string prompt(buf.data(), (size_t) len);

        // Templates that can switch reasoning off (an enable_thinking flag) are asked to: the empty reasoning block that
        // such a template writes for "off" is added to the end of the prompt. Taken from the template text, never assumed.
        bool empty_think = false;
        if (model_tmpl && len >= 0 && std::string(template_source) == "model template") {
            const std::string block = evolve::empty_think_block_from_template(model_tmpl);
            if (!block.empty() && !evolve::prompt_ends_in_open_think(prompt)) {
                prompt += block;
                empty_think = true;
            }
        }
        // If the prompt itself ends inside an open <think> block, the first tokens of the reply are reasoning.
        const bool prompt_opened_think = evolve::prompt_ends_in_open_think(prompt);

        // ---- tokenize (special tokens in the template text are parsed) ----
        const llama_vocab * vocab = llama_model_get_vocab(h->model);
        auto tokenize = [&](bool add_special, std::vector<llama_token> & out) -> bool {
            int n = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, add_special, true);
            if (n <= 0) return false;
            out.resize((size_t) n);
            return llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), out.data(), (int32_t) out.size(), add_special, true) >= 0;
        };
        std::vector<llama_token> with_special, without_special;
        if (!tokenize(true, with_special) || !tokenize(false, without_special)) {
            set_error("Tokenization failed.");
            return RC_ERROR;
        }
        // Many templates already write BOS into the text; the vocabulary then adds a second one in front. Use the
        // text-only tokens in that case so BOS appears exactly once.
        const bool bos_deduped = evolve::prompt_already_starts_with_added_token(without_special, with_special);
        std::vector<llama_token> & toks = bos_deduped ? without_special : with_special;
        const int n_prompt = (int) toks.size();
        if (n_prompt + max_tokens > h->n_ctx) return RC_TOO_LONG;

        // ---- fresh context for this reply ----
        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = (uint32_t) h->n_ctx;
        cp.n_batch = (uint32_t) std::min(kMaxBatchTokens, h->n_ctx);
        cp.n_ubatch = (uint32_t) std::min(kMaxBatchTokens, h->n_ctx);
        cp.n_threads = h->n_threads;
        cp.n_threads_batch = h->n_threads;
        g.ctx = llama_init_from_model(h->model, cp);
        if (!g.ctx) { set_error("Could not create an inference context (probably not enough memory)."); return RC_ERROR; }

        // ---- sampler ----
        g.smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
        if (temperature <= 0.01f) {
            llama_sampler_chain_add(g.smpl, llama_sampler_init_greedy());
        } else {
            llama_sampler_chain_add(g.smpl, llama_sampler_init_top_k(top_k));
            llama_sampler_chain_add(g.smpl, llama_sampler_init_top_p(top_p, 1));
            llama_sampler_chain_add(g.smpl, llama_sampler_init_temp(temperature));
            llama_sampler_chain_add(g.smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        }

        // ---- callback plumbing ----
        jclass cls = env->GetObjectClass(callback);
        jmethodID mid = env->GetMethodID(cls, "onToken", "([B)Z");
        env->DeleteLocalRef(cls);
        if (!mid) { env->ExceptionClear(); set_error("Internal error: callback method not found."); return RC_ERROR; }
        // Hands text to Kotlin. An EMPTY string is a heartbeat: it delivers nothing but lets the app answer "stop" while
        // no visible text is being produced (prompt processing, hidden reasoning). Returns RC_OK to carry on.
        auto deliver = [&](const std::string & s) -> jint {
            jbyteArray arr = env->NewByteArray((jsize) s.size());
            if (!arr) {
                env->ExceptionClear();
                set_error("Out of memory while handing text to the app.");
                return RC_ERROR;
            }
            if (!s.empty()) env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
            jboolean cont = env->CallBooleanMethod(callback, mid, arr);
            env->DeleteLocalRef(arr);
            if (env->ExceptionCheck()) {
                env->ExceptionDescribe();  // logs the Kotlin exception, then clears it
                env->ExceptionClear();
                set_error("The app's token callback threw an exception, so generation was stopped.");
                return RC_ERROR;
            }
            return cont == JNI_TRUE ? RC_OK : RC_CANCELLED;
        };

        // ---- prompt, in chunks (Stop is honoured between chunks), then generate ----
        const Clock::time_point t_prefill = Clock::now();
        const int chunk = (int) cp.n_batch;
        for (int off = 0; off < n_prompt; off += chunk) {
            const int n = std::min(chunk, n_prompt - off);
            llama_batch batch = llama_batch_get_one(toks.data() + off, (int32_t) n);
            int32_t drc = llama_decode(g.ctx, batch);
            if (drc != 0) { set_error("Failed to process the prompt (llama_decode code " + std::to_string(drc) + ")."); return RC_ERROR; }
            if (off + n < n_prompt) {
                jint rc = deliver("");
                if (rc != RC_OK) return rc;
            }
        }
        const long long prefill_ms = ms_since(t_prefill);

        evolve::ReasoningGate gate(prompt_opened_think);
        std::string pending;
        std::vector<char> piece(256);
        int generated = 0, hidden_tokens = 0;
        bool eog = false;
        jint result = RC_OK;
        const Clock::time_point t_decode = Clock::now();
        auto log_summary = [&]() {
            const long long dms = ms_since(t_decode);
            LOGI("generate: template=[%s] bos_deduped=%d empty_think_added=%d prompt_opened_think=%d | prompt=%d tok in %lld ms (%.1f tok/s) | "
                 "generated=%d tok in %lld ms (%.1f tok/s), ~%d in hidden reasoning, reasoning_seen=%d ended_in_reasoning=%d stop=%s",
                 template_source, (int) bos_deduped, (int) empty_think, (int) prompt_opened_think,
                 n_prompt, prefill_ms, prefill_ms > 0 ? n_prompt * 1000.0 / (double) prefill_ms : 0.0,
                 generated, dms, dms > 0 ? generated * 1000.0 / (double) dms : 0.0, hidden_tokens,
                 (int) gate.saw_reasoning(), (int) gate.ended_in_reasoning(),
                 result == RC_CANCELLED ? "cancelled" : eog ? "end-of-generation token" : "max reply length");
        };

        llama_batch batch;
        for (int i = 0; i < max_tokens; i++) {
            llama_token tok = llama_sampler_sample(g.smpl, g.ctx, -1);
            if (llama_vocab_is_eog(vocab, tok)) { eog = true; break; }

            int32_t pl = llama_token_to_piece(vocab, tok, piece.data(), (int32_t) piece.size(), 0, false);
            if (pl < 0) {
                piece.resize((size_t) -pl);
                pl = llama_token_to_piece(vocab, tok, piece.data(), (int32_t) piece.size(), 0, false);
            }
            if (pl > 0) pending.append(piece.data(), (size_t) pl);
            generated++;

            std::string visible;
            const size_t ok = evolve::utf8_complete_prefix(pending);
            if (ok > 0) {
                visible = gate.feed(pending.substr(0, ok));
                pending.erase(0, ok);
            }
            if (visible.empty() && gate.in_reasoning()) hidden_tokens++;
            jint rc = deliver(visible);  // empty = heartbeat
            if (rc != RC_OK) { result = rc; log_summary(); return rc; }

            batch = llama_batch_get_one(&tok, 1);
            int32_t drc = llama_decode(g.ctx, batch);
            if (drc != 0) { set_error("Generation failed while decoding (llama_decode code " + std::to_string(drc) + ")."); return RC_ERROR; }
        }

        // Bytes that never completed a UTF-8 sequence, plus anything held back because it might have been a tag.
        std::string tail;
        if (!pending.empty()) tail = gate.feed(pending);
        tail += gate.finish();
        if (!tail.empty()) {
            jint rc = deliver(tail);
            if (rc != RC_OK) { result = rc; log_summary(); return rc; }
        }
        log_summary();
        return RC_OK;
    } catch (const std::bad_alloc &) {
        set_error("Out of memory during generation.");
    } catch (const std::exception & e) {
        set_error(std::string("Native error during generation: ") + e.what());
    } catch (...) {
        set_error("Unknown native error during generation.");
    }
    return RC_ERROR;
}
