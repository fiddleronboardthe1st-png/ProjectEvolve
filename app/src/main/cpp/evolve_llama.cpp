// Thin JNI bridge between Project Evolve and llama.cpp. CPU only, one model, stateless generations
// (a fresh context is created per reply, so no KV-cache bookkeeping is needed).
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <exception>
#include <new>
#include <string>
#include <vector>
#include "llama.h"

#define TAG "EvolveLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr jint RC_OK = 0, RC_ERROR = 1, RC_TOO_LONG = 2, RC_CANCELLED = 3;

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

// Length of the longest prefix of s that does not end in the middle of a UTF-8 sequence.
size_t utf8_complete_prefix(const std::string & s) {
    const size_t n = s.size();
    size_t i = n;
    for (int back = 0; i > 0 && back < 4; back++) {
        unsigned char c = (unsigned char) s[i - 1];
        if ((c & 0xC0) == 0x80) { i--; continue; }  // continuation byte, keep looking for the lead byte
        size_t need = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC0 ? 2 : 1;
        size_t have = n - (i - 1);
        return have >= need ? n : i - 1;
    }
    return n;  // malformed; let the Kotlin side substitute replacement characters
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
            const char * rc = env->GetStringUTFChars(r, nullptr);
            roles.emplace_back(rc);
            env->ReleaseStringUTFChars(r, rc);
            env->DeleteLocalRef(r);
            auto b = (jbyteArray) env->GetObjectArrayElement(jcontents, i);
            contents.push_back(bytes_to_string(env, b));
            env->DeleteLocalRef(b);
            total += contents.back().size();
        }
        std::vector<llama_chat_message> msgs((size_t) n_msgs);
        for (jsize i = 0; i < n_msgs; i++) msgs[i] = { roles[i].c_str(), contents[i].c_str() };

        // ---- apply the model's own chat template (fallback: ChatML) ----
        std::vector<char> buf(total * 2 + 4096);
        auto apply = [&](const char * tmpl) -> int32_t {
            int32_t len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
            if (len > (int32_t) buf.size()) {
                buf.resize((size_t) len);
                len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
            }
            return len;
        };
        const char * tmpl = llama_model_chat_template(h->model, nullptr);
        int32_t len = apply(tmpl ? tmpl : "chatml");
        if (len < 0) {
            LOGI("model chat template not supported, falling back to chatml");
            len = apply("chatml");
        }
        if (len < 0) { set_error("Could not format the conversation with this model's chat template."); return RC_ERROR; }
        std::string prompt(buf.data(), (size_t) len);

        // ---- tokenize ----
        const llama_vocab * vocab = llama_model_get_vocab(h->model);
        int n_tok = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
        if (n_tok <= 0) { set_error("Tokenization failed."); return RC_ERROR; }
        std::vector<llama_token> toks((size_t) n_tok);
        if (llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), toks.data(), (int32_t) toks.size(), true, true) < 0) {
            set_error("Tokenization failed.");
            return RC_ERROR;
        }
        if (n_tok + max_tokens > h->n_ctx) return RC_TOO_LONG;

        // ---- fresh context for this reply ----
        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = (uint32_t) h->n_ctx;
        cp.n_batch = (uint32_t) h->n_ctx;
        cp.n_ubatch = (uint32_t) std::min(512, h->n_ctx);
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
        if (!mid) { set_error("Internal error: callback method not found."); return RC_ERROR; }
        auto emit = [&](const std::string & s) -> bool {
            jbyteArray arr = env->NewByteArray((jsize) s.size());
            if (!arr) return false;
            env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
            jboolean cont = env->CallBooleanMethod(callback, mid, arr);
            env->DeleteLocalRef(arr);
            if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
            return cont == JNI_TRUE;
        };

        // ---- prompt, then generate ----
        llama_batch batch = llama_batch_get_one(toks.data(), (int32_t) toks.size());
        if (llama_decode(g.ctx, batch) != 0) { set_error("Failed to process the prompt."); return RC_ERROR; }

        std::string pending;
        std::vector<char> piece(256);
        for (int i = 0; i < max_tokens; i++) {
            llama_token tok = llama_sampler_sample(g.smpl, g.ctx, -1);
            if (llama_vocab_is_eog(vocab, tok)) break;

            int32_t pl = llama_token_to_piece(vocab, tok, piece.data(), (int32_t) piece.size(), 0, false);
            if (pl < 0) {
                piece.resize((size_t) -pl);
                pl = llama_token_to_piece(vocab, tok, piece.data(), (int32_t) piece.size(), 0, false);
            }
            if (pl > 0) pending.append(piece.data(), (size_t) pl);

            size_t ok = utf8_complete_prefix(pending);
            if (ok > 0) {
                if (!emit(pending.substr(0, ok))) return RC_CANCELLED;
                pending.erase(0, ok);
            }

            batch = llama_batch_get_one(&tok, 1);
            if (llama_decode(g.ctx, batch) != 0) { set_error("Generation failed while decoding."); return RC_ERROR; }
        }
        if (!pending.empty() && !emit(pending)) return RC_CANCELLED;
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
