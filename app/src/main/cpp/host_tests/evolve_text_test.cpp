// Host test for ../evolve_text.h. Not part of the Android/Gradle build.
//   g++ -std=c++17 -Wall -Wextra -Werror -I.. evolve_text_test.cpp -o /tmp/evolve_text_test && /tmp/evolve_text_test
#include <cstdio>
#include <string>
#include <vector>
#include "evolve_text.h"

using namespace evolve;

static int g_checks = 0, g_failed = 0;
#define CHECK_EQ(actual, expected)                                                                             \
    do {                                                                                                       \
        g_checks++;                                                                                            \
        auto a_ = (actual);                                                                                    \
        auto e_ = (expected);                                                                                  \
        if (!(a_ == e_)) {                                                                                     \
            g_failed++;                                                                                        \
            std::printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #actual);                                      \
        }                                                                                                      \
    } while (0)
#define CHECK(cond) CHECK_EQ(static_cast<bool>(cond), true)

// Feeds `pieces` one by one and returns everything the gate lets through (including finish()).
static std::string run(const std::vector<std::string> & pieces, bool start_in_reasoning = false, ReasoningGate * out_gate = nullptr) {
    ReasoningGate g(start_in_reasoning);
    std::string out;
    for (const auto & p : pieces) out += g.feed(p);
    out += g.finish();
    if (out_gate) *out_gate = g;
    return out;
}

// Feeds `text` split into pieces of `n` bytes.
static std::string run_split(const std::string & text, size_t n, bool start_in_reasoning = false) {
    std::vector<std::string> pieces;
    for (size_t i = 0; i < text.size(); i += n) pieces.push_back(text.substr(i, n));
    return run(pieces, start_in_reasoning);
}

static void test_utf8() {
    CHECK_EQ(utf8_complete_prefix(""), (size_t) 0);
    CHECK_EQ(utf8_complete_prefix("abc"), (size_t) 3);
    CHECK_EQ(utf8_complete_prefix("caf\xC3\xA9"), (size_t) 5);       // complete 2-byte char
    CHECK_EQ(utf8_complete_prefix("caf\xC3"), (size_t) 3);           // lead byte only
    CHECK_EQ(utf8_complete_prefix("\xE2\x82"), (size_t) 0);          // 3-byte char missing last byte
    CHECK_EQ(utf8_complete_prefix("a\xE2\x82\xAC"), (size_t) 4);     // complete euro sign
    CHECK_EQ(utf8_complete_prefix("a\xF0\x9F\x98"), (size_t) 1);     // 4-byte emoji missing last byte
    CHECK_EQ(utf8_complete_prefix("a\xF0\x9F\x98\x80"), (size_t) 5); // complete emoji
}

static void test_gate_basic() {
    CHECK_EQ(run({"Hello world"}), std::string("Hello world"));
    CHECK_EQ(run({"<think>secret plan</think>Answer"}), std::string("Answer"));
    CHECK_EQ(run({"<think>secret plan</think>\n\nAnswer"}), std::string("Answer"));  // whitespace after the block skipped
    // Only the block itself is removed; spacing around it is the model's own and is left alone.
    CHECK_EQ(run({"Before <think>hidden</think> after"}), std::string("Before  after"));
    CHECK_EQ(run({"<think>a</think>One<think>b</think> Two"}), std::string("One Two"));
    CHECK_EQ(run({"\n\n  Leading space"}), std::string("Leading space"));
    CHECK_EQ(run({"plain with < and > and <b>bold</b>"}), std::string("plain with < and > and <b>bold</b>"));
}

static void test_gate_split_tags() {
    // Every possible split size must give the same result as the unsplit text.
    const std::string text = "<think>I should think about this carefully.\nStep 2.</think>\n\nThe answer is 42. <b>ok</b>";
    const std::string want = "The answer is 42. <b>ok</b>";
    for (size_t n = 1; n <= text.size(); n++) CHECK_EQ(run_split(text, n), want);
    const std::string mid = "One <think>x</think>two <think>y</think> three";
    for (size_t n = 1; n <= mid.size(); n++) CHECK_EQ(run_split(mid, n), std::string("One two  three"));
    // Same with multi-byte text around the tags.
    const std::string u = "<think>r\xC3\xA9sum\xC3\xA9</think>Caf\xC3\xA9 \xE2\x82\xAC";
    for (size_t n = 1; n <= u.size(); n++) CHECK_EQ(run_split(u, n), std::string("Caf\xC3\xA9 \xE2\x82\xAC"));
}

static void test_gate_unclosed_and_partial() {
    ReasoningGate g;
    CHECK_EQ(run({"<think>still thinking and ran out of tokens"}, false, &g), std::string(""));
    CHECK(g.ended_in_reasoning());
    CHECK(g.saw_reasoning());

    ReasoningGate g2;
    CHECK_EQ(run({"The tag <thi"}, false, &g2), std::string("The tag <thi"));  // looked like a tag, was not, so it is shown
    CHECK(!g2.ended_in_reasoning());
    CHECK(!g2.saw_reasoning());

    CHECK_EQ(run({"a < b and c </th"}), std::string("a < b and c </th"));
    CHECK_EQ(run({"x", "<", "think", ">", "hid", "</", "think", ">", "y"}), std::string("xy"));
}

static void test_gate_prompt_opened_the_block() {
    // The template wrote "<think>" into the prompt; the output only contains the closing tag.
    ReasoningGate g;
    CHECK_EQ(run({"reasoning goes here", "</think>", "\n\nFinal answer."}, true, &g), std::string("Final answer."));
    CHECK(g.saw_reasoning());
    CHECK(!g.ended_in_reasoning());
    ReasoningGate g2;
    CHECK_EQ(run({"only reasoning, never closed"}, true, &g2), std::string(""));
    CHECK(g2.ended_in_reasoning());
    CHECK(g2.hidden_bytes() > 0);
    // Without the start flag a lone closing marker is dropped but the text before it remains (it was already shown).
    CHECK_EQ(run({"text", "</think>", " more"}), std::string("text more"));
}

static void test_prompt_tail() {
    CHECK(prompt_ends_in_open_think("<|Assistant|><think>\n"));
    CHECK(prompt_ends_in_open_think("...assistant\n<think>"));
    CHECK(!prompt_ends_in_open_think("<|im_start|>assistant\n"));
    CHECK(!prompt_ends_in_open_think("<think>\n\n</think>\n\n"));
    CHECK(!prompt_ends_in_open_think(""));
    CHECK(!prompt_ends_in_open_think("<think"));
}

static void test_empty_think_from_template() {
    const std::string real = "<think>\n\n</think>\n\n";
    // Qwen3-style: flag plus the block, written with Jinja escapes (two characters: backslash, n).
    const std::string qwen =
        "{%- if enable_thinking is defined and enable_thinking is false %}{{- '<think>\\n\\n</think>\\n\\n' }}{%- endif %}";
    CHECK_EQ(empty_think_block_from_template(qwen), real);
    // Real newlines inside the template text are accepted too.
    CHECK_EQ(empty_think_block_from_template("enable_thinking '<think>\n\n</think>\n\n'"), real);
    // Flag but no block text -> nothing is invented.
    CHECK_EQ(empty_think_block_from_template("{% if enable_thinking %}x{% endif %}"), std::string(""));
    // Block text but no flag -> the template cannot switch reasoning off, so nothing is added.
    CHECK_EQ(empty_think_block_from_template("'<think>\\n\\n</think>\\n\\n'"), std::string(""));
    CHECK_EQ(empty_think_block_from_template(""), std::string(""));
}

static void test_bos_dedupe() {
    const int32_t BOS = 1;
    // Template text already starts with BOS and the vocab added another: use the text-only tokens.
    CHECK(prompt_already_starts_with_added_token({BOS, 10, 11}, {BOS, BOS, 10, 11}));
    // Text has no BOS and the vocab added one: keep the vocab's version.
    CHECK(!prompt_already_starts_with_added_token({10, 11}, {BOS, 10, 11}));
    // Vocab adds nothing (same tokens): nothing to decide.
    CHECK(!prompt_already_starts_with_added_token({10, 11}, {10, 11}));
    // A suffix token (EOS style) added at the end is not a duplicated leading token.
    CHECK(!prompt_already_starts_with_added_token({5, 5, 6}, {5, 5, 6, 2}));
    // Empty input.
    CHECK(!prompt_already_starts_with_added_token({}, {BOS}));
}

int main() {
    test_utf8();
    test_gate_basic();
    test_gate_split_tags();
    test_gate_unclosed_and_partial();
    test_gate_prompt_opened_the_block();
    test_prompt_tail();
    test_empty_think_from_template();
    test_bos_dedupe();
    std::printf("%d checks, %d failed\n", g_checks, g_failed);
    return g_failed == 0 ? 0 : 1;
}
