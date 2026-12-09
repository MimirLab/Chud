#include "decision_session.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <iomanip>
#include <iostream>
#include <limits>
#include <numeric>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

struct Fixture {
    const char * name;
    std::string body;
    std::vector<chud::DecisionOption> options;
    std::string expected;
};

std::string render(const Fixture & fixture) {
    // The pinned GGUF's non-thinking completion lead and the decision card's ChatML roles.
    return "<|im_start|>user\n" + fixture.body +
           "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
}

const Fixture station{
    "incident-routing",
    "{\n  \"user_message\": \"Is the Oak Street station closed right now?\",\n"
    "  \"tool_results\": \"none\"\n}\n\n\nQUESTION:\n"
    "Which read-only tool must be called now to answer?\n\nOptions:\n"
    "A weather: current weather and forecast for a place\n"
    "B transit: live station closures and alerts\n"
    "C none: answer from the existing results\n\nReply with the option code only.",
    {{"A", {"A", " A"}}, {"B", {"B", " B"}}, {"C", {"C", " C"}}},
    "B",
};

const Fixture hours{
    "answerability",
    "{\n  \"passage\": \"The clock gallery closes at 5 PM.\",\n"
    "  \"user_message\": \"When does the clock gallery close?\"\n}\n\n\nQUESTION:\n"
    "Does the passage contain enough information to answer the user's question?"
    "\n\nReply with yes or no only.",
    {{"yes", {"yes", "Yes", "YES"}}, {"no", {"no", "No", "NO"}}},
    "yes",
};

chud::DecisionScores evaluate(chud::DecisionSession & session, const Fixture & fixture,
                              bool adapter, double temperature) {
    using std::chrono::steady_clock;
    const auto start = steady_clock::now();
    const auto result = session.score(render(fixture), fixture.options, adapter, temperature);
    const double seconds = std::chrono::duration<double>(steady_clock::now() - start).count();
    const auto winner = std::max_element(result.options.begin(), result.options.end(),
        [](const auto & first, const auto & second) { return first.probability < second.probability; });
    const auto probability_sum = std::accumulate(result.options.begin(), result.options.end(), 0.0,
        [](double sum, const auto & option) { return sum + option.probability; });
    if (std::abs(probability_sum - 1.0) > 1e-9) throw std::runtime_error("Options were not normalized");
    std::cout << fixture.name << " scale=" << int(adapter) << " prompt_tokens=" << result.prompt_tokens
              << " seconds=" << seconds << " selected=" << winner->code << '\n';
    for (const auto & option : result.options) {
        std::cout << "  " << option.code << " probability=" << option.probability
                  << " pooled_logit=" << option.pooled_logit;
        for (std::size_t i = 0; i < option.token_ids.size(); i++) {
            std::cout << " id=" << option.token_ids[i] << " logit=" << option.token_logits[i];
        }
        std::cout << '\n';
    }
    if (adapter && winner->code != fixture.expected) {
        throw std::runtime_error(std::string("Decision fixture selected the wrong option: ") + fixture.name);
    }
    return result;
}

double max_logit_delta(const chud::DecisionScores & a, const chud::DecisionScores & b) {
    if (a.prompt_tokens != b.prompt_tokens || a.options.size() != b.options.size()) {
        throw std::runtime_error("Compared runs have different prompt or option sizes");
    }
    double largest = 0.0;
    for (std::size_t i = 0; i < a.options.size(); i++) {
        const auto & left = a.options[i];
        const auto & right = b.options[i];
        if (left.code != right.code || left.token_ids != right.token_ids) {
            throw std::runtime_error("Answer token mapping changed across jobs");
        }
        for (std::size_t j = 0; j < left.token_ids.size(); j++) {
            largest = std::max(largest, std::abs(left.token_logits[j] - right.token_logits[j]));
        }
    }
    return largest;
}

} // namespace

int main(int argc, char ** argv) {
    if (argc != 6) {
        std::cerr << "usage: chud-decision-probe BASE ADAPTER TEMPERATURE CONTEXT THREADS\n";
        return 2;
    }
    try {
        std::cout << std::unitbuf << std::setprecision(9);
        const double temperature = std::stod(argv[3]);
        const auto context = std::stoul(argv[4]);
        const auto threads = std::stol(argv[5]);
        if (context == 0 || context > std::numeric_limits<std::uint32_t>::max() ||
            threads < 1 || threads > std::numeric_limits<std::int32_t>::max()) {
            throw std::invalid_argument("Invalid context or thread count");
        }
        chud::DecisionSession session(argv[1], argv[2], static_cast<std::uint32_t>(context),
                                      static_cast<std::int32_t>(threads));
        std::cout << "parameters=" << session.parameter_count() << " packed_weight_bytes=" << session.weight_bytes()
                  << " context=" << session.context_tokens() << " threads=" << threads
                  << " temperature=" << temperature << '\n';
        const auto base = evaluate(session, station, false, temperature);
        const auto decision = evaluate(session, station, true, temperature);
        evaluate(session, hours, true, temperature);
        const auto reset_base = evaluate(session, station, false, temperature);
        const double changed = max_logit_delta(base, decision);
        const double replayed = max_logit_delta(base, reset_base);
        std::cout << "adapter_max_logit_delta=" << changed << " base_replay_max_logit_delta=" << replayed << '\n';
        if (changed < 0.001 || replayed > 0.0001) throw std::runtime_error("Adapter switch did not pass isolation");
        std::cout << "PASS native decision controls\n";
    } catch (const std::exception & error) {
        std::cerr << "FAIL " << error.what() << '\n';
        return 1;
    }
}
