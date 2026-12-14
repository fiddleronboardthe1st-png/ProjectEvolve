// Stand-in for llama.h (local checks only). Prototypes are copied from the CALL SITES of the v0.3.0 code, which the
// v0.3.0 report checked against the real v1.0.0 header. This is NOT the real header.
#pragma once
#include <cstddef>
#include <cstdint>
typedef int32_t llama_token;
struct llama_model; struct llama_context; struct llama_vocab; struct llama_sampler;
enum ggml_log_level { GGML_LOG_LEVEL_INFO = 2, GGML_LOG_LEVEL_WARN = 3, GGML_LOG_LEVEL_ERROR = 4 };
enum llama_load_mode { LLAMA_LOAD_MODE_AUTO = 0, LLAMA_LOAD_MODE_MMAP = 1 };
struct llama_chat_message { const char * role; const char * content; };
struct llama_model_params { int32_t n_gpu_layers; llama_load_mode load_mode; };
struct llama_context_params { uint32_t n_ctx, n_batch, n_ubatch; int32_t n_threads, n_threads_batch; };
struct llama_sampler_chain_params { int dummy; };
struct llama_batch { int32_t n_tokens; llama_token * token; };
#define LLAMA_DEFAULT_SEED 0xFFFFFFFFu
typedef void (*ggml_log_callback)(enum ggml_log_level, const char *, void *);
void llama_log_set(ggml_log_callback, void *);
void llama_backend_init();
llama_model_params llama_model_default_params();
llama_model * llama_model_load_from_file(const char *, llama_model_params);
void llama_model_free(llama_model *);
const char * llama_model_chat_template(const llama_model *, const char *);
const llama_vocab * llama_model_get_vocab(const llama_model *);
int32_t llama_chat_apply_template(const char *, const llama_chat_message *, size_t, bool, char *, int32_t);
int32_t llama_tokenize(const llama_vocab *, const char *, int32_t, llama_token *, int32_t, bool, bool);
llama_context_params llama_context_default_params();
llama_context * llama_init_from_model(llama_model *, llama_context_params);
void llama_free(llama_context *);
llama_sampler_chain_params llama_sampler_chain_default_params();
llama_sampler * llama_sampler_chain_init(llama_sampler_chain_params);
void llama_sampler_chain_add(llama_sampler *, llama_sampler *);
llama_sampler * llama_sampler_init_greedy();
llama_sampler * llama_sampler_init_top_k(int32_t);
llama_sampler * llama_sampler_init_top_p(float, size_t);
llama_sampler * llama_sampler_init_temp(float);
llama_sampler * llama_sampler_init_dist(uint32_t);
llama_token llama_sampler_sample(llama_sampler *, llama_context *, int32_t);
void llama_sampler_free(llama_sampler *);
llama_batch llama_batch_get_one(llama_token *, int32_t);
int32_t llama_decode(llama_context *, llama_batch);
bool llama_vocab_is_eog(const llama_vocab *, llama_token);
int32_t llama_token_to_piece(const llama_vocab *, llama_token, char *, int32_t, int32_t, bool);
