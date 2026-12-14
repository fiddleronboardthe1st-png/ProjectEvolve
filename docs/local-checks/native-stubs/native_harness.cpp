// LOCAL-ONLY. Runs the REAL app/src/main/cpp/evolve_llama.cpp (nativeLoad / nativeGenerate / nativeLastError) against a
// scripted FAKE llama.cpp and a fake JNIEnv. It checks the control flow of the bridge (chunked prompt processing, Stop,
// hidden reasoning, BOS handling, template fallback, callback errors). It says NOTHING about real llama.cpp behaviour,
// real model output, or the real jni.h / llama.h. Build + run: see ../README.md
#include <cstdio>
#include <cstring>
#include <functional>
#include <string>
#include <utility>
#include <vector>
#include "jni.h"
#include "llama.h"

FakeJvm g_jvm;

// ---------------- fake llama.cpp ----------------
struct Fake {
    const char * tmpl = "chatml-like";   // what the model "contains"; nullptr = no template in the file
    bool tmpl_supported = true;          // false: only "chatml" can be applied
    std::string prefix, tail;            // text the fake template writes before the turns / after the assistant header
    bool vocab_adds_bos = true;
    std::vector<std::string> pieces;     // piece of the i-th sampled token
    size_t next = 0;
    std::vector<int> decode_sizes;
    std::vector<llama_token> decoded;
    std::string last_prompt;
    std::vector<std::string> templates_tried;
    uint32_t ctx_n_batch = 0;
    void reset() { *this = Fake(); }
} F;

void llama_log_set(ggml_log_callback, void *) {}
void llama_backend_init() {}
llama_model_params llama_model_default_params() { return {0, LLAMA_LOAD_MODE_AUTO}; }
llama_model * llama_model_load_from_file(const char *, llama_model_params) { return (llama_model *) 1; }
void llama_model_free(llama_model *) {}
const char * llama_model_chat_template(const llama_model *, const char *) { return F.tmpl; }
const llama_vocab * llama_model_get_vocab(const llama_model *) { return (const llama_vocab *) 1; }
int32_t llama_chat_apply_template(const char * t, const llama_chat_message * m, size_t n, bool add_ass, char * buf, int32_t len) {
    F.templates_tried.push_back(t);
    if (!F.tmpl_supported && std::string(t) != "chatml") return -1;
    std::string s = F.prefix;
    for (size_t i = 0; i < n; i++) s += std::string("<|im_start|>") + m[i].role + "\n" + m[i].content + "<|im_end|>\n";
    if (add_ass) s += "<|im_start|>assistant\n" + F.tail;
    if ((int32_t) s.size() <= len) std::memcpy(buf, s.data(), s.size());
    return (int32_t) s.size();
}
int32_t llama_tokenize(const llama_vocab *, const char * text, int32_t n, llama_token * out, int32_t max, bool add_special, bool parse_special) {
    F.last_prompt.assign(text, (size_t) n);
    std::vector<llama_token> t;
    size_t i = 0;
    if (add_special && F.vocab_adds_bos) t.push_back(1);
    if (parse_special && n >= 3 && std::memcmp(text, "<s>", 3) == 0) { t.push_back(1); i = 3; }
    for (; i < (size_t) n; i++) t.push_back((llama_token) (unsigned char) text[i] + 10);
    if (!out || max < (int32_t) t.size()) return -(int32_t) t.size();
    std::memcpy(out, t.data(), t.size() * sizeof(llama_token));
    return (int32_t) t.size();
}
llama_context_params llama_context_default_params() { return {}; }
llama_context * llama_init_from_model(llama_model *, llama_context_params p) { F.ctx_n_batch = p.n_batch; return (llama_context *) 1; }
void llama_free(llama_context *) {}
llama_sampler_chain_params llama_sampler_chain_default_params() { return {}; }
llama_sampler * llama_sampler_chain_init(llama_sampler_chain_params) { return (llama_sampler *) 1; }
void llama_sampler_chain_add(llama_sampler *, llama_sampler *) {}
llama_sampler * llama_sampler_init_greedy() { return (llama_sampler *) 1; }
llama_sampler * llama_sampler_init_top_k(int32_t) { return (llama_sampler *) 1; }
llama_sampler * llama_sampler_init_top_p(float, size_t) { return (llama_sampler *) 1; }
llama_sampler * llama_sampler_init_temp(float) { return (llama_sampler *) 1; }
llama_sampler * llama_sampler_init_dist(uint32_t) { return (llama_sampler *) 1; }
llama_token llama_sampler_sample(llama_sampler *, llama_context *, int32_t) { return F.next < F.pieces.size() ? (llama_token) (1000 + F.next++) : 2; }
void llama_sampler_free(llama_sampler *) {}
llama_batch llama_batch_get_one(llama_token * t, int32_t n) { return {n, t}; }
int32_t llama_decode(llama_context *, llama_batch b) {
    F.decode_sizes.push_back(b.n_tokens);
    for (int i = 0; i < b.n_tokens; i++) F.decoded.push_back(b.token[i]);
    return 0;
}
bool llama_vocab_is_eog(const llama_vocab *, llama_token t) { return t == 2; }
int32_t llama_token_to_piece(const llama_vocab *, llama_token t, char * buf, int32_t len, int32_t, bool) {
    const std::string & s = F.pieces[(size_t) t - 1000];
    if ((int32_t) s.size() > len) return -(int32_t) s.size();
    std::memcpy(buf, s.data(), s.size());
    return (int32_t) s.size();
}

// ---------------- the real bridge ----------------
extern "C" jlong Java_com_projectevolve_app_ai_LlamaNative_nativeLoad(JNIEnv *, jobject, jstring, jint, jint);
extern "C" jint Java_com_projectevolve_app_ai_LlamaNative_nativeGenerate(JNIEnv *, jobject, jlong, jobjectArray, jobjectArray, jint, jfloat, jint, jfloat, jobject);
extern "C" jstring Java_com_projectevolve_app_ai_LlamaNative_nativeLastError(JNIEnv *, jobject);
extern "C" void Java_com_projectevolve_app_ai_LlamaNative_nativeFree(JNIEnv *, jobject, jlong);

// ---------------- tiny test kit ----------------
static int g_checks = 0, g_failed = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_failed++; std::printf("FAIL line %d: %s\n", __LINE__, #c); } } while (0)

struct Out { jint rc = -1; std::string visible; std::vector<std::string> deliveries; std::string error; };
static JNIEnv env;

static Out generate(const std::vector<std::pair<std::string, std::string>> & msgs, int n_ctx = 4096, int max_tokens = 64,
                    std::function<bool(const std::string &, size_t)> cb = nullptr) {
    _jobject path; path.data = "/fake.gguf";
    jlong h = Java_com_projectevolve_app_ai_LlamaNative_nativeLoad(&env, nullptr, &path, n_ctx, 4);
    _jobject roles, contents; roles.is_objs = contents.is_objs = true;
    std::vector<std::unique_ptr<_jobject>> own;
    for (auto & m : msgs) {
        own.emplace_back(new _jobject()); own.back()->data = m.first;  roles.elems.push_back(own.back().get());
        own.emplace_back(new _jobject()); own.back()->data = m.second; contents.elems.push_back(own.back().get());
    }
    Out o;
    g_jvm.on_token = [&](const std::string & s) {
        o.deliveries.push_back(s);
        o.visible += s;
        return cb ? cb(s, o.deliveries.size()) : true;
    };
    o.rc = Java_com_projectevolve_app_ai_LlamaNative_nativeGenerate(&env, nullptr, h, &roles, &contents, max_tokens, 0.7f, 40, 0.95f, (jobject) &path);
    o.error = Java_com_projectevolve_app_ai_LlamaNative_nativeLastError(&env, nullptr)->data;
    Java_com_projectevolve_app_ai_LlamaNative_nativeFree(&env, nullptr, h);
    return o;
}
static size_t count_leading(const std::vector<llama_token> & v, llama_token t) { size_t n = 0; while (n < v.size() && v[n] == t) n++; return n; }
static const std::vector<std::pair<std::string, std::string>> kHi = {{"system", "Be brief."}, {"user", "Hi"}};

static void reset() { F.reset(); g_jvm = FakeJvm(); }

int main() {
    { reset(); F.pieces = {"Hel", "lo", "!"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(o.visible == "Hello!"); }

    { reset(); // a multi-byte character split across tokens is delivered whole, never as two broken halves
      F.pieces = {"caf\xC3", "\xA9 ok"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(o.visible == "caf\xC3\xA9 ok");
      for (auto & d : o.deliveries) CHECK(d.empty() || d == "caf" || d == "\xC3\xA9 ok" || d == "\xC3\xA9"); }

    { reset(); // hidden reasoning never reaches the app; tags split across tokens
      F.pieces = {"<thi", "nk>I will plan", " it</th", "ink>", "\n\n", "Answer", " 42"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(o.visible == "Answer 42");
      CHECK(o.visible.find("think") == std::string::npos); CHECK(o.visible.find("plan") == std::string::npos); }

    { reset(); // generation that ends inside reasoning delivers nothing visible and still finishes normally (rc 0)
      F.pieces = {"<think>", "going", " on", " and on"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(o.visible.empty()); }

    { reset(); // template that itself opens <think>: the output only has the closing tag
      F.tail = "<think>\n"; F.pieces = {"reasoning ", "here", "</think>", "\n\nFinal."};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(o.visible == "Final."); }

    { reset(); // Stop while only hidden text is being produced is honoured (heartbeats)
      F.pieces = {"<think>", "a", "b", "c", "d", "e", "f", "g", "h", "i"};
      Out o = generate(kHi, 4096, 64, [](const std::string &, size_t n) { return n < 3; });
      CHECK(o.rc == 3); CHECK(F.next < F.pieces.size()); CHECK(o.visible.empty()); }

    { reset(); // BOS already written by the template + vocab adds one: only one BOS is decoded
      F.prefix = "<s>"; F.vocab_adds_bos = true; F.pieces = {"ok"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(count_leading(F.decoded, 1) == 1); }

    { reset(); // template without BOS + vocab adds one: it is kept
      F.prefix = ""; F.vocab_adds_bos = true; F.pieces = {"ok"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(count_leading(F.decoded, 1) == 1); }

    { reset(); // vocab adds nothing: nothing is dropped
      F.prefix = "<s>"; F.vocab_adds_bos = false; F.pieces = {"ok"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(count_leading(F.decoded, 1) == 1); }

    { reset(); // long prompt is processed in chunks of at most 512 and Stop is honoured between chunks
      F.pieces = {"never"};
      Out o = generate({{"user", std::string(1500, 'a')}}, 4096, 64, [](const std::string &, size_t) { return false; });
      CHECK(o.rc == 3); CHECK(F.decode_sizes.size() == 1); CHECK(F.decode_sizes[0] == 512); CHECK(F.next == 0); CHECK(F.ctx_n_batch == 512); }

    { reset(); // without Stop all chunks are processed, none larger than the batch size
      F.pieces = {"x"};
      Out o = generate({{"user", std::string(1500, 'a')}}, 4096, 8);
      CHECK(o.rc == 0); size_t sum = 0; for (int s : F.decode_sizes) { CHECK(s <= 512); sum += (size_t) s; }
      CHECK(sum == F.decoded.size()); CHECK(F.decode_sizes.size() >= 4); }

    { reset(); // too long for the context -> code 2, nothing decoded
      Out o = generate({{"user", std::string(300, 'a')}}, 256, 64);
      CHECK(o.rc == 2); CHECK(F.decode_sizes.empty()); }

    { reset(); // unrecognised model template falls back to chatml
      F.tmpl = "some-unknown-jinja"; F.tmpl_supported = false; F.pieces = {"ok"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(F.templates_tried.size() == 2); CHECK(F.templates_tried[0] == "some-unknown-jinja"); CHECK(F.templates_tried[1] == "chatml"); }

    { reset(); // no template at all -> chatml, not a failure
      F.tmpl = nullptr; F.pieces = {"ok"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(F.templates_tried.size() == 1); CHECK(F.templates_tried[0] == "chatml"); }

    { reset(); // template that can switch reasoning off: the empty block is added, taken from the template
      F.tmpl = "{% if enable_thinking is false %}'<think>\\n\\n</think>\\n\\n'{% endif %}"; F.pieces = {"Plain answer"};
      Out o = generate(kHi);
      CHECK(o.rc == 0); CHECK(o.visible == "Plain answer");
      const std::string want = "<|im_start|>assistant\n<think>\n\n</think>\n\n";
      CHECK(F.last_prompt.size() >= want.size() && F.last_prompt.compare(F.last_prompt.size() - want.size(), want.size(), want) == 0); }

    { reset(); // ordinary template: nothing is appended
      F.pieces = {"Plain answer"};
      Out o = generate(kHi);
      const std::string end = "<|im_start|>assistant\n";
      CHECK(F.last_prompt.compare(F.last_prompt.size() - end.size(), end.size(), end) == 0); }

    { reset(); // an exception in the app's callback is an error with a message, not a silent "cancelled"
      F.pieces = {"a", "b"}; g_jvm.callback_throws = true;
      Out o = generate(kHi);
      CHECK(o.rc == 1); CHECK(o.error.find("callback") != std::string::npos); }

    { reset(); // missing callback method is an error with a message
      F.pieces = {"a"}; g_jvm.method_missing = true;
      Out o = generate(kHi);
      CHECK(o.rc == 1); CHECK(!o.error.empty()); }

    std::printf("%d checks, %d failed\n", g_checks, g_failed);
    return g_failed == 0 ? 0 : 1;
}
