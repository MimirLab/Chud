#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace chud {

struct DecisionOption {
    std::string code;
    std::vector<std::string> token_forms;
};

struct OptionScore {
    std::string code;
    std::vector<std::int32_t> token_ids;
    std::vector<double> token_logits;
    double pooled_logit;
    double probability;
};

struct DecisionScores {
    std::size_t prompt_tokens;
    std::vector<OptionScore> options;
};

// One model, one adapter, one active sequence. The caller serializes requests.
class DecisionSession {
public:
    DecisionSession(const std::string & model_path, const std::string & adapter_path,
                    std::uint32_t context_tokens, std::int32_t threads);
    ~DecisionSession();
    DecisionSession(const DecisionSession &) = delete;
    DecisionSession & operator=(const DecisionSession &) = delete;

    DecisionScores score(const std::string & rendered_prompt,
                         const std::vector<DecisionOption> & options,
                         bool adapter_enabled, double temperature);
    std::uint64_t weight_bytes() const;
    std::uint64_t parameter_count() const;
    std::uint32_t context_tokens() const;

private:
    struct State;
    std::unique_ptr<State> state_;
};

} // namespace chud
