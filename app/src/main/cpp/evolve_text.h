// Pure text/token logic used by the JNI bridge. Deliberately free of llama.cpp, JNI and Android headers so it can be
// compiled and tested on any host (see host_tests/). Everything here works on std types only.
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace evolve {

// Length of the longest prefix of s that does not end in the middle of a UTF-8 sequence.
inline size_t utf8_complete_prefix(const std::string & s) {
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

// Length of the longest suffix of s that is a proper prefix of tag (0 if none).
inline size_t partial_tag_suffix(const std::string & s, const std::string & tag) {
    const size_t max = std::min(s.size(), tag.size() - 1);
    for (size_t k = max; k > 0; k--) {
        if (s.compare(s.size() - k, k, tag, 0, k) == 0) return k;
    }
    return 0;
}

// Separates a model's hidden reasoning block (<think> ... </think>) from the answer while text arrives in arbitrary
// pieces. A tag may be split across pieces, so a possible partial tag is held back until it is resolved.
//
// Rules (the Kotlin class ReasoningText applies the same rules to already-stored text):
//  - text between <think> and </think> is never returned;
//  - if generation ends inside an open block, that text is discarded (ended_in_reasoning() reports it) and nothing
//    is invented in its place;
//  - a lone </think> with no open block is dropped as a marker; text that was already returned stays returned;
//  - whitespace is skipped only until the first visible character (so the blank lines a model writes after its
//    reasoning block do not show, while spacing inside the answer is left alone).
class ReasoningGate {
public:
    // starts_in_reasoning: the prompt already ended inside an open <think> block (some templates do this), so the
    // model's first tokens are reasoning even though no opening tag will appear in its output.
    explicit ReasoningGate(bool starts_in_reasoning = false)
        : in_reasoning_(starts_in_reasoning), saw_reasoning_(starts_in_reasoning) {}

    std::string feed(const std::string & chunk) {
        buf_ += chunk;
        std::string out;
        for (;;) {
            if (in_reasoning_) {
                size_t p = buf_.find(close_tag());
                if (p == std::string::npos) {
                    // Hidden text is dropped; only a possible start of the closing tag is kept.
                    size_t keep = partial_tag_suffix(buf_, close_tag());
                    hidden_bytes_ += buf_.size() - keep;
                    buf_.erase(0, buf_.size() - keep);
                    break;
                }
                hidden_bytes_ += p;
                buf_.erase(0, p + close_tag().size());
                in_reasoning_ = false;
                continue;
            }
            size_t po = buf_.find(open_tag());
            size_t pc = buf_.find(close_tag());
            size_t p = std::min(po, pc);  // npos is the largest value, so this is the earlier tag, if any
            if (p == std::string::npos) {
                size_t keep = std::max(partial_tag_suffix(buf_, open_tag()), partial_tag_suffix(buf_, close_tag()));
                append_visible(out, buf_.substr(0, buf_.size() - keep));
                buf_.erase(0, buf_.size() - keep);
                break;
            }
            append_visible(out, buf_.substr(0, p));
            if (p == po) {
                buf_.erase(0, p + open_tag().size());
                in_reasoning_ = true;
                saw_reasoning_ = true;
            } else {
                buf_.erase(0, p + close_tag().size());  // stray closing marker
            }
        }
        return out;
    }

    // Call once when generation is over. Returns text that was only held back because it might have been a tag.
    std::string finish() {
        std::string out;
        if (in_reasoning_) {
            hidden_bytes_ += buf_.size();
            ended_in_reasoning_ = true;
        } else {
            append_visible(out, buf_);
        }
        buf_.clear();
        return out;
    }

    bool in_reasoning() const { return in_reasoning_; }
    bool saw_reasoning() const { return saw_reasoning_; }
    bool ended_in_reasoning() const { return ended_in_reasoning_; }
    size_t hidden_bytes() const { return hidden_bytes_; }

private:
    void append_visible(std::string & out, const std::string & s) {
        size_t from = 0;
        if (skip_ws_) {
            while (from < s.size() && (s[from] == ' ' || s[from] == '\n' || s[from] == '\r' || s[from] == '\t')) from++;
            if (from < s.size()) skip_ws_ = false;
        }
        out.append(s, from, std::string::npos);
    }

    static const std::string & open_tag() { static const std::string t = "<think>"; return t; }
    static const std::string & close_tag() { static const std::string t = "</think>"; return t; }

    std::string buf_;
    bool in_reasoning_;
    bool saw_reasoning_;
    bool ended_in_reasoning_ = false;
    bool skip_ws_ = true;
    size_t hidden_bytes_ = 0;
};

// True when the formatted prompt ends inside an open reasoning block, i.e. the template itself already wrote "<think>"
// as the start of the assistant turn. Looked at on the real prompt, not guessed from a model name.
inline bool prompt_ends_in_open_think(const std::string & prompt) {
    size_t end = prompt.size();
    while (end > 0 && (prompt[end - 1] == ' ' || prompt[end - 1] == '\n' || prompt[end - 1] == '\r' || prompt[end - 1] == '\t')) end--;
    static const std::string tag = "<think>";
    return end >= tag.size() && prompt.compare(end - tag.size(), tag.size(), tag) == 0;
}

// Some chat templates can switch reasoning off: they take an enable_thinking flag and, when it is false, write an empty
// reasoning block at the start of the assistant turn. The C template API cannot pass that flag, so the block is
// reproduced here, but ONLY when the model's own template text contains both the flag and that exact block. The text of
// the block is copied from the template, not assumed. Returns "" when the template does not offer this.
inline std::string empty_think_block_from_template(const std::string & tmpl) {
    if (tmpl.find("enable_thinking") == std::string::npos) return "";
    // As written inside the template source: backslash and n are two characters there (a Jinja string escape).
    static const std::string escaped = "<think>\\n\\n</think>\\n\\n";
    static const std::string real = "<think>\n\n</think>\n\n";
    if (tmpl.find(escaped) != std::string::npos || tmpl.find(real) != std::string::npos) return real;
    return "";
}

// The prompt text is tokenized twice: a = without the vocabulary's automatic additions, b = with them. Many templates
// already write the BOS token into the text (Llama 3 and Gemma style), and the vocabulary adds another one in front,
// which gives a doubled BOS and measurably worse answers. This returns true when `a` should be used because b is exactly
// a with one extra token in front that duplicates a's own first token.
inline bool prompt_already_starts_with_added_token(const std::vector<int32_t> & a, const std::vector<int32_t> & b) {
    if (a.empty() || b.size() != a.size() + 1) return false;
    if (b[0] != a[0]) return false;
    return std::equal(a.begin(), a.end(), b.begin() + 1);
}

}  // namespace evolve
